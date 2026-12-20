/* TanBoard <-> Tanweer Android Bridge Adapter
 * - Enforces no AI/Gemini/Pixabay/legacy-cloud calls
 * - Syncs language (ar/en), UI direction (without flipping canvas coordinates), theme, font scale
 * - Connects board state save/restore and collaborative sharing strictly through window.TanBoardHost
 *   (no session tokens or API secrets are ever exposed to JavaScript).
 */
(function () {
  'use strict';

  var BLOCKED_HOSTS = [
    'generativelanguage.googleapis.com',
    'pixabay.com',
    'morningboard-api.magd.workers.dev',
    'spahboard-meeting.ninjascribe.workers.dev'
  ];

  // Defense-in-depth: block removed AI/Pixabay/legacy endpoints if anything ever references them.
  var nativeFetch = typeof window.fetch === 'function' ? window.fetch.bind(window) : null;
  if (nativeFetch) {
    window.fetch = function tanBoardSafeFetch(input, init) {
      try {
        var rawUrl = typeof input === 'string' ? input : (input && input.url ? input.url : '');
        if (rawUrl) {
          var parsed = new URL(rawUrl, window.location.href);
          var host = parsed.hostname.toLowerCase();
          if (BLOCKED_HOSTS.indexOf(host) !== -1) {
            return Promise.reject(new Error('Endpoint disabled in TanBoard'));
          }
        }
      } catch (_) {}
      return nativeFetch(input, init);
    };
  }

  // Provide harmless stubs for removed AI/Pixabay modal triggers so no uncaught error can happen.
  window.openAiAssistantModal = function () { return false; };
  window.closeAiAssistantModal = function () { return false; };
  window.openPixabayBackgroundModal = function () { return false; };
  window.openPixabayFromCartoon = function () { return false; };
  window.searchPixabayImages = function () { return Promise.resolve([]); };
  window.changePixabayPage = function () { return false; };
  window.clearPixabayBackground = function () { return false; };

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

  var state = {
    lang: 'ar',
    theme: 'DARK',
    fontScale: 1.0,
    boardId: '',
    role: 'STUDENT',
    readOnly: false,
    online: true,
    dirty: false
  };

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
    'صفحة': 'Page',
    'الصفحة': 'Page',
    'انضمام للسبورة': 'Join TanBoard',
    'السبورة — انضمام للدرس': 'TanBoard — Join Lesson'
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
      ? 'Offline mode — local changes are saved'
      : 'وضع عدم الاتصال — يتم حفظ التغييرات محلياً';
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
        return true;
      }
      if (parsed.storageKey && typeof parsed.raw === 'string') {
        localStorage.setItem(parsed.storageKey, parsed.raw);
      }
      document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', { detail: parsed }));
      return true;
    } catch (_) {
      return false;
    }
  }

  window.TanBoardBridge = {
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
    saveBoard: function (explicitSnapshot) {
      var host = getHost();
      if (!host || typeof host.saveBoardState !== 'function') return false;
      var payload = explicitSnapshot || captureBoardSnapshot();
      if (payload === null) return false;
      try {
        var json = typeof payload === 'string' ? payload : JSON.stringify(payload);
        var ok = host.saveBoardState(state.boardId, json);
        if (ok) state.dirty = false;
        return Boolean(ok);
      } catch (_) {
        return false;
      }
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
        return host.requestPackDownload(String(packId || 'tanboard-resources'));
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
    if (e.detail && e.detail.snapshotJson) restoreBoardSnapshot(e.detail.snapshotJson);
  });
  document.addEventListener('tanboard:request-save', function () {
    window.TanBoardBridge.saveBoard();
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
