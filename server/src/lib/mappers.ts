import { sanitizePublicRole } from './roles';

export function mapGroup(r: any, defaultRole = 'MEMBER') {
  const rawRole = r.role ?? defaultRole;
  return {
    id: r.id,
    name: r.name,
    type: r.type,
    description: r.description ?? null,
    icon: r.icon ?? null,
    role: sanitizePublicRole(rawRole),
    memberCount: Number(r.member_count ?? r.memberCount ?? 1),
    // Unknown/missing visibility must never be promoted to PUBLIC by a mapper default.
    visibility: (() => {
      const value = typeof r.visibility === 'string' ? r.visibility.trim().toUpperCase() : '';
      return value === 'PUBLIC' || value === 'PRIVATE' ? value : 'PRIVATE';
    })(),
    chatPolicy: (r.chat_policy || r.chatPolicy || 'MEMBERS').toUpperCase(),
    membershipStatus: r.membership_status ?? r.membershipStatus ?? null,
  };
}

export function mapScheduleSlot(r: any) {
  return {
    id: r.id,
    dayOfWeek: Number(r.day_of_week ?? r.dayOfWeek),
    slotOrder: Number(r.slot_order ?? r.slotOrder),
    subjectId: r.subject_id ?? r.subjectId,
    subjectName: r.subject_name ?? r.subjectName ?? '',
    subjectIcon: r.subject_icon ?? r.subjectIcon ?? '📚',
    colorHex: r.color_hex ?? r.colorHex ?? null,
    startTime: r.start_time ?? r.startTime ?? null,
    endTime: r.end_time ?? r.endTime ?? null,
  };
}

export function mapHomework(r: any) {
  return {
    id: r.id,
    groupId: r.group_id ?? r.groupId,
    studyDate: r.study_date ?? r.studyDate,
    dueDate: r.due_date ?? r.dueDate,
    subjectId: r.subject_id ?? r.subjectId,
    title: r.title,
    details: r.details ?? null,
    pageNumbers: r.page_numbers ?? r.pageNumbers ?? null,
    questionNumbers: r.question_numbers ?? r.questionNumbers ?? null,
    taskType: r.task_type ?? r.taskType ?? 'HOMEWORK',
    createdBy: r.created_by ?? r.createdBy ?? '',
    subjectName: r.subject_name ?? r.subjectName ?? '',
    subjectIcon: r.subject_icon ?? r.subjectIcon ?? '📝',
    colorHex: r.color_hex ?? r.colorHex ?? '#00E5FF',
    mediaUrls: (() => {
      if (Array.isArray(r.media_urls)) return r.media_urls;
      if (Array.isArray(r.mediaUrls)) return r.mediaUrls;
      if (typeof r.media_urls === 'string' && r.media_urls.trim()) {
        try { return JSON.parse(r.media_urls); } catch { return []; }
      }
      if (typeof r.mediaUrls === 'string' && r.mediaUrls.trim()) {
        try { return JSON.parse(r.mediaUrls); } catch { return []; }
      }
      return [];
    })(),
    isOfficial: Boolean(r.is_official ?? r.isOfficial ?? false),
    isCompleted: Boolean(r.is_completed ?? r.isCompleted ?? false),
    createdAt: Number(r.created_at ?? r.createdAt ?? Date.now()),
  };
}

export function mapExam(r: any) {
  const rawExamType = r.exam_type ?? r.examType ?? 'MONTHLY';
  return {
    id: r.id,
    groupId: r.group_id ?? r.groupId,
    examDate: r.exam_date ?? r.examDate,
    subjectId: r.subject_id ?? r.subjectId,
    title: r.title,
    requiredChapters: r.required_chapters ?? r.requiredChapters ?? null,
    notes: r.notes ?? null,
    subjectName: r.subject_name ?? r.subjectName ?? '',
    subjectIcon: r.subject_icon ?? r.subjectIcon ?? '🔴',
    colorHex: r.color_hex ?? r.colorHex ?? '#FF3366',
    // QUIZ was retired; keep legacy rows visible under the supported MONTHLY category.
    examType: rawExamType === 'QUIZ' ? 'MONTHLY' : rawExamType,
    isOfficial: Boolean(r.is_official ?? r.isOfficial ?? false),
    createdBy: r.created_by ?? r.createdBy ?? '',
    isCompleted: Boolean(r.is_completed ?? r.isCompleted ?? false),
    createdAt: Number(r.created_at ?? r.createdAt ?? Date.now()),
  };
}

export function mapSchoolEvent(r: any) {
  const groupId = r.group_id ?? r.groupId;
  return {
    id: r.id,
    groupId,
    eventDate: r.event_date ?? r.eventDate,
    timeStr: r.time_str ?? r.timeStr ?? null,
    title: r.title,
    description: r.description ?? null,
    category: r.category ?? 'ACTIVITY',
    location: r.location ?? null,
    sourceName: r.source_name ?? r.created_by_name ?? (groupId === 'all' ? 'إدارة المدرسة' : null),
    createdBy: r.created_by ?? r.createdBy ?? '',
    isOfficial: Boolean(r.is_official ?? r.isOfficial ?? false),
    createdAt: Number(r.created_at ?? r.createdAt ?? Date.now()),
  };
}

