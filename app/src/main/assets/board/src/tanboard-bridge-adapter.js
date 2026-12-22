/* TanBoard <-> Tanweer Android Bridge Adapter
 * - Keeps https://spahboard-meeting.ninjascribe.workers.dev as the official external sharing provider
 *   (path-scoped strictly to /share and /share.html), while blocking removed AI/Pixabay/legacy endpoints.
 * - Syncs language (ar/en), UI direction (without flipping canvas coordinates), theme, font scale.
 * - Uses ack-based board persistence (requestId + Room commit confirmation) with unified 512 KiB snapshot limit.
 * - Auto-captures generated share ROOMCODE via window.TanBoardHost.onShareRoomCreated without exposing secrets.
 */
(function () {
  'use strict';

  var OFFICIAL_SHARE_HOST = 'spahboard-meeting.ninjascribe.workers.dev';
  var MAX_SNAPSHOT_BYTES = 512 * 1024;
  var SAVE_TIMEOUT_MS = 10000;

  var BLOCKED_HOSTS = [
    'generativelanguage.googleapis.com',
    'pixabay.com',
    'www.pixabay.com',
    'morningboard-api.magd.workers.dev',
    'sapah-board-95e6d.firebaseapp.com',
    'sapah-board-95e6d.firebasestorage.app',
    'sapah-board-95e6d-default-rtdb.firebaseio.com'
  ];

  // Defense-in-depth: block removed AI/Pixabay/legacy-Firebase endpoints while allowing the official share service.
  var nativeFetch = typeof window.fetch === 'function' ? window.fetch.bind(window) : null;
  if (nativeFetch) {
    window.fetch = function tanBoardSafeFetch(input, init) {
      try {
        var rawUrl = typeof input === 'string' ? input : (input && input.url ? input.url : '');
        if (rawUrl) {
          var parsed = new URL(rawUrl, window.location.href);
          var host = parsed.hostname.toLowerCase();
          var isBlocked = BLOCKED_HOSTS.indexOf(host) !== -1 ||
            host.endsWith('.pixabay.com') ||
            (host.endsWith('.firebaseio.com') && host.indexOf('sapah-board-95e6d') !== -1);
          if (isBlocked) {
            return Promise.reject(new Error('Endpoint disabled in TanBoard'));
          }
          if (host === OFFICIAL_SHARE_HOST && parsed.protocol !== 'https:') {
            return Promise.reject(new Error('HTTPS required for TanBoard share service'));
          }
        }
      } catch (_) {}
      return nativeFetch(input, init);
    };
  }

  // Legacy Firebase globals intentionally removed; live sharing runs only on the official Spahboard origin.

  function getHost() {
    return window.TanBoardHost || null;
  }

  function safeJsonParse(raw, fallback) {
    try {
      return raw ? JSON.parse(raw) : fallback;
    } catch (_) {
      return fallback;
    }
  }

  function utf8ByteLength(str) {
    if (typeof TextEncoder === 'function') {
      return new TextEncoder().encode(str).length;
    }
    try {
      return unescape(encodeURIComponent(str)).length;
    } catch (_) {
      return str.length * 2;
    }
  }

  function extractRoomCode(rawUrl) {
    try {
      var parsed = new URL(String(rawUrl || ''), window.location.href);
      var code = parsed.searchParams.get('room') || '';
      return code.replace(/^room_/i, '').trim().toUpperCase();
    } catch (_) {
      return '';
    }
  }

  var state = {
    lang: 'ar',
    theme: 'DARK',
    fontScale: 1.0,
    boardId: '',
    role: 'STUDENT',
    readOnly: false,
    online: true,
    dirty: false,
    saving: false,
    lastSaveError: ''
  };

  var pendingSaves = {};
  var saveSeq = 0;

  var UI_TRANSLATIONS_EN = {
    'السبورة': 'TanBoard',
    'ألعاب السبورة': 'Board Games',
    'سادة (بدون تخطيط)': 'Blank',
    'شبكة مربعات': 'Grid',
    'مستطيل / مسطر عادي': 'Ruled',
    '9 أسطر (واسع)': 'Wide Ruled',
    'حفظ': 'Save',
    'مسح': 'Clear',
    'تراجع': 'Undo',
    'إعادة': 'Redo',
    'إغلاق': 'Close',
    'إلغاء': 'Cancel',
    'تأكيد': 'Confirm',
    'مشاركة': 'Share',
    'صفحة': 'Page',
    'الصفحة': 'Page',
    'إضافة صفحة': 'Add Page',
    'الصفحة السابقة': 'Previous Page',
    'الصفحة التالية': 'Next Page',
    'الألوان': 'Colors',
    'القلم': 'Pen',
    'الممحاة': 'Eraser',
    'الأشكال': 'Shapes',
    'النص': 'Text',
    'المؤشر': 'Cursor',
    'انضمام للسبورة': 'Join TanBoard',
    'السبورة — انضمام للدرس': 'TanBoard — Join Lesson',
    'البث المباشر نشط': 'Live session active'
  };

  function applyDirectionAndLocale(lang) {
    var normalized = String(lang || 'ar').toLowerCase() === 'en' ? 'en' : 'ar';
    state.lang = normalized;
    document.documentElement.lang = normalized;
    document.documentElement.dir = normalized === 'en' ? 'ltr' : 'rtl';
    document.documentElement.setAttribute('data-tanboard-lang', normalized);

    // Ensure canvas & drawing layers keep LTR coordinate geometry regardless of UI direction.
    var styleId = 'tanboard-coord-guard';
    var styleEl = document.getElementById(styleId);
    if (!styleEl) {
      styleEl = document.createElement('style');
      styleEl.id = styleId;
      styleEl.textContent =
        'canvas, #canvas-container, .canvas-wrapper, .drawing-layer { direction: ltr !important; } ' +
        ':root { --tanboard-font-scale: 1; } ' +
        'body.tanboard-theme-light { filter: none; } ' +
        'body.tanboard-theme-amoled { background: #000000 !important; } ' +
        '.tanboard-read-only #canvas-container, .tanboard-read-only .floating-toolbar { pointer-events: none; opacity: 0.92; } ' +
        '.tanboard-read-only #toolbar-show-btn { pointer-events: none; } ' +
        '#tanboard-offline-chip { position: fixed; top: 10px; left: 50%; transform: translateX(-50%); z-index: 1000002; ' +
        '  padding: 5px 14px; border-radius: 999px; font-family: system-ui, sans-serif; font-size: calc(12px * var(--tanboard-font-scale, 1)); ' +
        '  font-weight: 700; color: #0b0f19; background: #fbbf24; box-shadow: 0 6px 18px rgba(0,0,0,0.35); display: none; pointer-events: none; } ' +
        '.tanboard-offline #tanboard-offline-chip { display: inline-flex; align-items: center; gap: 6px; }';
      document.head.appendChild(styleEl);
    }

    document.title = normalized === 'en' ? 'TanBoard' : 'السبورة | TanBoard';
    var copyright = document.getElementById('canvas-copyright');
    if (copyright) {
      copyright.textContent = normalized === 'en' ? 'TanBoard' : 'السبورة';
    }

    if (normalized === 'en') {
      try {
        var walker = document.createTreeWalker(document.body || document.documentElement, NodeFilter.SHOW_TEXT);
        var node;
        while ((node = walker.nextNode())) {
          var trimmed = (node.nodeValue || '').trim();
          if (trimmed && Object.prototype.hasOwnProperty.call(UI_TRANSLATIONS_EN, trimmed)) {
            node.nodeValue = node.nodeValue.replace(trimmed, UI_TRANSLATIONS_EN[trimmed]);
          }
        }
      } catch (_) {}
    }
    ensureOfflineChip();
  }

  function applyTheme(theme) {
    var mode = String(theme || 'DARK').toUpperCase();
    state.theme = mode;
    document.documentElement.setAttribute('data-tanboard-theme', mode.toLowerCase());
    if (document.body) {
      document.body.classList.toggle('tanboard-theme-amoled', mode === 'AMOLED');
      document.body.classList.toggle('tanboard-theme-light', mode === 'LIGHT');
      document.body.classList.toggle('tanboard-theme-dark', mode === 'DARK');
    }
  }

  function applyFontScale(scale) {
    var numeric = Number(scale);
    if (!Number.isFinite(numeric) || numeric < 0.75 || numeric > 1.8) numeric = 1.0;
    state.fontScale = numeric;
    document.documentElement.style.setProperty('--tanboard-font-scale', String(numeric));
  }

  function applyOnlineState(online) {
    state.online = Boolean(online);
    document.documentElement.classList.toggle('tanboard-offline', !state.online);
    ensureOfflineChip();
  }

  function ensureOfflineChip() {
    if (!document.body) return;
    var chip = document.getElementById('tanboard-offline-chip');
    if (!chip) {
      chip = document.createElement('div');
      chip.id = 'tanboard-offline-chip';
      document.body.appendChild(chip);
    }
    chip.textContent = state.lang === 'en'
      ? 'Offline mode — local changes are saved on device'
      : 'وضع عدم الاتصال — يتم حفظ التغييرات محلياً على الجهاز';
  }

  function applySessionConfig(cfg) {
    if (!cfg || typeof cfg !== 'object') return;
    if (cfg.language) applyDirectionAndLocale(cfg.language);
    if (cfg.theme) applyTheme(cfg.theme);
    if (cfg.fontScale != null) applyFontScale(cfg.fontScale);
    if (typeof cfg.online === 'boolean') applyOnlineState(cfg.online);
    if (cfg.boardId != null) state.boardId = String(cfg.boardId);
    if (cfg.role) state.role = String(cfg.role);
    if (typeof cfg.readOnly === 'boolean') {
      state.readOnly = cfg.readOnly;
      document.documentElement.classList.toggle('tanboard-read-only', state.readOnly);
    }
  }

  function captureBoardSnapshot() {
    try {
      var data = null;
      if (window.stateManager && typeof window.stateManager.serialize === 'function') {
        data = window.stateManager.serialize();
      } else if (window.stateManager && typeof window.stateManager.exportState === 'function') {
        data = window.stateManager.exportState();
      } else if (window.pages && Array.isArray(window.pages)) {
        data = {
          pages: window.pages.map(function (p) {
            return {
              id: p && p.id,
              background: p && p.background,
              layout: p && p.layout,
              shapes: (p && Array.isArray(p.shapes)) ? p.shapes : [],
              strokes: (p && Array.isArray(p.strokes)) ? p.strokes : []
            };
          }),
          currentPageIndex: Number(window.currentPageIndex || 0)
        };
      }
      if (data === null) {
        var lsKeys = ['tanboard_pages', 'sapah_board_pages', 'boardState'];
        for (var i = 0; i < lsKeys.length; i++) {
          var raw = localStorage.getItem(lsKeys[i]);
          if (raw) {
            data = { storageKey: lsKeys[i], raw: raw };
            break;
          }
        }
      }
      return data;
    } catch (_) {
      return null;
    }
  }

  function restoreBoardSnapshot(snapshotJson) {
    var parsed = typeof snapshotJson === 'string' ? safeJsonParse(snapshotJson, null) : snapshotJson;
    if (!parsed) return false;
    try {
      if (window.stateManager && typeof window.stateManager.deserialize === 'function') {
        window.stateManager.deserialize(parsed);
        state.dirty = false;
        return true;
      }
      if (parsed.storageKey && typeof parsed.raw === 'string') {
        localStorage.setItem(parsed.storageKey, parsed.raw);
      }
      state.dirty = false;
      document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', { detail: parsed }));
      return true;
    } catch (_) {
      return false;
    }
  }

  function resolvePendingSave(requestId, ok, errorMessage) {
    var entry = pendingSaves[requestId];
    if (!entry) return;
    delete pendingSaves[requestId];
    if (entry.timer) clearTimeout(entry.timer);
    state.saving = Object.keys(pendingSaves).length > 0;
    var matchesActiveBoard = !entry.boardId || entry.boardId === state.boardId;
    if (ok) {
      if (matchesActiveBoard) {
        state.dirty = false;
        state.lastSaveError = '';
      }
      entry.resolve({ ok: true, requestId: requestId, boardId: entry.boardId });
    } else {
      if (matchesActiveBoard) {
        state.dirty = true;
        state.lastSaveError = errorMessage || 'SAVE_FAILED';
      }
      entry.resolve({ ok: false, requestId: requestId, boardId: entry.boardId, error: errorMessage || 'SAVE_FAILED' });
    }
    document.dispatchEvent(new CustomEvent('tanboard:save-ack', {
      detail: { requestId: requestId, boardId: entry.boardId, ok: Boolean(ok), error: ok ? '' : (errorMessage || 'SAVE_FAILED') }
    }));
  }

  function saveBoardWithAck(explicitSnapshot, explicitRequestId) {
    var host = getHost();
    var reqId = explicitRequestId || ('save-' + Date.now() + '-' + (++saveSeq));
    if (!host) {
      return Promise.resolve({ ok: false, requestId: reqId, error: 'NO_HOST' });
    }
    var payload = explicitSnapshot !== undefined ? explicitSnapshot : captureBoardSnapshot();
    if (payload === null) {
      if (typeof host.reportSaveSkipped === 'function') {
        try { host.reportSaveSkipped(reqId, 'EMPTY_SNAPSHOT'); } catch (_) {}
      }
      return Promise.resolve({ ok: false, requestId: reqId, error: 'EMPTY_SNAPSHOT' });
    }

    var json = '';
    try {
      json = typeof payload === 'string' ? payload : JSON.stringify(payload);
    } catch (_) {
      return Promise.resolve({ ok: false, requestId: reqId, error: 'SERIALIZE_FAILED' });
    }

    var bytes = utf8ByteLength(json);
    if (bytes > MAX_SNAPSHOT_BYTES) {
      state.lastSaveError = 'PAYLOAD_TOO_LARGE';
      if (typeof host.reportSaveSkipped === 'function') {
        try { host.reportSaveSkipped(reqId, 'PAYLOAD_TOO_LARGE'); } catch (_) {}
      }
      document.dispatchEvent(new CustomEvent('tanboard:save-ack', {
        detail: { requestId: reqId, ok: false, error: 'PAYLOAD_TOO_LARGE', byteLength: bytes, maxBytes: MAX_SNAPSHOT_BYTES }
      }));
      return Promise.resolve({ ok: false, requestId: reqId, error: 'PAYLOAD_TOO_LARGE', byteLength: bytes });
    }

    if (pendingSaves[reqId] && pendingSaves[reqId].promise) {
      return pendingSaves[reqId].promise;
    }

    state.saving = true;
    var targetBoardId = state.boardId;
    var savePromise = new Promise(function (resolve) {
      var timer = setTimeout(function () {
        resolvePendingSave(reqId, false, 'SAVE_TIMEOUT');
      }, SAVE_TIMEOUT_MS);
      pendingSaves[reqId] = { resolve: resolve, timer: timer, promise: null, boardId: targetBoardId };

      try {
        if (typeof host.saveBoardStateAsync === 'function') {
          var accepted = host.saveBoardStateAsync(reqId, targetBoardId, json);
          if (!accepted) {
            resolvePendingSave(reqId, false, 'REJECTED_BY_HOST');
          }
        } else if (typeof host.saveBoardState === 'function') {
          var ok = Boolean(host.saveBoardState(targetBoardId, json));
          resolvePendingSave(reqId, ok, ok ? '' : 'SYNC_SAVE_FAILED');
        } else {
          resolvePendingSave(reqId, false, 'NO_SAVE_BRIDGE');
        }
      } catch (e) {
        resolvePendingSave(reqId, false, e && e.message ? e.message : 'BRIDGE_EXCEPTION');
      }
    });
    if (pendingSaves[reqId]) {
      pendingSaves[reqId].promise = savePromise;
    }
    return savePromise;
  }

  window.TanBoardBridge = {
    MAX_SNAPSHOT_BYTES: MAX_SNAPSHOT_BYTES,
    OFFICIAL_SHARE_HOST: OFFICIAL_SHARE_HOST,
    getState: function () { return Object.assign({}, state); },
    applyConfig: applySessionConfig,
    isOnline: function () {
      var host = getHost();
      if (host && typeof host.isOnline === 'function') {
        try { return Boolean(host.isOnline()); } catch (_) {}
      }
      return navigator.onLine !== false;
    },
    getSessionSummary: function () {
      var host = getHost();
      if (host && typeof host.getSessionContext === 'function') {
        try { return safeJsonParse(host.getSessionContext(), null); } catch (_) {}
      }
      return null;
    },
    saveBoard: function (explicitSnapshot, requestId) {
      return saveBoardWithAck(explicitSnapshot, requestId);
    },
    onSaveAck: function (requestId, ok, errorMessage) {
      resolvePendingSave(String(requestId || ''), Boolean(ok), errorMessage ? String(errorMessage) : '');
      return true;
    },
    loadBoard: function () {
      var host = getHost();
      if (!host || typeof host.loadBoardState !== 'function') return null;
      try {
        var raw = host.loadBoardState(state.boardId);
        if (!raw) return null;
        restoreBoardSnapshot(raw);
        return safeJsonParse(raw, null);
      } catch (_) {
        return null;
      }
    },
    openResourceSettings: function () {
      var host = getHost();
      if (host && typeof host.openResourceSettings === 'function') {
        return Boolean(host.openResourceSettings());
      }
      return false;
    },
    getInstalledPacks: function () {
      var host = getHost();
      if (host && typeof host.getInstalledPacks === 'function') {
        return safeJsonParse(host.getInstalledPacks(), []);
      }
      return [];
    },
    requestPackDownload: function (packId) {
      var host = getHost();
      if (host && typeof host.requestPackDownload === 'function') {
        return host.requestPackDownload(String(packId || 'core'));
      }
      return '';
    },
    requestShareBoard: function () {
      var host = getHost();
      if (host && typeof host.requestShareBoard === 'function') {
        return Boolean(host.requestShareBoard(state.boardId));
      }
      return false;
    },
    notifyShareRoomCreated: function (roomCode, shareUrl) {
      var cleanUrl = String(shareUrl || '');
      var cleanCode = String(roomCode || '').trim().toUpperCase() || extractRoomCode(cleanUrl);
      if (!cleanCode) return false;
      var canonicalUrl = cleanUrl || ('https://' + OFFICIAL_SHARE_HOST + '/share.html?room=' + encodeURIComponent(cleanCode));
      var host = getHost();
      if (host && typeof host.onShareRoomCreated === 'function') {
        try {
          return Boolean(host.onShareRoomCreated(cleanCode, canonicalUrl));
        } catch (_) {
          return false;
        }
      }
      document.dispatchEvent(new CustomEvent('tanboard:share-room-created', {
        detail: { roomCode: cleanCode, shareUrl: canonicalUrl }
      }));
      return false;
    },
    startOfficialShare: function () {
      try {
        if (typeof window.TanBoardOfficialCreateRoom === 'function') {
          return Boolean(window.TanBoardOfficialCreateRoom());
        }
        var btn = document.getElementById('btn-collab-toggle');
        if (btn && typeof btn.click === 'function') {
          window.__tanboardOfficialShareBypass = true;
          try {
            btn.click();
          } finally {
            window.__tanboardOfficialShareBypass = false;
          }
          return true;
        }
      } catch (_) {
        window.__tanboardOfficialShareBypass = false;
      }
      return false;
    },
    notifyDirty: function () {
      state.dirty = true;
    },
    captureSnapshot: captureBoardSnapshot,
    restoreSnapshot: restoreBoardSnapshot
  };

  // Native host -> WebView event hooks
  window.addEventListener('online', function () { applyOnlineState(true); });
  window.addEventListener('offline', function () { applyOnlineState(false); });
  document.addEventListener('tanboard:apply-config', function (e) { applySessionConfig(e.detail); });
  document.addEventListener('tanboard:network-state', function (e) {
    applyOnlineState(e.detail && typeof e.detail.online === 'boolean' ? e.detail.online : navigator.onLine);
  });
  document.addEventListener('tanboard:load-board', function (e) {
    if (e.detail && e.detail.boardId != null) state.boardId = String(e.detail.boardId);
    if (e.detail && e.detail.snapshotJson) restoreBoardSnapshot(e.detail.snapshotJson);
  });
  document.addEventListener('tanboard:request-save', function (e) {
    var reqId = e.detail && e.detail.requestId ? String(e.detail.requestId) : undefined;
    window.TanBoardBridge.saveBoard(undefined, reqId);
  });

  function bootstrapFromHost() {
    var host = getHost();
    if (host && typeof host.getSessionContext === 'function') {
      var ctx = safeJsonParse(host.getSessionContext(), null);
      if (ctx) applySessionConfig(ctx);
    } else {
      applyOnlineState(navigator.onLine !== false);
    }
    ensureOfflineChip();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', bootstrapFromHost, { once: true });
  } else {
    bootstrapFromHost();
  }
})();
