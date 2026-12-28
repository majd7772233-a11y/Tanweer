/* TanBoard <-> Tanweer Android Bridge Adapter
 * - Keeps https://spahboard-meeting.ninjascribe.workers.dev as the official external sharing provider
 *   (path-scoped strictly to /share and /share.html), while blocking removed AI/Pixabay/legacy endpoints.
 * - Syncs language (ar/en) bidirectionally with Tanweer app settings (no standalone board language/heart buttons).
 * - Applies Tanweer's global font scale across all board UI components without distorting canvas geometry.
 * - Auto-dismisses the offline mode banner after 5 seconds.
 * - Shows clear in-place download placeholders for undownloaded sticker/encouragement/media resources.
 * - Uses ack-based board persistence backed by StateManager.saveProjectState() / loadProjectState().
 * - Suppresses legacy sunrise loader overlay so Tanweer's native Compose splash handles startup cleanly.
 */
(function () {
  'use strict';

  var OFFICIAL_SHARE_HOST = 'spahboard-meeting.ninjascribe.workers.dev';
  var MAX_SNAPSHOT_BYTES = 512 * 1024;
  var SAVE_TIMEOUT_MS = 10000;
  var OFFLINE_BANNER_DURATION_MS = 5000;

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
    saveBlocked: false,
    lastSaveError: ''
  };

  var pendingSaves = {};
  var saveSeq = 0;
  var offlineBannerTimer = null;
  var lastOnlineState = null;
  var isSyncingNativeLang = false;
  var originalTextNodes = typeof WeakMap === 'function' ? new WeakMap() : null;
  var pendingSnapshotToRestore = null;
  var restoreRetryTimer = null;
  var activeRestoreTimeoutIds = [];
  var activeLoadRequestId = '';
  var loadEpoch = 0;
  var activeLoadSession = null;
  var fontScaleObserver = null;
  var fontScaleDebounceTimer = null;
  var MAX_SAFE_INDEX = 2147483647;
  var MAX_SAFE_JSON_INTEGER = 9007199254740991;
  var BOARD_LOCAL_STORAGE_KEYS = ['tanboard_pages', 'sapah_board_pages', 'boardState'];
  var SNAPSHOT_ARRAY_KEYS = ['pages', 'objects', 'pdfSlides', 'strokes', 'shapes'];
  var SNAPSHOT_INT_KEYS = ['currentPageIndex', 'currentSlideIndex'];
  var SNAPSHOT_STRING_KEYS = ['storageKey', 'raw', 'title'];
  var SNAPSHOT_NULLABLE_KEYS = ['backgroundPdfData', 'todoList', 'honorBoard', 'encouragementGames'];
  var SNAPSHOT_STRUCTURAL_KEYS = ['pages', 'objects', 'pdfSlides', 'strokes', 'shapes'];
  var SNAPSHOT_ALLOWED_KEYS = [
    'pages', 'currentPageIndex',
    'objects', 'pdfSlides', 'currentSlideIndex',
    'storageKey', 'raw',
    'strokes', 'shapes',
    'version', 'viewport', 'background', 'backgroundPdfData',
    'todoList', 'honorBoard', 'encouragementGames',
    'title', 'updatedAt'
  ];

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
    'البث المباشر نشط': 'Live session active',
    'شاطر': 'Bravo',
    'ممتاز': 'Great',
    'إعجاب': 'Like',
    'لايك': 'Like',
    'قلوب': 'Hearts',
    'نجمة': 'Star',
    'بيضة': 'Egg',
    'صافرة': 'Whistle',
    'طوب': 'Brick',
    'طماطم': 'Tomato',
    'تحذير': 'Alert',
    'خطأ': 'Wrong',
    'كروت': 'Cards',
    'شرف': 'Honor',
    'فقاعات': 'Bubbles',
    'بالونات': 'Balloons',
    'طائرة': 'Plane',
    'تصفيق': 'Clap',
    'احتفال': 'Celebrate',
    'عصا المعلم': 'Pointer',
    'شاكوش': 'Gavel',
    'ختامة': 'Stamp',
    'الغرفة': '3D Room',
    'تشجيع': 'Praise',
    'تهيئة': 'Reset',
    'المظهر': 'Theme'
  };

  function ensureInjectedStyles() {
    var styleId = 'tanboard-coord-guard';
    var styleEl = document.getElementById(styleId);
    if (!styleEl) {
      styleEl = document.createElement('style');
      styleEl.id = styleId;
      styleEl.textContent =
        'canvas, #canvas-container, .canvas-wrapper, .drawing-layer { direction: ltr !important; } ' +
        ':root { --tanboard-font-scale: 1; } ' +
        '#whiteboard-loader-overlay { display: none !important; opacity: 0 !important; pointer-events: none !important; } ' +
        '#btn-lang-toggle, #btn-heart-about, .item-toggle-lang, .item-about-me { display: none !important; } ' +
        'body.tanboard-theme-light { filter: none; } ' +
        'body.tanboard-theme-amoled { background: #000000 !important; } ' +
        '.tanboard-read-only #canvas-container, .tanboard-read-only .floating-toolbar { pointer-events: none; opacity: 0.92; } ' +
        '.tanboard-read-only #toolbar-show-btn { pointer-events: none; } ' +
        '#tanboard-offline-chip { position: fixed; top: 10px; left: 50%; transform: translate(-50%, -12px); z-index: 1000002; ' +
        '  padding: 6px 14px; border-radius: 999px; font-family: system-ui, sans-serif; ' +
        '  font-size: calc(12px * var(--tanboard-font-scale, 1)); font-weight: 700; color: #0b0f19; ' +
        '  background: #fbbf24; box-shadow: 0 6px 18px rgba(0,0,0,0.35); display: inline-flex; align-items: center; gap: 6px; ' +
        '  pointer-events: none; opacity: 0; visibility: hidden; transition: opacity 0.3s ease, transform 0.3s ease, visibility 0.3s ease; } ' +
        '#tanboard-offline-chip.tanboard-offline-banner-visible { opacity: 1; visibility: visible; transform: translate(-50%, 0); } ' +
        '.tb-missing-asset-placeholder { display: inline-flex; flex-direction: column; align-items: center; justify-content: center; ' +
        '  gap: 2px; min-width: 28px; min-height: 28px; padding: 3px 4px; border-radius: 6px; ' +
        '  border: 1px dashed rgba(251,191,36,0.55); background: rgba(251,191,36,0.12); color: #fde68a; ' +
        '  font-size: calc(9px * var(--tanboard-font-scale, 1)); font-weight: 700; line-height: 1.1; text-align: center; pointer-events: none; } ' +
        '.tb-missing-resource-banner { grid-column: 1 / -1; width: 100%; box-sizing: border-box; ' +
        '  display: flex; align-items: center; justify-content: space-between; gap: 8px; ' +
        '  padding: 8px 10px; margin-bottom: 6px; border-radius: 10px; ' +
        '  background: rgba(251,191,36,0.14); border: 1px solid rgba(251,191,36,0.4); color: #fef3c7; ' +
        '  font-size: calc(11px * var(--tanboard-font-scale, 1)); font-weight: 600; } ' +
        '.tb-missing-resource-banner button { flex-shrink: 0; border: none; border-radius: 8px; padding: 5px 10px; ' +
        '  background: #fbbf24; color: #0b0f19; font-weight: 800; font-size: calc(10.5px * var(--tanboard-font-scale, 1)); ' +
        '  cursor: pointer; min-height: 30px; }';
      (document.head || document.documentElement).appendChild(styleEl);
    }
  }

  function suppressLegacyLoader() {
    window.whiteboardLoadProgress = 100;
    var overlay = document.getElementById('whiteboard-loader-overlay');
    if (overlay) {
      overlay.style.display = 'none';
      overlay.style.opacity = '0';
      overlay.style.pointerEvents = 'none';
    }
  }

  function syncLegacyLanguageStorage(lang) {
    var normalized = String(lang || 'ar').toLowerCase() === 'en' ? 'en' : 'ar';
    var upper = normalized === 'en' ? 'EN' : 'AR';
    try {
      localStorage.setItem('sapah_lang', upper);
    } catch (_) {}
    return { normalized: normalized, upper: upper };
  }

  function applyDirectionAndLocale(lang) {
    var synced = syncLegacyLanguageStorage(lang);
    var normalized = synced.normalized;
    var upper = synced.upper;
    var previousLang = state.lang;
    state.lang = normalized;

    document.documentElement.lang = normalized;
    document.documentElement.dir = normalized === 'en' ? 'ltr' : 'rtl';
    document.documentElement.setAttribute('data-tanboard-lang', normalized);

    ensureInjectedStyles();
    suppressLegacyLoader();

    document.title = normalized === 'en' ? 'TanBoard' : 'السبورة | TanBoard';
    var copyright = document.getElementById('canvas-copyright');
    if (copyright) {
      copyright.textContent = normalized === 'en' ? 'TanBoard' : 'السبورة';
    }

    // Trigger board's internal language switcher if loaded and mismatched with app language.
    if (!isSyncingNativeLang && typeof window.toggleLanguage === 'function') {
      var nativeMarker = document.documentElement.getAttribute('data-tb-native-lang') || '';
      if (nativeMarker && nativeMarker !== upper) {
        isSyncingNativeLang = true;
        try {
          window.toggleLanguage();
          document.documentElement.setAttribute('data-tb-native-lang', upper);
        } catch (_) {} finally {
          isSyncingNativeLang = false;
        }
      } else if (!nativeMarker) {
        document.documentElement.setAttribute('data-tb-native-lang', upper);
      }
    }

    if (document.body && (normalized === 'en' || previousLang === 'en')) {
      try {
        var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
        var node;
        while ((node = walker.nextNode())) {
          var parent = node.parentElement;
          if (!parent) continue;
          var tag = parent.tagName;
          if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'TEXTAREA') continue;

          if (normalized === 'en') {
            var trimmed = (node.nodeValue || '').trim();
            if (trimmed && Object.prototype.hasOwnProperty.call(UI_TRANSLATIONS_EN, trimmed)) {
              if (originalTextNodes && !originalTextNodes.has(node)) {
                originalTextNodes.set(node, node.nodeValue);
              }
              node.nodeValue = node.nodeValue.replace(trimmed, UI_TRANSLATIONS_EN[trimmed]);
            }
          } else if (originalTextNodes && originalTextNodes.has(node)) {
            node.nodeValue = originalTextNodes.get(node);
          }
        }
      } catch (_) {}
    }

    ensureOfflineChip();
    refreshMissingResourceLabels();
    scheduleFontScaleApply();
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

  var FONT_SCALE_SELECTOR = [
    '.floating-toolbar button',
    '.floating-toolbar span',
    '.dropdown-menu',
    '.dropdown-menu button',
    '.dropdown-menu span',
    '.dropdown-menu div',
    '.dropdown-item',
    '.stamp-dropdown-item',
    '.enc-btn-label',
    '.modal-overlay h1',
    '.modal-overlay h2',
    '.modal-overlay h3',
    '.modal-overlay h4',
    '.modal-overlay p',
    '.modal-overlay label',
    '.modal-overlay button',
    '.modal-overlay span',
    '.modal-overlay input',
    '.modal-overlay select',
    '.modal-overlay textarea',
    '.glass-panel button',
    '.glass-panel label',
    '.glass-panel p',
    '.glass-panel span',
    '.glass-panel h3',
    '.glass-panel h4',
    '.neumorphic-tooltip',
    '.top-info-bar span',
    '.top-info-bar button',
    '#page-counter',
    '.page-counter',
    '#toast-container',
    '#toast-container div'
  ].join(',');

  function isExcludedFromFontScaling(el) {
    if (!el || el.nodeType !== 1) return true;
    var tag = el.tagName;
    if (tag === 'CANVAS' || tag === 'SVG' || tag === 'PATH' || tag === 'SCRIPT' || tag === 'STYLE') return true;
    if (el.id === 'canvas-container' || el.id === 'whiteboard-canvas' || el.id === 'whiteboard-overlay') return true;
    if (el.id === 'tanboard-offline-chip' || el.closest('#tanboard-offline-chip')) return true;
    if (el.classList.contains('tb-missing-asset-placeholder') || el.closest('.tb-missing-resource-banner')) return true;
    return false;
  }

  function applyBoardFontScaleToDom(scale) {
    if (!document.body) return;
    var nodes;
    try {
      nodes = document.body.querySelectorAll(FONT_SCALE_SELECTOR);
    } catch (_) {
      return;
    }

    var toUpdate = [];
    // Pass 1: capture baseline font sizes BEFORE mutating any element (prevents compounding).
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (isExcludedFromFontScaling(el)) continue;
      var baseFs = el.getAttribute('data-tb-base-fs');
      if (!baseFs) {
        var prevInline = el.style.getPropertyValue('font-size');
        var prevPriority = el.style.getPropertyPriority('font-size');
        if (el.getAttribute('data-tb-scaled') === '1') {
          el.style.removeProperty('font-size');
        }
        var computed = parseFloat(window.getComputedStyle(el).fontSize);
        if (prevInline && el.getAttribute('data-tb-scaled') === '1') {
          el.style.setProperty('font-size', prevInline, prevPriority);
        }
        if (Number.isFinite(computed) && computed > 0) {
          baseFs = String(computed);
          el.setAttribute('data-tb-base-fs', baseFs);
        } else {
          continue;
        }
      }
      toUpdate.push({ el: el, base: parseFloat(baseFs) });
    }

    // Pass 2: apply scaled font-size (or restore original when scale ~ 1.0).
    var isDefault = Math.abs(scale - 1.0) <= 0.01;
    for (var j = 0; j < toUpdate.length; j++) {
      var item = toUpdate[j];
      if (!Number.isFinite(item.base) || item.base <= 0) continue;
      if (isDefault) {
        if (item.el.getAttribute('data-tb-scaled') === '1') {
          item.el.style.removeProperty('font-size');
          item.el.removeAttribute('data-tb-scaled');
          var orig = item.el.getAttribute('data-tb-orig-fs');
          if (orig !== null) {
            if (orig) item.el.style.setProperty('font-size', orig, item.el.getAttribute('data-tb-orig-fs-prio') || '');
            item.el.removeAttribute('data-tb-orig-fs');
            item.el.removeAttribute('data-tb-orig-fs-prio');
          }
        }
      } else {
        if (item.el.getAttribute('data-tb-scaled') !== '1') {
          item.el.setAttribute('data-tb-orig-fs', item.el.style.getPropertyValue('font-size') || '');
          item.el.setAttribute('data-tb-orig-fs-prio', item.el.style.getPropertyPriority('font-size') || '');
          item.el.setAttribute('data-tb-scaled', '1');
        }
        var scaledPx = Math.max(7, Math.min(48, item.base * scale));
        item.el.style.setProperty('font-size', scaledPx.toFixed(2) + 'px', 'important');
      }
    }
  }

  function scheduleFontScaleApply() {
    if (fontScaleDebounceTimer) clearTimeout(fontScaleDebounceTimer);
    fontScaleDebounceTimer = setTimeout(function () {
      applyBoardFontScaleToDom(state.fontScale);
    }, 60);
  }

  function applyFontScale(scale) {
    var numeric = Number(scale);
    if (!Number.isFinite(numeric) || numeric < 0.75 || numeric > 1.8) numeric = 1.0;
    state.fontScale = numeric;
    document.documentElement.style.setProperty('--tanboard-font-scale', String(numeric));
    scheduleFontScaleApply();
  }

  function hideOfflineBanner() {
    if (offlineBannerTimer) {
      clearTimeout(offlineBannerTimer);
      offlineBannerTimer = null;
    }
    var chip = document.getElementById('tanboard-offline-chip');
    if (chip) {
      chip.classList.remove('tanboard-offline-banner-visible');
    }
  }

  function showOfflineBannerTemporarily() {
    ensureOfflineChip();
    var chip = document.getElementById('tanboard-offline-chip');
    if (!chip) return;
    if (offlineBannerTimer) clearTimeout(offlineBannerTimer);
    chip.classList.add('tanboard-offline-banner-visible');
    offlineBannerTimer = setTimeout(hideOfflineBanner, OFFLINE_BANNER_DURATION_MS);
  }

  function applyOnlineState(online) {
    var isNowOnline = Boolean(online);
    var shouldAnnounceOffline = !isNowOnline && (lastOnlineState === null || lastOnlineState === true);
    state.online = isNowOnline;
    lastOnlineState = isNowOnline;
    document.documentElement.classList.toggle('tanboard-offline', !isNowOnline);
    ensureOfflineChip();
    if (isNowOnline) {
      hideOfflineBanner();
    } else if (shouldAnnounceOffline) {
      showOfflineBannerTemporarily();
    }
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

  // ---- Undownloaded resource placeholders (in original panels/dropdowns) ----

  function getMissingResourceCopy() {
    if (state.lang === 'en') {
      return {
        badge: 'Download',
        banner: 'Some resources are not downloaded yet',
        button: 'Download now'
      };
    }
    return {
      badge: 'يتطلب تحميل',
      banner: 'بعض الموارد غير محمّلة بعد على جهازك',
      button: 'تحميل الموارد'
    };
  }

  function ensureMissingBannerForContainer(container) {
    if (!container) return;
    var copy = getMissingResourceCopy();
    var banner = container.querySelector(':scope > .tb-missing-resource-banner');
    if (!banner) {
      banner = document.createElement('div');
      banner.className = 'tb-missing-resource-banner';
      var label = document.createElement('span');
      label.className = 'tb-missing-resource-label';
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'tb-missing-resource-btn';
      btn.addEventListener('click', function (ev) {
        ev.preventDefault();
        ev.stopPropagation();
        if (window.TanBoardBridge && typeof window.TanBoardBridge.openResourceSettings === 'function') {
          window.TanBoardBridge.openResourceSettings();
        }
      });
      banner.appendChild(label);
      banner.appendChild(btn);
      container.insertBefore(banner, container.firstChild);
    }
    var lbl = banner.querySelector('.tb-missing-resource-label');
    if (lbl) lbl.textContent = '⬇️ ' + copy.banner;
    var actionBtn = banner.querySelector('.tb-missing-resource-btn');
    if (actionBtn) actionBtn.textContent = copy.button;
  }

  function classifyMissingAsset(src) {
    var host = getHost();
    if (host && typeof host.classifyResourceStatus === 'function') {
      try {
        var parsed = safeJsonParse(host.classifyResourceStatus(src), null);
        if (parsed && parsed.status) return parsed;
      } catch (_) {}
    }
    return { status: 'UNKNOWN', packId: '', isInstalled: false, reason: 'bridge_unavailable' };
  }

  function getStatusSpecificCopy(status) {
    var isEn = String(state.language || 'ar').toLowerCase().indexOf('en') === 0;
    switch (status) {
      case 'UNINSTALLED_PACK':
        return getMissingResourceCopy();
      case 'CORRUPT_FILE':
        return {
          icon: '⚠️',
          badge: isEn ? 'Corrupt file' : 'ملف تالف',
          banner: isEn ? 'A resource file appears corrupted and needs repair.' : 'يبدو أن ملف مورد تالف ويحتاج إعادة تثبيت.',
          showBanner: true
        };
      case 'MISSING_FILE':
        return {
          icon: '📄',
          badge: isEn ? 'Missing file' : 'ملف مفقود',
          banner: isEn ? 'A resource file is missing from storage.' : 'ملف مورد مفقود من التخزين المحلي.',
          showBanner: true
        };
      case 'INVALID_URL':
        return {
          icon: '🚫',
          badge: isEn ? 'Blocked URL' : 'رابط غير صالح',
          banner: isEn ? 'Resource URL was blocked for safety.' : 'تم حجب رابط مورد غير صالح.',
          showBanner: false
        };
      default:
        return {
          icon: '❓',
          badge: isEn ? 'Unavailable' : 'غير متوفر',
          banner: isEn ? 'This item is currently unavailable.' : 'هذا العنصر غير متوفر حالياً.',
          showBanner: false
        };
    }
  }

  function markImageAsMissing(img) {
    if (!img || img.tagName !== 'IMG') return;
    var src = img.getAttribute('src') || '';
    if (!src || src.indexOf('data:') === 0 || src.indexOf('blob:') === 0) return;
    if (img.dataset.tbMissingMarked === '1') return;
    img.dataset.tbMissingMarked = '1';
    img.style.display = 'none';

    var parent = img.parentElement;
    if (!parent) return;

    var info = classifyMissingAsset(src);
    var copy = getStatusSpecificCopy(info.status);
    var placeholder = document.createElement('span');
    placeholder.className = 'tb-missing-asset-placeholder';
    placeholder.setAttribute('data-tb-missing-src', src);
    placeholder.setAttribute('data-tb-missing-status', info.status);
    placeholder.title = copy.banner;
    placeholder.innerHTML = '<span>' + (copy.icon || '⬇️') + '</span><span class="tb-missing-asset-text">' + copy.badge + '</span>';
    parent.insertBefore(placeholder, img);

    if (info.status === 'UNINSTALLED_PACK' || copy.showBanner) {
      var menu = parent.closest('#stamp-dropdown-menu, #encouragement-dropdown-menu, #room-dropdown-menu, #games-dropdown-menu, .dropdown-menu');
      if (menu) {
        ensureMissingBannerForContainer(menu);
      }
    }
  }

  function scanBrokenImages() {
    if (!document.body) return;
    var imgs = document.body.querySelectorAll('img');
    for (var i = 0; i < imgs.length; i++) {
      var img = imgs[i];
      var src = img.getAttribute('src') || '';
      if (!src || src.indexOf('data:') === 0 || src.indexOf('blob:') === 0) continue;
      if (img.complete && img.naturalWidth === 0) {
        markImageAsMissing(img);
      }
    }
  }

  function refreshMissingResourceLabels() {
    var copy = getMissingResourceCopy();
    var texts = document.querySelectorAll('.tb-missing-asset-text');
    for (var i = 0; i < texts.length; i++) {
      texts[i].textContent = copy.badge;
    }
    var banners = document.querySelectorAll('.tb-missing-resource-banner');
    for (var j = 0; j < banners.length; j++) {
      var lbl = banners[j].querySelector('.tb-missing-resource-label');
      if (lbl) lbl.textContent = '⬇️ ' + copy.banner;
      var btn = banners[j].querySelector('.tb-missing-resource-btn');
      if (btn) btn.textContent = copy.button;
    }
  }

  function retryMissingImages() {
    var marked = document.querySelectorAll('img[data-tb-missing-marked="1"]');
    for (var i = 0; i < marked.length; i++) {
      var img = marked[i];
      var origSrc = img.getAttribute('src');
      if (!origSrc) continue;
      delete img.dataset.tbMissingMarked;
      img.style.display = '';
      var placeholder = img.parentElement ? img.parentElement.querySelector('.tb-missing-asset-placeholder') : null;
      if (placeholder) placeholder.remove();
      img.setAttribute('src', origSrc);
    }
    setTimeout(function () {
      scanBrokenImages();
      // Remove banners whose menus have no remaining missing placeholders.
      var banners = document.querySelectorAll('.tb-missing-resource-banner');
      for (var k = 0; k < banners.length; k++) {
        var menu = banners[k].parentElement;
        if (menu && !menu.querySelector('.tb-missing-asset-placeholder')) {
          banners[k].remove();
        }
      }
    }, 600);
  }

  function installImageErrorListener() {
    document.addEventListener('error', function (ev) {
      var target = ev.target;
      if (target && target.tagName === 'IMG') {
        markImageAsMissing(target);
      }
    }, true);
  }

  function installFontScaleObserver() {
    if (fontScaleObserver || typeof MutationObserver !== 'function' || !document.body) return;
    fontScaleObserver = new MutationObserver(function () {
      if (Math.abs(state.fontScale - 1.0) > 0.01) {
        scheduleFontScaleApply();
      }
    });
    fontScaleObserver.observe(document.body, { childList: true, subtree: true });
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

  // ---- Snapshot Capture & Restore (StateManager.saveProjectState / loadProjectState) ----

  function captureBoardSnapshot() {
    try {
      var data = null;
      if (window.stateManager && typeof window.stateManager.saveProjectState === 'function') {
        data = window.stateManager.saveProjectState();
      } else if (window.stateManager && typeof window.stateManager.serialize === 'function') {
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
      if (data === null || data === undefined) {
        for (var i = 0; i < BOARD_LOCAL_STORAGE_KEYS.length; i++) {
          var lsKey = BOARD_LOCAL_STORAGE_KEYS[i];
          var raw = localStorage.getItem(lsKey);
          if (raw && validateStorageWrapperRaw(raw).ok) {
            data = { storageKey: lsKey, raw: raw };
            break;
          }
        }
      }
      return data === undefined ? null : data;
    } catch (e) {
      if (typeof console !== 'undefined' && console.warn) {
        console.warn('TanBoard captureBoardSnapshot failed:', e);
      }
      return null;
    }
  }

  function clearRestoreTimers() {
    if (restoreRetryTimer !== null && restoreRetryTimer !== undefined) {
      clearInterval(restoreRetryTimer);
      restoreRetryTimer = null;
    }
    for (var ti = 0; ti < activeRestoreTimeoutIds.length; ti++) {
      clearTimeout(activeRestoreTimeoutIds[ti]);
    }
    activeRestoreTimeoutIds = [];
    pendingSnapshotToRestore = null;
  }

  function getPendingTimerCount() {
    return activeRestoreTimeoutIds.length +
      (restoreRetryTimer !== null && restoreRetryTimer !== undefined ? 1 : 0);
  }

  function removeTrackedTimeout(timerId) {
    var idx = activeRestoreTimeoutIds.indexOf(timerId);
    if (idx !== -1) {
      activeRestoreTimeoutIds.splice(idx, 1);
    }
  }

  function isPlainObject(val) {
    return val !== null && typeof val === 'object' && !Array.isArray(val);
  }

  function isNonNegativeInteger(val, maxInclusive) {
    if (typeof val !== 'number' || !Number.isFinite(val)) return false;
    if (val < 0 || val > maxInclusive) return false;
    return Math.floor(val) === val;
  }

  function isFiniteSafeNumber(val) {
    return typeof val === 'number' && Number.isFinite(val) && Math.abs(val) <= MAX_SAFE_JSON_INTEGER;
  }

  function validateStorageWrapperRaw(raw) {
    if (typeof raw !== 'string') {
      return { ok: false, error: 'INVALID_STORAGE_WRAPPER', inner: null };
    }
    var trimmed = raw.trim();
    if (!trimmed || trimmed === 'null') {
      return { ok: false, error: 'INVALID_STORAGE_WRAPPER', inner: null };
    }
    var inner = null;
    try {
      inner = JSON.parse(trimmed);
    } catch (_) {
      return { ok: false, error: 'INVALID_STORAGE_WRAPPER', inner: null };
    }
    if (isPlainObject(inner)) {
      var innerCheck = validateSnapshotObject(inner, { allowStorageWrapper: false });
      if (!innerCheck.ok) {
        return { ok: false, error: 'INVALID_STORAGE_WRAPPER', inner: null };
      }
      return { ok: true, error: '', inner: inner };
    }
    if (Array.isArray(inner)) {
      for (var i = 0; i < inner.length; i++) {
        if (!isPlainObject(inner[i])) {
          return { ok: false, error: 'INVALID_STORAGE_WRAPPER', inner: null };
        }
      }
      return { ok: true, error: '', inner: inner };
    }
    return { ok: false, error: 'INVALID_STORAGE_WRAPPER', inner: null };
  }

  function validateSnapshotObject(parsed, options) {
    if (!isPlainObject(parsed)) {
      return { ok: false, error: 'INVALID_STRUCTURE' };
    }
    var allowStorageWrapper = !options || options.allowStorageWrapper !== false;
    var keys = Object.keys(parsed);
    if (keys.length === 0) {
      return { ok: true, error: '' };
    }

    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      if (SNAPSHOT_ALLOWED_KEYS.indexOf(k) === -1) {
        return { ok: false, error: 'UNKNOWN_FIELD' };
      }
      var v = parsed[k];
      if (v === null) {
        if (SNAPSHOT_NULLABLE_KEYS.indexOf(k) === -1) {
          return { ok: false, error: 'NULL_FIELD' };
        }
        continue;
      }
      if (SNAPSHOT_ARRAY_KEYS.indexOf(k) !== -1 && !Array.isArray(v)) {
        return { ok: false, error: 'INVALID_FIELD_TYPE' };
      }
      if (SNAPSHOT_STRING_KEYS.indexOf(k) !== -1 && typeof v !== 'string') {
        return { ok: false, error: 'INVALID_FIELD_TYPE' };
      }
      if (SNAPSHOT_INT_KEYS.indexOf(k) !== -1) {
        if (!isNonNegativeInteger(v, MAX_SAFE_INDEX)) {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      }
      if (k === 'version') {
        if (typeof v !== 'string' && !isFiniteSafeNumber(v)) {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      } else if (k === 'updatedAt') {
        if (!isNonNegativeInteger(v, MAX_SAFE_JSON_INTEGER)) {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      } else if (k === 'viewport') {
        if (!isPlainObject(v)) {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      } else if (k === 'background') {
        if (!isPlainObject(v) && typeof v !== 'string') {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      } else if (k === 'backgroundPdfData') {
        if (typeof v !== 'string') {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      } else if (k === 'todoList' || k === 'honorBoard' || k === 'encouragementGames') {
        if (!isPlainObject(v)) {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      }
    }

    var hasStorageKey = Object.prototype.hasOwnProperty.call(parsed, 'storageKey');
    var hasRaw = Object.prototype.hasOwnProperty.call(parsed, 'raw');
    if (hasStorageKey || hasRaw) {
      if (!allowStorageWrapper || !hasStorageKey || !hasRaw) {
        return { ok: false, error: 'INVALID_STORAGE_WRAPPER' };
      }
      if (typeof parsed.storageKey !== 'string' ||
          BOARD_LOCAL_STORAGE_KEYS.indexOf(parsed.storageKey) === -1) {
        return { ok: false, error: 'INVALID_STORAGE_WRAPPER' };
      }
      var rawValidation = validateStorageWrapperRaw(parsed.raw);
      if (!rawValidation.ok) {
        return { ok: false, error: 'INVALID_STORAGE_WRAPPER' };
      }
      return { ok: true, error: '' };
    }

    var hasStructuralKey = false;
    for (var s = 0; s < SNAPSHOT_STRUCTURAL_KEYS.length; s++) {
      if (Object.prototype.hasOwnProperty.call(parsed, SNAPSHOT_STRUCTURAL_KEYS[s])) {
        hasStructuralKey = true;
        break;
      }
    }
    if (!hasStructuralKey) {
      return { ok: false, error: 'MISSING_STRUCTURAL_KEY' };
    }
    return { ok: true, error: '' };
  }

  function notifyHostLoadAck(requestId, boardId, ok, errorCode) {
    var reqId = String(requestId || '');
    var targetBoardId = boardId != null ? String(boardId) : state.boardId;
    var err = ok ? '' : String(errorCode || 'LOAD_FAILED');
    if (reqId) {
      var host = getHost();
      if (host && typeof host.onBoardLoadAck === 'function') {
        try {
          host.onBoardLoadAck(reqId, targetBoardId, Boolean(ok), err);
        } catch (_) {}
      }
    }
    if (typeof document !== 'undefined' && typeof CustomEvent === 'function') {
      try {
        document.dispatchEvent(new CustomEvent('tanboard:load-ack', {
          detail: { requestId: reqId, boardId: targetBoardId, ok: Boolean(ok), error: err }
        }));
      } catch (_) {}
    }
  }

  function cancelStalePendingSaves(reason) {
    var keys = Object.keys(pendingSaves);
    for (var i = 0; i < keys.length; i++) {
      resolvePendingSave(keys[i], false, reason || 'BOARD_SWITCHED');
    }
  }

  function recordResetError(errors, code, err) {
    errors.push(code);
    if (typeof console !== 'undefined' && console.warn) {
      console.warn('TanBoard resetBoardState [' + code + ']:', err);
    }
  }

  function verifyEmptyArrayProp(obj, prop, notEmptyCode, invalidTypeCode, remaining) {
    if (typeof obj[prop] !== 'undefined') {
      if (!Array.isArray(obj[prop])) {
        remaining.push(invalidTypeCode);
      } else if (obj[prop].length > 0) {
        remaining.push(notEmptyCode);
      }
    }
  }

  function verifyBoardStateEmpty(errors) {
    var remaining = [];
    if (pendingSnapshotToRestore !== null || restoreRetryTimer !== null || activeRestoreTimeoutIds.length > 0) {
      remaining.push('PENDING_RESTORE_ACTIVE');
    }
    if (state.dirty !== false) {
      remaining.push('STATE_STILL_DIRTY');
    }
    if (state.saving !== false || Object.keys(pendingSaves).length > 0) {
      remaining.push('PENDING_SAVES_NOT_EMPTY');
    }
    try {
      var sm = window.stateManager;
      if (sm && typeof sm === 'object') {
        verifyEmptyArrayProp(sm, 'objects', 'STATE_MANAGER_OBJECTS_NOT_EMPTY', 'STATE_MANAGER_OBJECTS_INVALID_TYPE', remaining);
        verifyEmptyArrayProp(sm, 'pdfSlides', 'STATE_MANAGER_SLIDES_NOT_EMPTY', 'STATE_MANAGER_SLIDES_INVALID_TYPE', remaining);
        verifyEmptyArrayProp(sm, 'undoStack', 'STATE_MANAGER_UNDO_NOT_EMPTY', 'STATE_MANAGER_UNDO_INVALID_TYPE', remaining);
        verifyEmptyArrayProp(sm, 'redoStack', 'STATE_MANAGER_REDO_NOT_EMPTY', 'STATE_MANAGER_REDO_INVALID_TYPE', remaining);
        verifyEmptyArrayProp(sm, 'history', 'STATE_MANAGER_HISTORY_NOT_EMPTY', 'STATE_MANAGER_HISTORY_INVALID_TYPE', remaining);
        if (typeof sm.currentSlideIndex !== 'undefined' && sm.currentSlideIndex !== 0) {
          remaining.push('STATE_MANAGER_SLIDE_INDEX_NOT_ZERO');
        }
        if (typeof sm.selectedObject !== 'undefined' && sm.selectedObject !== null) {
          remaining.push('STATE_MANAGER_SELECTED_OBJECT_NOT_NULL');
        }
        if (typeof sm.backgroundPdfData !== 'undefined' && sm.backgroundPdfData !== null && sm.backgroundPdfData !== '') {
          remaining.push('STATE_MANAGER_BG_PDF_NOT_EMPTY');
        }
        if (typeof sm.sm !== 'undefined' && sm.sm !== null) {
          if (!isPlainObject(sm.sm)) {
            remaining.push('SHAPES_MANAGER_INVALID_TYPE');
          } else {
            verifyEmptyArrayProp(sm.sm, 'objects', 'SHAPES_MANAGER_OBJECTS_NOT_EMPTY', 'SHAPES_MANAGER_OBJECTS_INVALID_TYPE', remaining);
            if (typeof sm.sm.selectedObject !== 'undefined' && sm.sm.selectedObject !== null) {
              remaining.push('SHAPES_MANAGER_SELECTED_OBJECT_NOT_NULL');
            }
          }
        }
      }
    } catch (e) {
      recordResetError(errors, 'VERIFY_STATE_MANAGER_FAILED', e);
      remaining.push('VERIFY_STATE_MANAGER_FAILED');
    }
    try {
      verifyEmptyArrayProp(window, 'pages', 'WINDOW_PAGES_NOT_EMPTY', 'WINDOW_PAGES_INVALID_TYPE', remaining);
      if (typeof window.currentPageIndex !== 'undefined' && window.currentPageIndex !== 0) {
        remaining.push('WINDOW_PAGE_INDEX_NOT_ZERO');
      }
    } catch (e) {
      recordResetError(errors, 'VERIFY_PAGES_FAILED', e);
      remaining.push('VERIFY_PAGES_FAILED');
    }
    try {
      if (typeof localStorage !== 'undefined' && localStorage) {
        for (var li = 0; li < BOARD_LOCAL_STORAGE_KEYS.length; li++) {
          var key = BOARD_LOCAL_STORAGE_KEYS[li];
          var val = localStorage.getItem(key);
          if (val !== null && val !== undefined) {
            remaining.push('LOCAL_STORAGE_NOT_EMPTY:' + key);
          }
        }
      }
    } catch (e) {
      recordResetError(errors, 'VERIFY_LOCAL_STORAGE_FAILED', e);
      remaining.push('VERIFY_LOCAL_STORAGE_FAILED');
    }
    return remaining;
  }

  function resetBoardState(options) {
    var opts = options || {};
    var errors = [];
    if (!opts.preserveLoadEpoch) {
      loadEpoch++;
      activeLoadSession = null;
    }
    clearRestoreTimers();
    if (!opts.keepPendingSaves) {
      cancelStalePendingSaves('BOARD_SWITCHED');
    }
    state.dirty = false;
    state.saving = Object.keys(pendingSaves).length > 0;
    state.lastSaveError = '';

    // Clear stateManager stale drawing/slide data (never swallow clear/reset exceptions).
    try {
      var sm = window.stateManager;
      if (sm && typeof sm === 'object') {
        var clearFailed = false;
        if (typeof sm.clear === 'function') {
          try {
            sm.clear();
          } catch (clearErr) {
            clearFailed = true;
            recordResetError(errors, 'STATE_MANAGER_CLEAR_FAILED', clearErr);
          }
        }
        if ((typeof sm.clear !== 'function' || clearFailed) && typeof sm.reset === 'function') {
          try {
            sm.reset();
          } catch (resetErr) {
            recordResetError(errors, 'STATE_MANAGER_RESET_FAILED', resetErr);
          }
        }
        try {
          if (typeof sm.objects !== 'undefined') {
            if (Array.isArray(sm.objects)) sm.objects = [];
            else recordResetError(errors, 'STATE_MANAGER_OBJECTS_INVALID_TYPE');
          }
          if (typeof sm.pdfSlides !== 'undefined') {
            if (Array.isArray(sm.pdfSlides)) sm.pdfSlides = [];
            else recordResetError(errors, 'STATE_MANAGER_SLIDES_INVALID_TYPE');
          }
          if (typeof sm.currentSlideIndex !== 'undefined') {
            if (typeof sm.currentSlideIndex === 'number') sm.currentSlideIndex = 0;
            else recordResetError(errors, 'STATE_MANAGER_SLIDE_INDEX_INVALID_TYPE');
          }
          if (typeof sm.undoStack !== 'undefined') {
            if (Array.isArray(sm.undoStack)) sm.undoStack = [];
            else recordResetError(errors, 'STATE_MANAGER_UNDO_INVALID_TYPE');
          }
          if (typeof sm.redoStack !== 'undefined') {
            if (Array.isArray(sm.redoStack)) sm.redoStack = [];
            else recordResetError(errors, 'STATE_MANAGER_REDO_INVALID_TYPE');
          }
          if (typeof sm.history !== 'undefined') {
            if (Array.isArray(sm.history)) sm.history = [];
            else recordResetError(errors, 'STATE_MANAGER_HISTORY_INVALID_TYPE');
          }
          if (typeof sm.selectedObject !== 'undefined') sm.selectedObject = null;
          if (typeof sm.backgroundPdfData !== 'undefined') sm.backgroundPdfData = null;
          if (typeof sm.pdfDoc !== 'undefined') sm.pdfDoc = null;
          if (typeof sm.sm !== 'undefined' && sm.sm !== null) {
            if (!isPlainObject(sm.sm)) {
              recordResetError(errors, 'SHAPES_MANAGER_INVALID_TYPE');
            } else {
              if (typeof sm.sm.objects !== 'undefined') {
                if (Array.isArray(sm.sm.objects)) sm.sm.objects = [];
                else recordResetError(errors, 'SHAPES_MANAGER_OBJECTS_INVALID_TYPE');
              }
              if (typeof sm.sm.selectedObject !== 'undefined') {
                sm.sm.selectedObject = null;
              }
            }
          }
        } catch (propErr) {
          recordResetError(errors, 'STATE_MANAGER_PROPS_CLEAR_FAILED', propErr);
        }
        if (typeof sm.notify === 'function') {
          try {
            sm.notify();
          } catch (notifyErr) {
            recordResetError(errors, 'STATE_MANAGER_NOTIFY_FAILED', notifyErr);
          }
        }
      }
    } catch (smErr) {
      recordResetError(errors, 'STATE_MANAGER_ACCESS_FAILED', smErr);
    }

    // Clear pages array if exposed
    try {
      if (typeof window.pages !== 'undefined') {
        if (Array.isArray(window.pages)) window.pages = [];
        else recordResetError(errors, 'WINDOW_PAGES_INVALID_TYPE');
      }
      if (typeof window.currentPageIndex !== 'undefined') {
        if (typeof window.currentPageIndex === 'number') window.currentPageIndex = 0;
        else recordResetError(errors, 'WINDOW_PAGE_INDEX_INVALID_TYPE');
      }
    } catch (pagesErr) {
      recordResetError(errors, 'WINDOW_PAGES_CLEAR_FAILED', pagesErr);
    }

    // Call global reset/clear helpers if provided by the board runtime
    try {
      if (typeof window.resetBoard === 'function') {
        window.resetBoard();
      } else if (typeof window.clearCanvas === 'function') {
        window.clearCanvas();
      } else if (window.canvasManager) {
        if (typeof window.canvasManager.clearCanvas === 'function') window.canvasManager.clearCanvas();
        else if (typeof window.canvasManager.clear === 'function') window.canvasManager.clear();
        if (typeof window.canvasManager.render === 'function') window.canvasManager.render();
      }
    } catch (globalResetErr) {
      recordResetError(errors, 'GLOBAL_RESET_FAILED', globalResetErr);
    }

    // Fallback: wipe main canvas 2D contexts so no previous board pixels remain visible
    try {
      if (typeof document !== 'undefined' && typeof document.querySelectorAll === 'function') {
        var canvases = document.querySelectorAll('#whiteboard-canvas, #whiteboard-overlay, canvas[data-board-canvas]');
        for (var ci = 0; ci < canvases.length; ci++) {
          var c = canvases[ci];
          if (c && typeof c.getContext === 'function') {
            var ctx = c.getContext('2d');
            if (ctx && typeof ctx.clearRect === 'function') {
              ctx.clearRect(0, 0, c.width || 0, c.height || 0);
            }
          }
        }
      }
    } catch (canvasErr) {
      recordResetError(errors, 'CANVAS_CLEAR_FAILED', canvasErr);
    }

    // Remove stale local board storage keys
    try {
      if (typeof localStorage !== 'undefined' && localStorage) {
        for (var li = 0; li < BOARD_LOCAL_STORAGE_KEYS.length; li++) {
          localStorage.removeItem(BOARD_LOCAL_STORAGE_KEYS[li]);
        }
      }
    } catch (lsErr) {
      recordResetError(errors, 'LOCAL_STORAGE_CLEAR_FAILED', lsErr);
    }

    var remaining = verifyBoardStateEmpty(errors);
    var verifiedEmpty = remaining.length === 0;
    var ok = errors.length === 0 && verifiedEmpty;
    var primaryError = ok ? '' : (errors[0] || remaining[0] || 'RESET_VERIFICATION_FAILED');
    if (!ok) {
      state.lastSaveError = primaryError;
    }
    state.saveBlocked = !ok;

    if (typeof document !== 'undefined' && typeof CustomEvent === 'function') {
      try {
        document.dispatchEvent(new CustomEvent('tanboard:board-reset', {
          detail: {
            boardId: state.boardId,
            requestId: opts.requestId || '',
            ok: ok,
            error: primaryError,
            errors: errors,
            remaining: remaining,
            verifiedEmpty: verifiedEmpty
          }
        }));
      } catch (_) {}
    }
    return {
      ok: ok,
      error: primaryError,
      errors: errors,
      remaining: remaining,
      verifiedEmpty: verifiedEmpty
    };
  }

  function captureRollbackContext() {
    var lsBackup = {};
    try {
      if (typeof localStorage !== 'undefined' && localStorage) {
        for (var i = 0; i < BOARD_LOCAL_STORAGE_KEYS.length; i++) {
          var k = BOARD_LOCAL_STORAGE_KEYS[i];
          var v = localStorage.getItem(k);
          if (v !== null && v !== undefined) {
            lsBackup[k] = v;
          }
        }
      }
    } catch (_) {}

    var sm = window.stateManager;
    var smSnapshot = null;
    var smProps = null;
    if (sm && typeof sm === 'object') {
      if (typeof sm.saveProjectState === 'function') {
        try {
          var saved = sm.saveProjectState();
          if (saved !== null && saved !== undefined) {
            smSnapshot = typeof saved === 'string' ? saved : JSON.stringify(saved);
          }
        } catch (_) {}
      } else if (typeof sm.serialize === 'function') {
        try {
          var ser = sm.serialize();
          if (ser !== null && ser !== undefined) {
            smSnapshot = ser;
          }
        } catch (_) {}
      }
      smProps = {
        objects: Array.isArray(sm.objects) ? sm.objects.slice() : undefined,
        pdfSlides: Array.isArray(sm.pdfSlides) ? sm.pdfSlides.slice() : undefined,
        currentSlideIndex: typeof sm.currentSlideIndex === 'number' ? sm.currentSlideIndex : undefined,
        undoStack: Array.isArray(sm.undoStack) ? sm.undoStack.slice() : undefined,
        redoStack: Array.isArray(sm.redoStack) ? sm.redoStack.slice() : undefined,
        history: Array.isArray(sm.history) ? sm.history.slice() : undefined,
        selectedObject: typeof sm.selectedObject !== 'undefined' ? sm.selectedObject : undefined,
        backgroundPdfData: typeof sm.backgroundPdfData !== 'undefined' ? sm.backgroundPdfData : undefined,
        smObjects: (sm.sm && isPlainObject(sm.sm) && Array.isArray(sm.sm.objects)) ? sm.sm.objects.slice() : undefined,
        smSelectedObject: (sm.sm && isPlainObject(sm.sm) && typeof sm.sm.selectedObject !== 'undefined')
          ? sm.sm.selectedObject
          : undefined
      };
    }

    return {
      boardId: state.boardId,
      dirty: state.dirty,
      pages: Array.isArray(window.pages) ? window.pages.slice() : undefined,
      currentPageIndex: typeof window.currentPageIndex === 'number' ? window.currentPageIndex : undefined,
      localStorage: lsBackup,
      smSnapshot: smSnapshot,
      smProps: smProps
    };
  }

  function restoreSmPropsFromRollback(sm, p) {
    if (!sm || !p) return;
    try {
      if (typeof p.objects !== 'undefined') sm.objects = p.objects.slice();
      if (typeof p.pdfSlides !== 'undefined') sm.pdfSlides = p.pdfSlides.slice();
      if (typeof p.currentSlideIndex === 'number') sm.currentSlideIndex = p.currentSlideIndex;
      if (typeof p.undoStack !== 'undefined') sm.undoStack = p.undoStack.slice();
      if (typeof p.redoStack !== 'undefined') sm.redoStack = p.redoStack.slice();
      if (typeof p.history !== 'undefined') sm.history = p.history.slice();
      if (typeof p.selectedObject !== 'undefined') sm.selectedObject = p.selectedObject;
      if (typeof p.backgroundPdfData !== 'undefined') sm.backgroundPdfData = p.backgroundPdfData;
      if (sm.sm && isPlainObject(sm.sm)) {
        if (typeof p.smObjects !== 'undefined') sm.sm.objects = p.smObjects.slice();
        if (typeof p.smSelectedObject !== 'undefined') sm.sm.selectedObject = p.smSelectedObject;
      }
      if (typeof sm.notify === 'function') sm.notify();
    } catch (_) {}
  }

  function rollbackBoardState(rollback, skipSmLoadMethod) {
    if (!rollback) return;
    state.boardId = rollback.boardId;
    state.dirty = rollback.dirty;
    state.saveBlocked = true;

    try {
      if (typeof localStorage !== 'undefined' && localStorage) {
        for (var i = 0; i < BOARD_LOCAL_STORAGE_KEYS.length; i++) {
          var k = BOARD_LOCAL_STORAGE_KEYS[i];
          if (Object.prototype.hasOwnProperty.call(rollback.localStorage, k)) {
            localStorage.setItem(k, rollback.localStorage[k]);
          } else {
            localStorage.removeItem(k);
          }
        }
      }
    } catch (_) {}

    try {
      if (typeof rollback.pages !== 'undefined') window.pages = rollback.pages.slice();
      if (typeof rollback.currentPageIndex === 'number') window.currentPageIndex = rollback.currentPageIndex;
    } catch (_) {}

    try {
      var sm = window.stateManager;
      if (sm && typeof sm === 'object') {
        var usedSmMethod = false;
        if (!skipSmLoadMethod && rollback.smSnapshot !== null && rollback.smSnapshot !== undefined) {
          if (typeof sm.loadProjectState === 'function') {
            usedSmMethod = true;
            try {
              var res = sm.loadProjectState(rollback.smSnapshot);
              if (res && typeof res.then === 'function') {
                res.then(function (val) {
                  if (val === false) restoreSmPropsFromRollback(sm, rollback.smProps);
                }, function () {
                  restoreSmPropsFromRollback(sm, rollback.smProps);
                });
              } else if (res === false) {
                restoreSmPropsFromRollback(sm, rollback.smProps);
              }
            } catch (_) {
              restoreSmPropsFromRollback(sm, rollback.smProps);
            }
          } else if (typeof sm.deserialize === 'function') {
            usedSmMethod = true;
            try {
              var dArg = typeof rollback.smSnapshot === 'string'
                ? safeJsonParse(rollback.smSnapshot, rollback.smSnapshot)
                : rollback.smSnapshot;
              var dRes = sm.deserialize(dArg);
              if (dRes === false) restoreSmPropsFromRollback(sm, rollback.smProps);
            } catch (_) {
              restoreSmPropsFromRollback(sm, rollback.smProps);
            }
          }
        }
        if (!usedSmMethod) {
          restoreSmPropsFromRollback(sm, rollback.smProps);
        }
      }
      if (window.canvasManager && typeof window.canvasManager.render === 'function') {
        window.canvasManager.render();
      }
    } catch (_) {}
  }

  function unwrapSnapshot(parsed, rawStr) {
    if (isPlainObject(parsed) && typeof parsed.storageKey === 'string' && typeof parsed.raw === 'string') {
      var innerCheck = validateStorageWrapperRaw(parsed.raw);
      return {
        isStorageWrapper: true,
        storageKey: parsed.storageKey,
        storageRaw: parsed.raw,
        effectiveRaw: parsed.raw,
        effectiveParsed: innerCheck.ok ? innerCheck.inner : null
      };
    }
    return {
      isStorageWrapper: false,
      storageKey: '',
      storageRaw: '',
      effectiveRaw: typeof rawStr === 'string' ? rawStr : JSON.stringify(parsed),
      effectiveParsed: parsed
    };
  }

  function getStateManagerObjectsArray(sm) {
    if (!sm || typeof sm !== 'object') return null;
    if (Array.isArray(sm.objects)) return sm.objects;
    if (sm.sm && isPlainObject(sm.sm) && Array.isArray(sm.sm.objects)) return sm.sm.objects;
    return null;
  }

  function filterNonBlankBoardObjects(arr) {
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var item = arr[i];
      if (!item || (!item.isBlank && !item.isPDFBackground)) {
        out.push(item);
      }
    }
    return out;
  }

  function verifyRestoredState(target, mode) {
    if (!target || target.effectiveParsed === null || target.effectiveParsed === undefined) {
      return { ok: false, error: 'INVALID_STRUCTURE' };
    }
    var eff = target.effectiveParsed;

    if (mode === 'localStorage') {
      try {
        if (typeof localStorage === 'undefined' || !localStorage) {
          return { ok: false, error: 'STORAGE_VERIFICATION_FAILED' };
        }
        var storedVal = localStorage.getItem(target.storageKey);
        if (storedVal !== target.storageRaw) {
          return { ok: false, error: 'STORAGE_VERIFICATION_FAILED' };
        }
        if (Array.isArray(eff) && Array.isArray(window.pages) && window.pages.length !== eff.length) {
          return { ok: false, error: 'PARTIAL_RESTORE_PAGES_MISMATCH' };
        }
        return { ok: true, error: '' };
      } catch (_) {
        return { ok: false, error: 'STORAGE_VERIFICATION_FAILED' };
      }
    }

    if (mode === 'windowPages') {
      if (!isPlainObject(eff) || !Array.isArray(eff.pages) || !Array.isArray(window.pages)) {
        return { ok: false, error: 'PARTIAL_RESTORE_PAGES_MISMATCH' };
      }
      if (window.pages.length !== eff.pages.length) {
        return { ok: false, error: 'PARTIAL_RESTORE_PAGES_MISMATCH' };
      }
      if (typeof eff.currentPageIndex === 'number' && window.currentPageIndex !== eff.currentPageIndex) {
        return { ok: false, error: 'PARTIAL_RESTORE_PAGE_INDEX_MISMATCH' };
      }
      return { ok: true, error: '' };
    }

    var sm = window.stateManager;
    if (!sm || typeof sm !== 'object') {
      return { ok: false, error: 'STATE_MANAGER_UNAVAILABLE' };
    }

    if (Array.isArray(eff)) {
      var arrObjs = getStateManagerObjectsArray(sm);
      var nonBlankArr = arrObjs ? filterNonBlankBoardObjects(arrObjs) : null;
      var matchedCount = (nonBlankArr && nonBlankArr.length === eff.length) ||
        (Array.isArray(sm.pdfSlides) && sm.pdfSlides.length === eff.length) ||
        (Array.isArray(window.pages) && window.pages.length === eff.length);
      if (!matchedCount) {
        return { ok: false, error: 'PARTIAL_RESTORE_ARRAY_MISMATCH' };
      }
      return { ok: true, error: '' };
    }

    if (!isPlainObject(eff)) {
      return { ok: false, error: 'INVALID_STRUCTURE' };
    }

    if (Array.isArray(eff.objects)) {
      var smObjs = getStateManagerObjectsArray(sm);
      if (!smObjs) {
        return { ok: false, error: 'PARTIAL_RESTORE_OBJECTS_MISMATCH' };
      }
      var expectedObjs = filterNonBlankBoardObjects(eff.objects);
      var actualObjs = filterNonBlankBoardObjects(smObjs);
      if (actualObjs.length !== expectedObjs.length) {
        return { ok: false, error: 'PARTIAL_RESTORE_OBJECTS_MISMATCH' };
      }
      for (var oi = 0; oi < expectedObjs.length; oi++) {
        var expObj = expectedObjs[oi];
        if (expObj && expObj.id != null) {
          var foundId = false;
          for (var ai = 0; ai < actualObjs.length; ai++) {
            if (actualObjs[ai] && actualObjs[ai].id === expObj.id) {
              foundId = true;
              break;
            }
          }
          if (!foundId) {
            return { ok: false, error: 'PARTIAL_RESTORE_OBJECTS_MISMATCH' };
          }
        }
      }
    }

    if (Array.isArray(eff.pdfSlides)) {
      if (!Array.isArray(sm.pdfSlides)) {
        return { ok: false, error: 'PARTIAL_RESTORE_SLIDES_MISMATCH' };
      }
      if (eff.pdfSlides.length > 0) {
        if (sm.pdfSlides.length !== eff.pdfSlides.length) {
          return { ok: false, error: 'PARTIAL_RESTORE_SLIDES_MISMATCH' };
        }
      } else {
        for (var si = 0; si < sm.pdfSlides.length; si++) {
          var slide = sm.pdfSlides[si];
          if (!slide || (!slide.isBlank && slide.type !== 'blank')) {
            return { ok: false, error: 'PARTIAL_RESTORE_SLIDES_MISMATCH' };
          }
        }
      }
    }

    if (typeof eff.currentSlideIndex === 'number' && sm.currentSlideIndex !== eff.currentSlideIndex) {
      return { ok: false, error: 'PARTIAL_RESTORE_SLIDE_INDEX_MISMATCH' };
    }

    if (Array.isArray(eff.pages) && eff.pages.length > 0) {
      var pagesLoadedInWindow = Array.isArray(window.pages) && window.pages.length === eff.pages.length;
      var loadedObjs = getStateManagerObjectsArray(sm);
      var pagesLoadedInSm = (loadedObjs && filterNonBlankBoardObjects(loadedObjs).length === eff.pages.length) ||
        (Array.isArray(sm.pdfSlides) && sm.pdfSlides.length === eff.pages.length);
      if (!pagesLoadedInWindow && !pagesLoadedInSm) {
        return { ok: false, error: 'PARTIAL_RESTORE_PAGES_MISMATCH' };
      }
    }

    return { ok: true, error: '' };
  }

  function isSessionStillCurrent(session, scheduledEpoch) {
    if (!session || session.finished) return false;
    if (typeof scheduledEpoch === 'number' && scheduledEpoch !== loadEpoch) return false;
    if (session.epoch !== loadEpoch) return false;
    if (activeLoadSession && activeLoadSession !== session) return false;
    if (session.requestId && activeLoadRequestId && session.requestId !== activeLoadRequestId) return false;
    return true;
  }

  function completeLoadSessionSuccess(session) {
    if (!isSessionStillCurrent(session, session.epoch)) return;
    session.finished = true;
    activeLoadSession = null;
    state.dirty = false;
    state.saveBlocked = false;
    state.lastSaveError = '';
    clearRestoreTimers();
    notifyHostLoadAck(session.requestId, session.boardId, true, '');
    if (typeof document !== 'undefined' && typeof CustomEvent === 'function') {
      try {
        document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', {
          detail: { ok: true, requestId: session.requestId || '', boardId: session.boardId || state.boardId }
        }));
      } catch (_) {}
    }
  }

  function failLoadSession(session, errorCode, skipSmLoadRollback) {
    if (!session || session.finished || session.epoch !== loadEpoch) return;
    session.finished = true;
    activeLoadSession = null;
    clearRestoreTimers();
    state.saveBlocked = true;
    state.lastSaveError = errorCode || 'LOAD_FAILED';
    rollbackBoardState(session.rollback, Boolean(skipSmLoadRollback));
    notifyHostLoadAck(session.requestId, session.boardId, false, errorCode || 'LOAD_FAILED');
  }

  function scheduleRestoreRetry(session, attempts) {
    if (!isSessionStillCurrent(session, session.epoch)) return;
    var nextAttempt = (attempts || 0) + 1;
    if (nextAttempt > 5) {
      failLoadSession(session, 'LOAD_FAILED', false);
      return;
    }
    session.attempts = nextAttempt;
    var scheduledEpoch = session.epoch;
    pendingSnapshotToRestore = {
      session: session,
      parsed: session.parsed,
      rawStr: session.rawStr,
      attempts: nextAttempt,
      requestId: session.requestId || '',
      boardId: session.boardId
    };
    var timerId = setTimeout(function () {
      removeTrackedTimeout(timerId);
      if (!isSessionStillCurrent(session, scheduledEpoch)) {
        return;
      }
      if (session.dispatchedAttempt >= nextAttempt) {
        return;
      }
      session.dispatchedAttempt = nextAttempt;
      try {
        var applied = applyRestoreNow(session, nextAttempt);
        if (!applied && isSessionStillCurrent(session, scheduledEpoch)) {
          scheduleRestoreRetry(session, nextAttempt);
        }
      } catch (_) {
        failLoadSession(session, 'LOAD_EXCEPTION', false);
      }
    }, 350 * nextAttempt);
    activeRestoreTimeoutIds.push(timerId);
  }

  function applyRestoreNow(session, attempts) {
    if (!isSessionStillCurrent(session, session.epoch)) {
      return false;
    }
    var target = unwrapSnapshot(session.parsed, session.rawStr);
    if (target.isStorageWrapper && target.effectiveParsed === null) {
      failLoadSession(session, 'INVALID_STORAGE_WRAPPER', true);
      return false;
    }
    var scheduledEpoch = session.epoch;

    if (window.stateManager && typeof window.stateManager.loadProjectState === 'function') {
      var result;
      try {
        result = window.stateManager.loadProjectState(target.effectiveRaw);
      } catch (syncErr) {
        if (typeof console !== 'undefined' && console.warn) {
          console.warn('TanBoard loadProjectState threw:', syncErr);
        }
        failLoadSession(session, 'LOAD_PROJECT_STATE_ERROR', true);
        return false;
      }
      if (result === false) {
        failLoadSession(session, 'LOAD_PROJECT_STATE_RETURNED_FALSE', true);
        return false;
      }
      if (result && typeof result.then === 'function') {
        result.then(function (resolvedVal) {
          if (!isSessionStillCurrent(session, scheduledEpoch)) return;
          if (resolvedVal === false) {
            failLoadSession(session, 'LOAD_PROJECT_STATE_RETURNED_FALSE', true);
            return;
          }
          var asyncVerification = verifyRestoredState(target, 'stateManager');
          if (!asyncVerification.ok) {
            failLoadSession(session, asyncVerification.error || 'LOAD_VERIFICATION_FAILED', true);
            return;
          }
          completeLoadSessionSuccess(session);
        }).catch(function (err) {
          if (!isSessionStillCurrent(session, scheduledEpoch)) return;
          if (typeof console !== 'undefined' && console.warn) {
            console.warn('TanBoard loadProjectState failed:', err);
          }
          failLoadSession(session, 'LOAD_PROJECT_STATE_FAILED', true);
        });
        return true;
      }
      var syncVerification = verifyRestoredState(target, 'stateManager');
      if (!syncVerification.ok) {
        failLoadSession(session, syncVerification.error || 'LOAD_VERIFICATION_FAILED', true);
        return false;
      }
      completeLoadSessionSuccess(session);
      return true;
    }

    if (window.stateManager && typeof window.stateManager.deserialize === 'function') {
      var dResult;
      try {
        dResult = window.stateManager.deserialize(target.effectiveParsed);
      } catch (dErr) {
        failLoadSession(session, 'DESERIALIZE_ERROR', true);
        return false;
      }
      if (dResult === false) {
        failLoadSession(session, 'DESERIALIZE_RETURNED_FALSE', true);
        return false;
      }
      if (dResult && typeof dResult.then === 'function') {
        dResult.then(function (resolvedVal) {
          if (!isSessionStillCurrent(session, scheduledEpoch)) return;
          if (resolvedVal === false) {
            failLoadSession(session, 'DESERIALIZE_RETURNED_FALSE', true);
            return;
          }
          var dAsyncVerification = verifyRestoredState(target, 'stateManager');
          if (!dAsyncVerification.ok) {
            failLoadSession(session, dAsyncVerification.error || 'LOAD_VERIFICATION_FAILED', true);
            return;
          }
          completeLoadSessionSuccess(session);
        }).catch(function () {
          if (!isSessionStillCurrent(session, scheduledEpoch)) return;
          failLoadSession(session, 'DESERIALIZE_FAILED', true);
        });
        return true;
      }
      var dSyncVerification = verifyRestoredState(target, 'stateManager');
      if (!dSyncVerification.ok) {
        failLoadSession(session, dSyncVerification.error || 'LOAD_VERIFICATION_FAILED', true);
        return false;
      }
      completeLoadSessionSuccess(session);
      return true;
    }

    if (window.stateManager && isPlainObject(target.effectiveParsed) &&
        (Array.isArray(target.effectiveParsed.objects) || Array.isArray(target.effectiveParsed.pdfSlides))) {
      var effObj = target.effectiveParsed;
      if (Array.isArray(effObj.objects)) window.stateManager.objects = effObj.objects.slice();
      if (Array.isArray(effObj.pdfSlides)) window.stateManager.pdfSlides = effObj.pdfSlides.slice();
      if (typeof effObj.currentSlideIndex === 'number') window.stateManager.currentSlideIndex = effObj.currentSlideIndex;
      try {
        if (window.canvasManager && typeof window.canvasManager.render === 'function') {
          window.canvasManager.render();
        }
      } catch (_) {}
      var propsVerification = verifyRestoredState(target, 'stateManagerProps');
      if (!propsVerification.ok) {
        failLoadSession(session, propsVerification.error || 'LOAD_VERIFICATION_FAILED', false);
        return false;
      }
      completeLoadSessionSuccess(session);
      return true;
    }

    if (isPlainObject(target.effectiveParsed) && Array.isArray(target.effectiveParsed.pages) && Array.isArray(window.pages)) {
      window.pages = target.effectiveParsed.pages.slice();
      if (typeof target.effectiveParsed.currentPageIndex === 'number') {
        window.currentPageIndex = target.effectiveParsed.currentPageIndex;
      }
      try {
        if (window.canvasManager && typeof window.canvasManager.render === 'function') {
          window.canvasManager.render();
        }
      } catch (_) {}
      var pagesVerification = verifyRestoredState(target, 'windowPages');
      if (!pagesVerification.ok) {
        failLoadSession(session, pagesVerification.error || 'LOAD_VERIFICATION_FAILED', false);
        return false;
      }
      completeLoadSessionSuccess(session);
      return true;
    }

    if (target.isStorageWrapper) {
      try {
        localStorage.setItem(target.storageKey, target.storageRaw);
        if (Array.isArray(target.effectiveParsed) && Array.isArray(window.pages)) {
          window.pages = target.effectiveParsed.slice();
        }
      } catch (_) {
        failLoadSession(session, 'STORAGE_WRITE_FAILED', false);
        return false;
      }
      var lsVerification = verifyRestoredState(target, 'localStorage');
      if (!lsVerification.ok) {
        failLoadSession(session, lsVerification.error || 'STORAGE_VERIFICATION_FAILED', false);
        return false;
      }
      completeLoadSessionSuccess(session);
      return true;
    }

    return false;
  }

  function restoreBoardSnapshot(snapshotJson, requestId, targetBoardId) {
    var reqId = requestId ? String(requestId) : '';
    var bId = targetBoardId != null ? String(targetBoardId) : state.boardId;
    if (reqId) {
      activeLoadRequestId = reqId;
    }
    loadEpoch++;
    clearRestoreTimers();
    activeLoadSession = null;

    if (snapshotJson === undefined || snapshotJson === null) {
      state.saveBlocked = true;
      notifyHostLoadAck(reqId, bId, false, 'EMPTY_SNAPSHOT');
      return false;
    }

    var rawStr = '';
    var parsed = null;
    if (typeof snapshotJson === 'string') {
      var trimmed = snapshotJson.trim();
      if (!trimmed) {
        state.saveBlocked = true;
        notifyHostLoadAck(reqId, bId, false, 'EMPTY_SNAPSHOT');
        return false;
      }
      if (trimmed === 'null') {
        state.saveBlocked = true;
        notifyHostLoadAck(reqId, bId, false, 'NULL_SNAPSHOT');
        return false;
      }
      rawStr = snapshotJson;
      try {
        parsed = JSON.parse(trimmed);
      } catch (_) {
        state.saveBlocked = true;
        notifyHostLoadAck(reqId, bId, false, 'INVALID_JSON');
        return false;
      }
    } else {
      parsed = snapshotJson;
      try {
        rawStr = JSON.stringify(parsed);
      } catch (_) {
        state.saveBlocked = true;
        notifyHostLoadAck(reqId, bId, false, 'INVALID_JSON');
        return false;
      }
    }

    var validation = validateSnapshotObject(parsed, { allowStorageWrapper: true });
    if (!validation.ok) {
      state.saveBlocked = true;
      notifyHostLoadAck(reqId, bId, false, validation.error || 'INVALID_STRUCTURE');
      return false;
    }

    var rollbackCtx = captureRollbackContext();

    // Explicit empty snapshot `{}` MUST perform a real verified board reset (never a no-op).
    if (Object.keys(parsed).length === 0) {
      var emptyResetRes = resetBoardState({ requestId: reqId, preserveLoadEpoch: true });
      if (!emptyResetRes.ok) {
        state.saveBlocked = true;
        state.boardId = rollbackCtx.boardId;
        notifyHostLoadAck(reqId, bId, false, emptyResetRes.error || 'RESET_FAILED');
        return false;
      }
      if (targetBoardId != null) state.boardId = bId;
      state.saveBlocked = false;
      notifyHostLoadAck(reqId, bId, true, '');
      return true;
    }

    // Lock saves while wiping and loading the new board so no partial/wrong content can persist.
    state.saveBlocked = true;

    // Always wipe previous board state BEFORE loading the new board so no objects leak across boards.
    var preLoadResetRes = resetBoardState({ requestId: reqId, preserveLoadEpoch: true });
    if (!preLoadResetRes.ok) {
      rollbackBoardState(rollbackCtx, false);
      state.saveBlocked = true;
      notifyHostLoadAck(reqId, bId, false, preLoadResetRes.error || 'RESET_FAILED');
      return false;
    }

    if (targetBoardId != null) {
      state.boardId = bId;
    }

    var session = {
      epoch: loadEpoch,
      requestId: reqId,
      boardId: bId,
      parsed: parsed,
      rawStr: rawStr,
      attempts: 0,
      dispatchedAttempt: 0,
      finished: false,
      rollback: rollbackCtx
    };
    activeLoadSession = session;
    // Restore puts saveBlocked=true until applyRestoreNow verifies completion.
    state.saveBlocked = true;

    try {
      var immediateResult = applyRestoreNow(session, 0);
      if (session.finished) {
        return !state.saveBlocked;
      }
      if (immediateResult) {
        return true;
      }
      // Runtime (e.g. StateManager) may still be booting: poll briefly under the session epoch guard.
      var scheduledEpoch = session.epoch;
      pendingSnapshotToRestore = {
        session: session,
        parsed: parsed,
        rawStr: rawStr,
        attempts: 0,
        requestId: reqId,
        boardId: bId
      };
      if (!restoreRetryTimer) {
        restoreRetryTimer = setInterval(function () {
          if (!isSessionStillCurrent(session, scheduledEpoch)) {
            if (restoreRetryTimer !== null && restoreRetryTimer !== undefined) {
              clearInterval(restoreRetryTimer);
              restoreRetryTimer = null;
            }
            return;
          }
          session.attempts++;
          try {
            var retryRes = applyRestoreNow(session, session.attempts);
            if (session.finished) {
              clearRestoreTimers();
              return;
            }
            if (retryRes) {
              if (restoreRetryTimer !== null && restoreRetryTimer !== undefined) {
                clearInterval(restoreRetryTimer);
                restoreRetryTimer = null;
              }
              return;
            }
          } catch (_) {
            failLoadSession(session, 'LOAD_EXCEPTION', false);
            return;
          }
          if (session.attempts >= 25) {
            failLoadSession(session, 'LOAD_TIMEOUT', false);
          }
        }, 200);
      }
      return true;
    } catch (_) {
      failLoadSession(session, 'LOAD_EXCEPTION', false);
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
    if (state.saveBlocked) {
      state.lastSaveError = state.lastSaveError || 'BOARD_SAVE_LOCKED';
      return Promise.resolve({ ok: false, requestId: reqId, error: 'BOARD_SAVE_LOCKED' });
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
    var useOversizedLocalPath = false;
    if (bytes > MAX_SNAPSHOT_BYTES) {
      if (typeof host.saveOversizedBoardStateAsync === 'function') {
        useOversizedLocalPath = true;
        document.dispatchEvent(new CustomEvent('tanboard:snapshot-too-large', {
          detail: {
            requestId: reqId,
            ok: true,
            mode: 'LOCAL_COMPRESSED',
            byteLength: bytes,
            maxBytes: MAX_SNAPSHOT_BYTES
          }
        }));
      } else {
        state.lastSaveError = 'PAYLOAD_TOO_LARGE';
        if (typeof host.reportSaveSkipped === 'function') {
          try { host.reportSaveSkipped(reqId, 'PAYLOAD_TOO_LARGE'); } catch (_) {}
        }
        var dispatchTooLarge = function (gzipBytes) {
          var detail = {
            requestId: reqId,
            ok: false,
            error: 'PAYLOAD_TOO_LARGE',
            byteLength: bytes,
            gzipBytes: gzipBytes,
            maxBytes: MAX_SNAPSHOT_BYTES
          };
          document.dispatchEvent(new CustomEvent('tanboard:snapshot-too-large', { detail: detail }));
          document.dispatchEvent(new CustomEvent('tanboard:save-ack', { detail: detail }));
        };
        if (typeof CompressionStream === 'function' && typeof Blob === 'function' && typeof Response === 'function') {
          try {
            var cs = new CompressionStream('gzip');
            var compressedStream = new Blob([json]).stream().pipeThrough(cs);
            new Response(compressedStream).arrayBuffer().then(function (buf) {
              dispatchTooLarge(buf.byteLength);
            }).catch(function () {
              dispatchTooLarge(null);
            });
          } catch (_) {
            dispatchTooLarge(null);
          }
        } else {
          dispatchTooLarge(null);
        }
        return Promise.resolve({ ok: false, requestId: reqId, error: 'PAYLOAD_TOO_LARGE', byteLength: bytes });
      }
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
        if (useOversizedLocalPath && typeof host.saveOversizedBoardStateAsync === 'function') {
          var acceptedOversized = host.saveOversizedBoardStateAsync(reqId, targetBoardId, json);
          if (!acceptedOversized) {
            resolvePendingSave(reqId, false, 'PAYLOAD_TOO_LARGE');
          }
        } else if (typeof host.saveBoardStateAsync === 'function') {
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
    restoreSnapshot: restoreBoardSnapshot,
    resetBoard: resetBoardState,
    getPendingTimerCount: getPendingTimerCount,
    rescanResources: retryMissingImages
  };

  // Pre-seed sapah_lang BEFORE main.js runs its top-level init!
  (function preSeedFromHost() {
    ensureInjectedStyles();
    suppressLegacyLoader();
    var host = getHost();
    if (host && typeof host.getSessionContext === 'function') {
      var ctx = safeJsonParse(host.getSessionContext(), null);
      if (ctx && ctx.language) {
        syncLegacyLanguageStorage(ctx.language);
      }
      if (ctx && ctx.fontScale != null) {
        var sc = Number(ctx.fontScale);
        if (Number.isFinite(sc) && sc >= 0.75 && sc <= 1.8) {
          document.documentElement.style.setProperty('--tanboard-font-scale', String(sc));
        }
      }
    }
  })();

  // Native host -> WebView event hooks
  window.addEventListener('online', function () { applyOnlineState(true); });
  window.addEventListener('offline', function () { applyOnlineState(false); });
  document.addEventListener('tanboard:apply-config', function (e) { applySessionConfig(e.detail); });
  document.addEventListener('tanboard:network-state', function (e) {
    applyOnlineState(e.detail && typeof e.detail.online === 'boolean' ? e.detail.online : navigator.onLine);
  });
  document.addEventListener('tanboard:resources-ready', function () {
    retryMissingImages();
  });
  document.addEventListener('tanboard:reset-board', function (e) {
    var detail = e.detail || {};
    var reqId = detail.requestId ? String(detail.requestId) : '';
    var bId = detail.boardId != null ? String(detail.boardId) : '';
    if (reqId) activeLoadRequestId = reqId;
    var rollback = captureRollbackContext();
    var resetRes = resetBoardState({ requestId: reqId });
    if (!resetRes.ok) {
      state.saveBlocked = true;
      state.boardId = rollback.boardId;
      notifyHostLoadAck(reqId, bId, false, resetRes.error || 'RESET_FAILED');
      return;
    }
    if (detail.boardId != null) state.boardId = bId;
    state.saveBlocked = false;
    notifyHostLoadAck(reqId, bId, true, '');
  });
  document.addEventListener('tanboard:load-board', function (e) {
    var detail = e.detail || {};
    var reqId = detail.requestId ? String(detail.requestId) : '';
    var bId = detail.boardId != null ? String(detail.boardId) : state.boardId;
    if (detail.reset === true) {
      if (reqId) activeLoadRequestId = reqId;
      var rollback = captureRollbackContext();
      var resetRes = resetBoardState({ requestId: reqId });
      if (!resetRes.ok) {
        state.saveBlocked = true;
        state.boardId = rollback.boardId;
        notifyHostLoadAck(reqId, bId, false, resetRes.error || 'RESET_FAILED');
        return;
      }
      if (detail.boardId != null) state.boardId = bId;
      state.saveBlocked = false;
      notifyHostLoadAck(reqId, bId, true, '');
      return;
    }
    restoreBoardSnapshot(detail.snapshotJson, reqId, bId);
  });
  document.addEventListener('tanboard:request-save', function (e) {
    var reqId = e.detail && e.detail.requestId ? String(e.detail.requestId) : undefined;
    window.TanBoardBridge.saveBoard(undefined, reqId);
  });

  installImageErrorListener();

  function bootstrapFromHost() {
    ensureInjectedStyles();
    suppressLegacyLoader();
    var host = getHost();
    if (host && typeof host.getSessionContext === 'function') {
      var ctx = safeJsonParse(host.getSessionContext(), null);
      if (ctx) applySessionConfig(ctx);
    } else {
      applyOnlineState(navigator.onLine !== false);
    }
    ensureOfflineChip();
    installFontScaleObserver();
    setTimeout(scanBrokenImages, 700);
    setTimeout(scheduleFontScaleApply, 500);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', bootstrapFromHost, { once: true });
  } else {
    bootstrapFromHost();
  }
})();
