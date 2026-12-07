import { Env } from '../env';
import { hashPassword, verifyPassword, verifyPasswordWithDetails, hashString, generateRecoveryCode, generateRandomToken, LEGACY_DEFAULT_PEPPER, encryptSensitivePayload, decryptSensitivePayload } from '../lib/crypto';
import { generateId } from '../lib/ids';
import { validateArabicFullName, validateYemenPhoneNumber, evaluatePasswordStrength, isValidGradeSection } from '../lib/validation';
import { errorResponse, jsonResponse } from '../lib/response';
import { getCurrentAcademicYearId } from '../lib/school';
import { Role, normalizeRole, sanitizePublicRole } from '../lib/roles';
import { buildNewDeviceSessionStatements, createDeviceSession, revokeCreatedDeviceSession } from './devices';
import { buildRecoveryCodeRotationStatements } from './notifications';

const REGISTER_IDEMPOTENCY_ROUTE = 'POST /api/v1/auth/register';
const IDEMPOTENCY_KEY_TTL_MS = 24 * 60 * 60 * 1000;
const IDEMPOTENCY_PROCESSING_LEASE_MS = 45 * 1000;

interface IdempotencyLookupRow {
  request_hash: string;
  status: string;
  response_status: number | null;
  encrypted_response_payload: string | null;
  updated_at: number;
  expires_at: number;
}

async function releaseProcessingIdempotencyKey(
  env: Env,
  idempotencyKey: string,
  expectedUpdatedAt?: number
): Promise<void> {
  if (!idempotencyKey) return;
  try {
    if (typeof expectedUpdatedAt === 'number') {
      await env.DB.prepare(
        `DELETE FROM auth_idempotency_keys WHERE route = ? AND idempotency_key = ? AND status = 'PROCESSING' AND updated_at = ?`
      ).bind(REGISTER_IDEMPOTENCY_ROUTE, idempotencyKey, expectedUpdatedAt).run();
    } else {
      await env.DB.prepare(
        `DELETE FROM auth_idempotency_keys WHERE route = ? AND idempotency_key = ? AND status = 'PROCESSING'`
      ).bind(REGISTER_IDEMPOTENCY_ROUTE, idempotencyKey).run();
    }
  } catch (cleanupError) {
    console.error('Failed to release processing idempotency key:', cleanupError);
  }
}

async function replayCompletedIdempotencyRecord(
  record: IdempotencyLookupRow,
  pepper: string
): Promise<Response> {
  try {
    const decrypted = await decryptSensitivePayload(record.encrypted_response_payload!, pepper);
    const replayedBody = JSON.parse(decrypted);
    return jsonResponse(replayedBody, record.response_status || 200);
  } catch (replayError) {
    console.error('Failed to decrypt idempotent registration response:', replayError);
    return errorResponse(
      'AUTHENTICATION_UNAVAILABLE',
      'تعذر استعادة نتيجة التسجيل السابقة بأمان. حاول تسجيل الدخول برقم الهاتف أو أعد المحاولة لاحقاً.',
      503
    );
  }
}

function resolveDeviceIdentity(request: Request, requestedId?: string, requestedPlatform?: string, requestedVersion?: string) {
  const rawDeviceId = (requestedId || request.headers.get('X-Device-Id') || generateId('dev')).trim();
  if (!/^[A-Za-z0-9._:-]{8,128}$/.test(rawDeviceId)) return null;

  const platform = (requestedPlatform || 'Android').trim().slice(0, 40) || 'Android';
  const appVersion = (requestedVersion || 'Unknown').trim().slice(0, 40) || 'Unknown';
  return { deviceId: rawDeviceId, platform, appVersion };
}

async function isDeviceLimitReached(
  env: Env,
  userId: string,
  deviceId: string,
  now: number
): Promise<boolean> {
  const count = await env.DB.prepare(
    `SELECT COUNT(DISTINCT device_id) as count
     FROM sessions
     WHERE user_id = ? AND expires_at > ? AND device_id != ?`
  ).bind(userId, now, deviceId).first<{ count: number }>();
  return (count?.count || 0) >= 3;
}