export function mapContent(r: any, media: any[] = []) {
  return {
    id: r.id,
    groupId: r.group_id ?? r.groupId,
    studyDate: r.study_date ?? r.studyDate,
    subjectId: r.subject_id ?? r.subjectId,
    type: r.type ?? 'LESSON',
    title: r.title,
    description: r.description ?? null,
    createdBy: r.created_by ?? r.createdBy ?? '',
    authorName: r.author_name ?? r.authorName ?? '',
    authorGradeSection: r.author_grade_section ?? r.authorGradeSection ?? '',
    viewsCount: Number(r.views_count ?? r.viewsCount ?? 0),
    usefulCount: Number(r.useful_count ?? r.usefulCount ?? 0),
    createdAt: Number(r.created_at ?? r.createdAt ?? Date.now()),
    subjectName: r.subject_name ?? r.subjectName ?? '',
    subjectIcon: r.subject_icon ?? r.subjectIcon ?? '📚',
    colorHex: r.color_hex ?? r.colorHex ?? '#00E5FF',
    media: media.map(m => ({
      id: m.id,
      pageOrder: Number(m.page_order ?? m.pageOrder ?? 1),
      url: m.url,
      mimeType: m.mime_type ?? m.mimeType ?? 'image/jpeg',
      fileSize: Number(m.file_size ?? m.fileSize ?? 0),
      checksum: m.checksum ?? null,
    })),
  };
}

export function mapIssue(r: any) {
  return {
    id: r.id,
    groupId: r.group_id ?? r.groupId,
    subjectId: r.subject_id ?? r.subjectId ?? null,
    homeworkId: r.homework_id ?? r.homeworkId ?? null,
    examId: r.exam_id ?? r.examId ?? null,
    title: r.title,
    description: r.description ?? null,
    status: r.status ?? 'OPEN',
    bestCommentId: r.best_comment_id ?? r.bestCommentId ?? null,
    authorName: r.author_name ?? r.authorName ?? '',
    createdByUserId: r.created_by ?? r.createdByUserId ?? '',
    subjectName: r.subject_name ?? r.subjectName ?? null,
    subjectIcon: r.subject_icon ?? r.subjectIcon ?? null,
    commentsCount: Number(r.comments_count ?? r.commentsCount ?? 0),
    createdAt: Number(r.created_at ?? r.createdAt ?? Date.now()),
  };
}

export function mapIssueComment(r: any) {
  return {
    id: r.id,
    issueId: r.issue_id ?? r.issueId,
    userId: r.user_id ?? r.userId,
    authorName: r.author_name ?? r.authorName ?? '',
    comment: r.comment,
    isBestAnswer: Boolean(r.is_best_answer ?? r.isBestAnswer ?? false),
    isTeacherAnswer: Boolean(r.is_teacher_answer ?? r.isTeacherAnswer ?? false),
    createdAt: Number(r.created_at ?? r.createdAt ?? Date.now()),
  };
}

export function mapChatMessage(r: any) {
  const messageType = (r.message_type ?? r.messageType ?? 'USER').toString().toUpperCase();
  const systemEventPayload = r.system_event_payload ?? r.systemEventPayload ?? null;
  let parsedPayload: Record<string, unknown> = {};
  if (typeof systemEventPayload === 'string') {
    try {
      const parsed = JSON.parse(systemEventPayload) as unknown;
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        parsedPayload = parsed as Record<string, unknown>;
      }
    } catch {
      parsedPayload = {};
    }
  }
  const displayText = typeof parsedPayload.displayText === 'string' ? parsedPayload.displayText : '';
  return {
    id: r.id,
    groupId: r.group_id ?? r.groupId,
    senderId: r.sender_id ?? r.senderId ?? (messageType === 'SYSTEM' ? 'SYSTEM_EVENT' : ''),
    senderName: r.sender_name ?? r.senderName ?? (messageType === 'SYSTEM' ? 'Tanweer' : ''),
    senderGradeSection: r.sender_grade_section ?? r.senderGradeSection ?? '',
    text: r.text ?? displayText,
    timestamp: Number(r.timestamp ?? Date.now()),
    replyToMessageId: r.reply_to_message_id ?? r.replyToMessageId ?? null,
    topicId: r.topic_id ?? r.topicId ?? null,
    messageType,
    pollId: r.poll_id ?? r.pollId ?? null,
    systemEventType: r.system_event_type ?? r.systemEventType ?? null,
    systemEventPayload,
    editedAt: r.edited_at ?? r.editedAt ?? null,
    deletedAt: r.deleted_at ?? r.deletedAt ?? null,
    recipientCount: Number(r.recipient_count ?? r.recipientCount ?? 0),
    deliveredCount: Number(r.delivered_count ?? r.deliveredCount ?? 0),
    readCount: Number(r.read_count ?? r.readCount ?? 0),
    readReceiptEligibleCount: Number(r.read_receipt_eligible_count ?? r.readReceiptEligibleCount ?? 0),
    reactions: r.reactions ?? [],
    status: (r.delivery_status ?? r.status ?? 'SENT_TO_SERVER').toString().toUpperCase(),
    attachmentId: r.attachment_id ?? r.attachmentId ?? null,
    attachmentFileName: r.attachment_file_name ?? r.attachmentFileName ?? null,
    attachmentMimeType: r.attachment_mime_type ?? r.attachmentMimeType ?? null,
    isPinned: Number(r.is_pinned ?? r.isPinned ?? 0) === 1,
    pinnedAt: r.pinned_at == null && r.pinnedAt == null ? null : Number(r.pinned_at ?? r.pinnedAt),
    attachmentFileSize: r.attachment_file_size == null && r.attachmentFileSize == null ? null : Number(r.attachment_file_size ?? r.attachmentFileSize),
    attachmentDurationMs: r.attachment_duration_ms == null && r.attachmentDurationMs == null ? null : Number(r.attachment_duration_ms ?? r.attachmentDurationMs),
  };
}