export async function handleRegister(request: Request, env: Env): Promise<Response> {
  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) {
    return errorResponse('CONFIG_ERROR', 'مفتاح التشفير السري غير مهيأ في الخادم', 500);
  }

  const body = await request.json() as {
    phoneNumber?: string;
    password?: string;
    fullName?: string;
    gradeId?: number;
    sectionId?: string;
    email?: string;
    deviceId?: string;
    platform?: string;
    appVersion?: string;
  };

  if (!body.phoneNumber || !body.password || !body.fullName || !body.gradeId || !body.sectionId) {
    return errorResponse('INVALID_INPUT', 'يرجى ملء جميع الحقول المطلوبة');
  }

  // 1. Validate Arabic 3-part name
  const nameValidation = validateArabicFullName(body.fullName);
  if (!nameValidation.isValid) {
    return errorResponse('INVALID_NAME', nameValidation.error || 'الاسم الثلاثي غير صالح');
  }

  // 2. Validate Yemen Phone Number (+967 7XX XXX XXX)
  const phoneValidation = validateYemenPhoneNumber(body.phoneNumber);
  if (!phoneValidation.isValid) {
    return errorResponse('INVALID_PHONE', phoneValidation.error || 'رقم الهاتف غير صالح');
  }
  const normalizedPhone = phoneValidation.normalized;

  // 3. Evaluate Password Strength
  const pwdEval = evaluatePasswordStrength(body.password);
  if (!pwdEval.isValid) {
    return errorResponse('WEAK_PASSWORD', pwdEval.error || 'كلمة المرور ضعيفة جداً');
  }

  if (!isValidGradeSection(body.gradeId, body.sectionId)) {
    return errorResponse('INVALID_SECTION', 'الشعبة غير متوافقة مع الصف المحدد');
  }

  const classGroupId = `class_${body.gradeId}_${body.sectionId.toUpperCase()}`;
  const normalizedFullName = body.fullName.trim().replace(/\s+/g, ' ');
  const normalizedSectionId = body.sectionId.toUpperCase();
  const normalizedEmail = body.email?.trim() || null;

  const deviceIdentity = resolveDeviceIdentity(request, body.deviceId, body.platform, body.appVersion);
  if (!deviceIdentity) {
    return errorResponse('INVALID_DEVICE_ID', 'معرّف الجهاز غير صالح. حدّث التطبيق وحاول مجدداً.', 400);
  }

  const rawIdempotencyKey = request.headers.get('Idempotency-Key')?.trim() || '';
  if (rawIdempotencyKey && !/^[A-Za-z0-9._:-]{8,128}$/.test(rawIdempotencyKey)) {
    return errorResponse('INVALID_IDEMPOTENCY_KEY', 'مفتاح عدم التكرار غير صالح.', 400);
  }

  const now = Date.now();
  let idempotencyReserved = false;
  let activeLeaseUpdatedAt = now;
  let requestFingerprint = '';

  if (rawIdempotencyKey) {
    const passwordFingerprint = await hashString(body.password, pepper);
    requestFingerprint = await hashString(
      JSON.stringify({
        phone: normalizedPhone,
        fullName: normalizedFullName,
        gradeId: body.gradeId,
        sectionId: normalizedSectionId,
        email: normalizedEmail || '',
        passwordFingerprint,
      }),
      pepper
    );

    // Purge expired idempotency rows (both abandoned expired leases and expired 24h replay records).
    await env.DB.prepare(
      `DELETE FROM auth_idempotency_keys WHERE expires_at <= ?`
    ).bind(now).run();

    const reserveLease = async () => env.DB.prepare(
      `INSERT OR IGNORE INTO auth_idempotency_keys
       (route, idempotency_key, request_hash, status, created_at, updated_at, expires_at)
       VALUES (?, ?, ?, 'PROCESSING', ?, ?, ?)`
    ).bind(
      REGISTER_IDEMPOTENCY_ROUTE,
      rawIdempotencyKey,
      requestFingerprint,
      now,
      now,
      now + IDEMPOTENCY_PROCESSING_LEASE_MS
    ).run();

    const loadRecord = async () => env.DB.prepare(
      `SELECT request_hash, status, response_status, encrypted_response_payload, updated_at, expires_at
       FROM auth_idempotency_keys
       WHERE route = ? AND idempotency_key = ?`
    ).bind(REGISTER_IDEMPOTENCY_ROUTE, rawIdempotencyKey).first<IdempotencyLookupRow>();

    let reserveRes = await reserveLease();
    if (reserveRes.meta?.changes !== 1) {
      let existingRecord = await loadRecord();
      if (!existingRecord) {
        reserveRes = await reserveLease();
        if (reserveRes.meta?.changes !== 1) {
          existingRecord = await loadRecord();
        }
      }

      if (reserveRes.meta?.changes !== 1) {
        if (!existingRecord) {
          return errorResponse(
            'REGISTRATION_IN_PROGRESS',
            'طلب إنشاء الحساب قيد المعالجة حالياً. يرجى الانتظار قليلاً ثم إعادة المحاولة.',
            409
          );
        }

        if (existingRecord.request_hash !== requestFingerprint) {
          return errorResponse(
            'IDEMPOTENCY_KEY_CONFLICT',
            'تم استخدام مفتاح عدم التكرار نفسه مع بيانات تسجيل مختلفة.',
            409
          );
        }

        if (existingRecord.status === 'COMPLETED' && existingRecord.encrypted_response_payload) {
          return replayCompletedIdempotencyRecord(existingRecord, pepper);
        }

        if (existingRecord.status === 'PROCESSING') {
          const isLeaseExpired =
            existingRecord.expires_at <= now ||
            (now - existingRecord.updated_at) >= IDEMPOTENCY_PROCESSING_LEASE_MS;

          if (!isLeaseExpired) {
            return errorResponse(
              'REGISTRATION_IN_PROGRESS',
              'طلب إنشاء الحساب قيد المعالجة حالياً. يرجى الانتظار قليلاً ثم إعادة المحاولة.',
              409
            );
          }

          // Atomic compare-and-swap lease recovery for a crashed Worker record only.
          const takeoverRes = await env.DB.prepare(
            `UPDATE auth_idempotency_keys
             SET updated_at = ?, expires_at = ?
             WHERE route = ? AND idempotency_key = ? AND status = 'PROCESSING' AND updated_at = ? AND request_hash = ?`
          ).bind(
            now,
            now + IDEMPOTENCY_PROCESSING_LEASE_MS,
            REGISTER_IDEMPOTENCY_ROUTE,
            rawIdempotencyKey,
            existingRecord.updated_at,
            requestFingerprint
          ).run();

          if (takeoverRes.meta?.changes !== 1) {
            const latestAfterRace = await loadRecord();
            if (latestAfterRace?.status === 'COMPLETED' &&
                latestAfterRace.request_hash === requestFingerprint &&
                latestAfterRace.encrypted_response_payload) {
              return replayCompletedIdempotencyRecord(latestAfterRace, pepper);
            }
            return errorResponse(
              'REGISTRATION_IN_PROGRESS',
              'طلب إنشاء الحساب قيد المعالجة حالياً. يرجى الانتظار قليلاً ثم إعادة المحاولة.',
              409
            );
          }
          activeLeaseUpdatedAt = now;
        } else {
          return errorResponse(
            'REGISTRATION_IN_PROGRESS',
            'طلب إنشاء الحساب قيد المعالجة حالياً. يرجى الانتظار قليلاً ثم إعادة المحاولة.',
            409
          );
        }
      }
    }

    idempotencyReserved = true;
    activeLeaseUpdatedAt = now;
  }

  try {
    const existingUser = await env.DB.prepare(
      `SELECT id, password_hash, grade_id, section_id, status FROM users WHERE phone_number = ?`
    ).bind(normalizedPhone).first<{ id: string; password_hash: string; grade_id: number; section_id: string; status?: string }>();

    if (existingUser) {
      if (idempotencyReserved) {
        await releaseProcessingIdempotencyKey(env, rawIdempotencyKey, activeLeaseUpdatedAt);
      }
      if (existingUser.status === 'DISABLED') return errorResponse('ACCOUNT_DISABLED', 'هذا الحساب موقوف من قِبل إدارة المنظومة، يرجى التواصل مع الإدارة', 403);
      // Registration is creation-only. Missing/expired sessions are normal after logout.
      const storedClassGroupId = `class_${existingUser.grade_id}_${existingUser.section_id.toUpperCase()}`;
      const storedClassMembership = await env.DB.prepare(`SELECT status FROM group_members WHERE group_id = ? AND user_id = ?`)
        .bind(storedClassGroupId, existingUser.id).first<{ status: string }>();
      if (storedClassMembership?.status === 'BANNED') {
        return errorResponse('GROUP_BANNED', 'تم حظرك من هذه المجموعة، ولا يمكن استعادة عضويتك عبر إعادة التسجيل', 403);
      }
      return errorResponse('PHONE_EXISTS', 'رقم الهاتف مسجل مسبقًا. سجّل الدخول أو استخدم رمز الاسترداد؛ لا يمكن تغيير الصف أو إعادة تنشيط عضوية عبر التسجيل.', 409);
    }

    const userId = generateId('user');

    // Fail early for incomplete-registration repair when this account already uses
    // all three other device slots. The final insert also checks the limit atomically.
    if (await isDeviceLimitReached(env, userId, deviceIdentity.deviceId, now)) {
      if (idempotencyReserved) {
        await releaseProcessingIdempotencyKey(env, rawIdempotencyKey, activeLeaseUpdatedAt);
      }
      return errorResponse(
        'DEVICE_LIMIT_REACHED',
        'وصلت إلى الحد الأقصى وهو 3 أجهزة نشطة للحساب. أزل جهازاً قديماً من الإعدادات ثم أعد المحاولة.',
        403
      );
    }

    const { hash: passwordHash } = await hashPassword(body.password, pepper);
    const recoveryCode = generateRecoveryCode();
    const recoveryCodeHash = await hashString(recoveryCode.replace(/[\s\-]/g, '').toUpperCase(), pepper);

    const gradeNameMap: Record<number, string> = {
      7: 'الصف السابع',
      8: 'الصف الثامن',
      9: 'الصف التاسع',
      10: 'الأول الثانوي',
      11: 'الثاني الثانوي',
      12: 'الثالث الثانوي'
    };
    const groupName = `${gradeNameMap[body.gradeId]} — شعبة (${normalizedSectionId})`;
    const academicYear = await getCurrentAcademicYearId(env.DB);

    const token = generateRandomToken();
    const tokenHash = await hashString(token, pepper);
    const sessionId = generateId('sess');
    const expiresAt = now + 90 * 24 * 3600 * 1000;

    // Registration also stores a durable credential record and encrypted private notification.
    const recoveryTokenId = generateId('rec_tok');
    const recoveryPayload = await encryptSensitivePayload(JSON.stringify({ recoveryCode }), pepper);

    const responseBody = {
      success: true,
      token,
      recoveryCode,
      user: {
        id: userId,
        fullName: normalizedFullName,
        phoneNumber: normalizedPhone,
        gradeId: body.gradeId,
        sectionId: normalizedSectionId,
        role: Role.STUDENT,
        defaultGroupId: classGroupId,
      },
    };

    // Single atomic batch execution for all registration entities
    const batchStatements = [];

    batchStatements.push(
      env.DB.prepare(
        `INSERT INTO users (id, phone_number, password_hash, full_name, grade_id, section_id, email, recovery_code_hash, role, last_seen, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(userId, normalizedPhone, passwordHash, normalizedFullName,
        body.gradeId, normalizedSectionId, normalizedEmail, recoveryCodeHash, Role.STUDENT, now, now, now)
    );

    batchStatements.push(...buildRecoveryCodeRotationStatements(
      env.DB, userId, recoveryTokenId, recoveryCodeHash, recoveryPayload, userId, now
    ));

    batchStatements.push(
      env.DB.prepare(
        `INSERT OR IGNORE INTO groups (id, name, type, description, academic_year_id, created_at)
         VALUES (?, ?, ?, ?, ?, ?)`
      ).bind(classGroupId, groupName, 'CLASS', `المجموعة الدراسية الرسمية لـ ${groupName}`, academicYear, now)
    );

    batchStatements.push(
      env.DB.prepare(
        `INSERT OR IGNORE INTO group_sections (group_id, grade_id, section_id)
         VALUES (?, ?, ?)`
      ).bind(classGroupId, body.gradeId, normalizedSectionId)
    );

    // Registration only creates the first class membership; it never reactivates an existing one.
    batchStatements.push(env.DB.prepare(`INSERT OR IGNORE INTO group_members (group_id, user_id, role, status, joined_at) VALUES (?, ?, ?, 'ACTIVE', ?)`).bind(classGroupId, userId, Role.STUDENT, now));

    const deviceSessionStatements = buildNewDeviceSessionStatements(env, {
      userId,
      deviceId: deviceIdentity.deviceId,
      sessionId,
      tokenHash,
      expiresAt,
      platform: deviceIdentity.platform,
      appVersion: deviceIdentity.appVersion,
      now,
    });
    const sessionInsertResultIndex = batchStatements.length + 1;
    batchStatements.push(...deviceSessionStatements);

    if (idempotencyReserved) {
      const completedAt = Date.now();
      const encryptedResponsePayload = await encryptSensitivePayload(JSON.stringify(responseBody), pepper);
      batchStatements.push(
        env.DB.prepare(
          `UPDATE auth_idempotency_keys
           SET status = 'COMPLETED', response_status = 200, encrypted_response_payload = ?, updated_at = ?, expires_at = ?
           WHERE route = ? AND idempotency_key = ? AND status = 'PROCESSING'`
        ).bind(
          encryptedResponsePayload,
          completedAt,
          completedAt + IDEMPOTENCY_KEY_TTL_MS,
          REGISTER_IDEMPOTENCY_ROUTE,
          rawIdempotencyKey
        )
      );
    }

    let registrationResults: any[] = [];
    if (typeof env.DB.batch === 'function') {
      registrationResults = await env.DB.batch(batchStatements);
    } else {
      for (const stmt of batchStatements) {
        registrationResults.push(await stmt.run());
      }
    }

    if (registrationResults[sessionInsertResultIndex]?.meta?.changes !== 1) {
      if (idempotencyReserved) {
        await releaseProcessingIdempotencyKey(env, rawIdempotencyKey, activeLeaseUpdatedAt);
      }
      return errorResponse(
        'DEVICE_LIMIT_REACHED',
        'وصلت إلى الحد الأقصى وهو 3 أجهزة نشطة للحساب. أزل جهازاً قديماً من أحد أجهزتك ثم أعد المحاولة.',
        403
      );
    }

    return jsonResponse(responseBody);
  } catch (error: any) {
    if (idempotencyReserved) {
      await releaseProcessingIdempotencyKey(env, rawIdempotencyKey, activeLeaseUpdatedAt);
    }
    const msg = String(error?.message || '');
    if (msg.includes('UNIQUE constraint failed') && msg.includes('phone_number')) {
      if (rawIdempotencyKey && requestFingerprint) {
        const completedAfterRace = await env.DB.prepare(
          `SELECT request_hash, status, response_status, encrypted_response_payload, updated_at, expires_at
           FROM auth_idempotency_keys
           WHERE route = ? AND idempotency_key = ?`
        ).bind(REGISTER_IDEMPOTENCY_ROUTE, rawIdempotencyKey).first<IdempotencyLookupRow>();
        if (completedAfterRace?.status === 'COMPLETED' &&
            completedAfterRace.request_hash === requestFingerprint &&
            completedAfterRace.encrypted_response_payload) {
          return replayCompletedIdempotencyRecord(completedAfterRace, pepper);
        }
      }
      return errorResponse('PHONE_EXISTS', 'رقم الهاتف مسجل مسبقًا. سجّل الدخول أو استخدم رمز الاسترداد؛ لا يمكن تغيير الصف أو إعادة تنشيط عضوية عبر التسجيل.', 409);
    }
    throw error;
  }
}

export async function handleLogin(request: Request, env: Env): Promise<Response> {
  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) {
    return errorResponse('CONFIG_ERROR', 'مفتاح التشفير السري غير مهيأ في الخادم', 500);
  }

  const body = await request.json() as {
    phoneNumber?: string;
    password?: string;
    deviceId?: string;
    appVersion?: string;
    platform?: string;
  };

  if (!body.phoneNumber || !body.password) {
    return errorResponse('INVALID_INPUT', 'يرجى إدخال رقم الهاتف وكلمة المرور');
  }

  const phoneVal = validateYemenPhoneNumber(body.phoneNumber);
  const normalizedPhone = phoneVal.isValid ? phoneVal.normalized : body.phoneNumber.trim();

  const user = await env.DB.prepare(
    `SELECT id, phone_number, full_name, grade_id, section_id, role, password_hash, status
     FROM users WHERE phone_number = ?`
  ).bind(normalizedPhone).first<{
    id: string;
    phone_number: string;
    full_name: string;
    grade_id: number;
    section_id: string;
    role: string;
    password_hash: string;
    status?: string;
  }>();

  if (!user) {
    return errorResponse('INVALID_CREDENTIALS', 'رقم الهاتف أو كلمة المرور غير صحيحة');
  }

  const verification = await verifyPasswordWithDetails(body.password, user.password_hash, pepper);
  if (!verification.isValid) {
    return errorResponse('INVALID_CREDENTIALS', 'رقم الهاتف أو كلمة المرور غير صحيحة');
  }

  if (user.status === 'DISABLED') {
    return errorResponse('ACCOUNT_DISABLED', 'تم تجميد هذا الحساب من قِبل إدارة المنظومة', 403);
  }

  const now = Date.now();

  // TA-21: Check and atomically consume a single-use temporary password.
  // Fail closed: a storage error must never turn an unchecked temporary credential into a login.
  try {
    const tempToken = await env.DB.prepare(
      `SELECT id, expires_at, max_uses, uses_count, revoked FROM user_recovery_tokens
       WHERE user_id = ? AND type = 'TEMP_PASSWORD'
       ORDER BY created_at DESC LIMIT 1`
    ).bind(user.id).first<{
      id: string;
      expires_at: number;
      max_uses: number;
      uses_count: number;
      revoked: number;
    }>();

    if (tempToken) {
      if (tempToken.revoked || now >= tempToken.expires_at || tempToken.uses_count >= tempToken.max_uses) {
        return errorResponse('CREDENTIALS_EXPIRED', 'انتهت صلاحية كلمة المرور المؤقتة، يرجى طلب إعادة إصدار جديدة من إدارة المنظومة', 401);
      }

      // Conditional UPDATE makes consumption safe against concurrent login attempts.
      const consumeResult = await env.DB.prepare(
        `UPDATE user_recovery_tokens
         SET uses_count = uses_count + 1, used_at = ?, revoked = 1
         WHERE id = ? AND revoked = 0 AND expires_at > ? AND uses_count < max_uses`
      ).bind(now, tempToken.id, now).run();

      if (consumeResult.meta?.changes !== 1) {
        return errorResponse('CREDENTIALS_EXPIRED', 'انتهت صلاحية كلمة المرور المؤقتة أو تم استخدامها بالفعل، يرجى طلب إعادة إصدار جديدة من إدارة المنظومة', 401);
      }
    }
  } catch (err) {
    console.error('Failed to validate or consume temporary login credential:', err);
    return errorResponse(
      'AUTHENTICATION_UNAVAILABLE',
      'تعذر التحقق من صلاحية بيانات الدخول المؤقتة حالياً. يرجى المحاولة لاحقاً.',
      503
    );
  }

  // Transparently upgrade legacy hash or rehash with current configured secret pepper
  if (verification.needsRehash || !user.password_hash.startsWith('pbkdf2$')) {
    const { hash: newPbkdf2Hash } = await hashPassword(body.password, pepper);
    await env.DB.prepare(`UPDATE users SET password_hash = ? WHERE id = ?`).bind(newPbkdf2Hash, user.id).run();
  }

  await env.DB.prepare(`UPDATE users SET last_seen = ? WHERE id = ?`).bind(now, user.id).run();

  const deviceIdentity = resolveDeviceIdentity(request, body.deviceId, body.platform, body.appVersion);
  if (!deviceIdentity) {
    return errorResponse('INVALID_DEVICE_ID', 'معرّف الجهاز غير صالح. حدّث التطبيق وحاول مجدداً.', 400);
  }

  const token = generateRandomToken();
  const tokenHash = await hashString(token, pepper);
  const sessionId = generateId('sess');
  const expiresAt = now + 90 * 24 * 3600 * 1000;

  let sessionCreated = false;
  try {
    sessionCreated = await createDeviceSession(env, {
      userId: user.id,
      deviceId: deviceIdentity.deviceId,
      sessionId,
      tokenHash,
      expiresAt,
      platform: deviceIdentity.platform,
      appVersion: deviceIdentity.appVersion,
      now,
    });
  } catch (error) {
    console.error('Failed to create device session:', error);
    return errorResponse('SESSION_STORE_UNAVAILABLE', 'تعذر إنشاء جلسة الجهاز حالياً. يرجى المحاولة لاحقاً.', 503);
  }

  if (!sessionCreated) {
    return errorResponse(
      'DEVICE_LIMIT_REACHED',
      'وصلت إلى الحد الأقصى وهو 3 أجهزة نشطة للحساب. افتح الإعدادات من جهاز مسجل، وأزل جهازاً قديماً ثم أعد تسجيل الدخول.',
      403
    );
  }

  const classGroupId = (user.grade_id && user.section_id && normalizeRole(user.role) !== Role.ADMIN) ? `class_${user.grade_id}_${user.section_id}` : '';

  return jsonResponse({
    success: true,
    token,
    user: {
      id: user.id,
      fullName: user.full_name,
      phoneNumber: user.phone_number,
      gradeId: normalizeRole(user.role) === Role.ADMIN ? null : user.grade_id,
      sectionId: normalizeRole(user.role) === Role.ADMIN ? null : user.section_id,
      role: sanitizePublicRole(user.role),
      defaultGroupId: classGroupId,
    },
  });
}

export async function handleLoginWithRecoveryCode(request: Request, env: Env): Promise<Response> {
  const pepper = env.SESSION_PEPPER || env.PASSWORD_PEPPER;
  if (!pepper) {
    return errorResponse('CONFIG_ERROR', 'مفتاح التشفير السري غير مهيأ في الخادم', 500);
  }

  const body = await request.json() as {
    recoveryCode?: string;
    deviceId?: string;
    platform?: string;
    appVersion?: string;
  };

  if (!body.recoveryCode || !body.recoveryCode.trim()) {
    return errorResponse('INVALID_INPUT', 'يرجى إدخال رمز الاسترداد السري');
  }

  const cleanCode = body.recoveryCode.replace(/[\s\-]/g, '').toUpperCase();
  const recoveryHash = await hashString(cleanCode, pepper);
  // Preserve the exact hash format that matched the user row; issuance metadata can
  // remain keyed by the legacy hash until the credential is consumed.
  let matchedRecoveryHash = recoveryHash;

  let user = await env.DB.prepare(
    `SELECT id, phone_number, full_name, grade_id, section_id, role, status
     FROM users WHERE recovery_code_hash = ?`
  ).bind(recoveryHash).first<{
    id: string;
    phone_number: string;
    full_name: string;
    grade_id: number;
    section_id: string;
    role: string;
    status?: string;
  }>();

  // Backward compatibility fallback: verify against legacy default pepper if secret changed
  if (!user && pepper !== LEGACY_DEFAULT_PEPPER) {
    const legacyRecoveryHash = await hashString(cleanCode, LEGACY_DEFAULT_PEPPER);
    user = await env.DB.prepare(
      `SELECT id, phone_number, full_name, grade_id, section_id, role, status
       FROM users WHERE recovery_code_hash = ?`
    ).bind(legacyRecoveryHash).first<{
      id: string;
      phone_number: string;
      full_name: string;
      grade_id: number;
      section_id: string;
      role: string;
      status?: string;
    }>();

    if (user) {
      matchedRecoveryHash = legacyRecoveryHash;
    }
  }

  if (!user) {
    return errorResponse('INVALID_RECOVERY_CODE', 'رمز الاسترداد السري غير صحيح أو غير موجود');
  }

  if (user.status === 'DISABLED') {
    return errorResponse('ACCOUNT_DISABLED', 'تم تجميد هذا الحساب من قِبل إدارة المنظومة', 403);
  }

  const now = Date.now();
  const deviceIdentity = resolveDeviceIdentity(request, body.deviceId, body.platform, body.appVersion);
  if (!deviceIdentity) {
    return errorResponse('INVALID_DEVICE_ID', 'معرّف الجهاز غير صالح. حدّث التطبيق وحاول مجدداً.', 400);
  }
  if (await isDeviceLimitReached(env, user.id, deviceIdentity.deviceId, now)) {
    return errorResponse(
      'DEVICE_LIMIT_REACHED',
      'وصلت إلى الحد الأقصى وهو 3 أجهزة نشطة للحساب. أزل جهازاً قديماً من الإعدادات قبل استخدام رمز الاسترداد.',
      403
    );
  }

  // Recovery codes are permanent and reusable until changed or revoked. A legacy hash without
  // an issuance row remains valid because users.recovery_code_hash is the authoritative match.
  let recoveryToken: { id: string; type: string; revoked: number } | null;
  try {
    recoveryToken = await env.DB.prepare(`
      SELECT id, type, revoked FROM user_recovery_tokens
      WHERE token_hash = ? AND user_id = ? ORDER BY created_at DESC LIMIT 1
    `).bind(matchedRecoveryHash, user.id).first<{ id: string; type: string; revoked: number }>();
  } catch (error) {
    console.error('Failed to validate recovery-token state:', error);
    return errorResponse('AUTHENTICATION_UNAVAILABLE', 'تعذر التحقق من صلاحية رمز الاسترداد حالياً. يرجى المحاولة لاحقاً.', 503);
  }
  if (recoveryToken && recoveryToken.revoked === 1) {
    return errorResponse('RECOVERY_CODE_REVOKED', 'تم إلغاء رمز الاسترداد هذا. استخدم الرمز الأحدث أو اطلب رمزاً جديداً.', 400);
  }
  if (recoveryToken && recoveryToken.type !== 'RECOVERY_CODE') {
    return errorResponse('INVALID_RECOVERY_CODE', 'بيانات الاعتماد المقدمة ليست رمز استرداد صالحاً', 400);
  }

  const token = generateRandomToken();
  const tokenHash = await hashString(token, pepper);
  const sessionId = generateId('sess');
  const expiresAt = now + 90 * 24 * 3600 * 1000;
  let reservedSession = false;
  try {
    reservedSession = await createDeviceSession(env, {
      userId: user.id, deviceId: deviceIdentity.deviceId, sessionId, tokenHash, expiresAt,
      platform: deviceIdentity.platform, appVersion: deviceIdentity.appVersion, now,
    });
  } catch (error) {
    console.error('Failed to reserve a device slot for recovery login:', error);
    return errorResponse('SESSION_STORE_UNAVAILABLE', 'تعذر إنشاء جلسة الجهاز حالياً. يرجى المحاولة لاحقاً.', 503);
  }
  if (!reservedSession) {
    return errorResponse('DEVICE_LIMIT_REACHED', 'وصلت إلى الحد الأقصى وهو 3 أجهزة نشطة للحساب. أزل جهازاً قديماً من الإعدادات قبل استخدام رمز الاسترداد.', 403);
  }
  let credentialStillCurrent;
  try {
    credentialStillCurrent = await env.DB.prepare(`
      UPDATE users
      SET last_seen = ?
      WHERE id = ? AND recovery_code_hash = ?
        AND (? IS NULL OR EXISTS (
          SELECT 1 FROM user_recovery_tokens
          WHERE id = ? AND user_id = ? AND token_hash = ?
            AND type = 'RECOVERY_CODE' AND revoked = 0
        ))
    `).bind(
      now,
      user.id,
      matchedRecoveryHash,
      recoveryToken?.id ?? null,
      recoveryToken?.id ?? null,
      user.id,
      matchedRecoveryHash
    ).run();
  } catch (error) {
    await revokeCreatedDeviceSession(env, user.id, deviceIdentity.deviceId, sessionId).catch(cleanupError =>
      console.error('Failed to clean up recovery session after credential revalidation error:', cleanupError)
    );
    console.error('Failed to revalidate permanent recovery credential:', error);
    return errorResponse('AUTHENTICATION_UNAVAILABLE', 'تعذر إكمال التحقق من رمز الاسترداد بأمان. يرجى المحاولة لاحقاً.', 503);
  }

  if (credentialStillCurrent.meta?.changes !== 1) {
    await revokeCreatedDeviceSession(env, user.id, deviceIdentity.deviceId, sessionId).catch(cleanupError =>
      console.error('Failed to clean up recovery session after credential rotation:', cleanupError)
    );
    return errorResponse('RECOVERY_CODE_REVOKED', 'تم تغيير أو إلغاء رمز الاسترداد أثناء تسجيل الدخول. استخدم الرمز الأحدث.', 409);
  }

  const classGroupId = (user.grade_id && user.section_id && normalizeRole(user.role) !== Role.ADMIN) ? `class_${user.grade_id}_${user.section_id}` : '';

  return jsonResponse({
    success: true,
    token,
    user: {
      id: user.id,
      fullName: user.full_name,
      phoneNumber: user.phone_number,
      gradeId: normalizeRole(user.role) === Role.ADMIN ? null : user.grade_id,
      sectionId: normalizeRole(user.role) === Role.ADMIN ? null : user.section_id,
      role: sanitizePublicRole(user.role),
      defaultGroupId: classGroupId,
    },
  });
}
