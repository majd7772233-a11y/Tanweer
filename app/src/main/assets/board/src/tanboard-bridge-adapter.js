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
  var activeLoadRequestId = '';
  var fontScaleObserver = null;
  var fontScaleDebounceTimer = null;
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
        var lsKeys = ['tanboard_pages', 'sapah_board_pages', 'boardState'];
        for (var i = 0; i < lsKeys.length; i++) {
          var raw = localStorage.getItem(lsKeys[i]);
          if (raw) {
            data = { storageKey: lsKeys[i], raw: raw };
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
    if (restoreRetryTimer) {
      clearInterval(restoreRetryTimer);
      restoreRetryTimer = null;
    }
    pendingSnapshotToRestore = null;
  }

  function isPlainObject(val) {
    return val !== null && typeof val === 'object' && !Array.isArray(val);
  }

  function validateSnapshotObject(parsed) {
    if (!isPlainObject(parsed)) {
      return { ok: false, error: 'INVALID_STRUCTURE' };
    }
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
        if (typeof v !== 'number' || !Number.isInteger(v) || v < 0) {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      }
      if (k === 'version') {
        if (typeof v !== 'string' && (typeof v !== 'number' || !Number.isFinite(v))) {
          return { ok: false, error: 'INVALID_FIELD_TYPE' };
        }
      } else if (k === 'updatedAt') {
        if (typeof v !== 'number' || !Number.isFinite(v) || v < 0) {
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
      if (!hasStorageKey || !hasRaw) {
        return { ok: false, error: 'INVALID_STORAGE_WRAPPER' };
      }
      if (typeof parsed.storageKey !== 'string' || !parsed.storageKey.trim()) {
        return { ok: false, error: 'INVALID_STORAGE_WRAPPER' };
      }
      if (typeof parsed.raw !== 'string') {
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

  function verifyBoardStateEmpty(errors) {
    var remaining = [];
    if (pendingSnapshotToRestore !== null || restoreRetryTimer !== null) {
      remaining.push('PENDING_RESTORE_ACTIVE');
    }
    if (state.dirty !== false) {
      remaining.push('STATE_STILL_DIRTY');
    }
    try {
      var sm = window.stateManager;
      if (sm && typeof sm === 'object') {
        if (Array.isArray(sm.objects) && sm.objects.length > 0) remaining.push('STATE_MANAGER_OBJECTS_NOT_EMPTY');
        if (Array.isArray(sm.pdfSlides) && sm.pdfSlides.length > 0) remaining.push('STATE_MANAGER_SLIDES_NOT_EMPTY');
        if (typeof sm.currentSlideIndex === 'number' && sm.currentSlideIndex !== 0) remaining.push('STATE_MANAGER_SLIDE_INDEX_NOT_ZERO');
        if (sm.sm && typeof sm.sm === 'object' && Array.isArray(sm.sm.objects) && sm.sm.objects.length > 0) {
          remaining.push('SHAPES_MANAGER_OBJECTS_NOT_EMPTY');
        }
      }
    } catch (e) {
      recordResetError(errors, 'VERIFY_STATE_MANAGER_FAILED', e);
      remaining.push('VERIFY_STATE_MANAGER_FAILED');
    }
    try {
      if (Array.isArray(window.pages) && window.pages.length > 0) remaining.push('WINDOW_PAGES_NOT_EMPTY');
      if (typeof window.currentPageIndex === 'number' && window.currentPageIndex !== 0) remaining.push('WINDOW_PAGE_INDEX_NOT_ZERO');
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
          if (Array.isArray(sm.objects)) sm.objects = [];
          if (Array.isArray(sm.pdfSlides)) sm.pdfSlides = [];
          if (typeof sm.currentSlideIndex === 'number') sm.currentSlideIndex = 0;
          if (Array.isArray(sm.undoStack)) sm.undoStack = [];
          if (Array.isArray(sm.redoStack)) sm.redoStack = [];
          if (Array.isArray(sm.history)) sm.history = [];
          if (typeof sm.selectedObject !== 'undefined') sm.selectedObject = null;
          if (sm.sm && typeof sm.sm === 'object' && Array.isArray(sm.sm.objects)) {
            sm.sm.objects = [];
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
      if (Array.isArray(window.pages)) {
        window.pages = [];
      }
      if (typeof window.currentPageIndex === 'number') {
        window.currentPageIndex = 0;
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

  function scheduleRestoreRetry(parsed, rawJson, attempts, requestId, targetBoardId) {
    var nextAttempt = (attempts || 0) + 1;
    if (requestId && activeLoadRequestId && requestId !== activeLoadRequestId) {
      return;
    }
    if (nextAttempt > 5) {
      clearRestoreTimers();
      notifyHostLoadAck(requestId, targetBoardId, false, 'LOAD_FAILED');
      return;
    }
    pendingSnapshotToRestore = {
      parsed: parsed,
      rawStr: rawJson,
      attempts: nextAttempt,
      requestId: requestId || '',
      boardId: targetBoardId != null ? String(targetBoardId) : state.boardId
    };
    setTimeout(function () {
      if (!pendingSnapshotToRestore) return;
      if (pendingSnapshotToRestore.requestId && activeLoadRequestId &&
          pendingSnapshotToRestore.requestId !== activeLoadRequestId) {
        return;
      }
      try {
        var cur = pendingSnapshotToRestore;
        applyRestoreNow(cur.parsed, cur.rawStr, cur.attempts, cur.requestId, cur.boardId);
      } catch (_) {
        notifyHostLoadAck(requestId, targetBoardId, false, 'LOAD_EXCEPTION');
      }
    }, 350 * nextAttempt);
  }

  function applyRestoreNow(parsed, rawJson, attempts, requestId, targetBoardId) {
    if (requestId && activeLoadRequestId && requestId !== activeLoadRequestId) {
      return false;
    }
    if (window.stateManager && typeof window.stateManager.loadProjectState === 'function') {
      var result = window.stateManager.loadProjectState(typeof rawJson === 'string' ? rawJson : parsed);
      if (result && typeof result.then === 'function') {
        result.then(function () {
          if (requestId && activeLoadRequestId && requestId !== activeLoadRequestId) return;
          state.dirty = false;
          clearRestoreTimers();
          notifyHostLoadAck(requestId, targetBoardId, true, '');
          document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', {
            detail: { ok: true, requestId: requestId || '', boardId: targetBoardId || state.boardId }
          }));
        }).catch(function (err) {
          if (requestId && activeLoadRequestId && requestId !== activeLoadRequestId) return;
          state.dirty = true;
          if (typeof console !== 'undefined' && console.warn) {
            console.warn('TanBoard loadProjectState failed:', err);
          }
          scheduleRestoreRetry(parsed, rawJson, attempts || 0, requestId, targetBoardId);
        });
        return true;
      }
      state.dirty = false;
      clearRestoreTimers();
      notifyHostLoadAck(requestId, targetBoardId, true, '');
      document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', {
        detail: { ok: true, requestId: requestId || '', boardId: targetBoardId || state.boardId }
      }));
      return true;
    }
    if (window.stateManager && typeof window.stateManager.deserialize === 'function') {
      window.stateManager.deserialize(parsed);
      state.dirty = false;
      clearRestoreTimers();
      notifyHostLoadAck(requestId, targetBoardId, true, '');
      document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', {
        detail: { ok: true, requestId: requestId || '', boardId: targetBoardId || state.boardId }
      }));
      return true;
    }
    if (window.stateManager && (Array.isArray(parsed.objects) || Array.isArray(parsed.pdfSlides))) {
      if (Array.isArray(parsed.objects)) window.stateManager.objects = parsed.objects.slice();
      if (Array.isArray(parsed.pdfSlides)) window.stateManager.pdfSlides = parsed.pdfSlides.slice();
      if (typeof parsed.currentSlideIndex === 'number') window.stateManager.currentSlideIndex = parsed.currentSlideIndex;
      try {
        if (window.canvasManager && typeof window.canvasManager.render === 'function') {
          window.canvasManager.render();
        }
      } catch (_) {}
      state.dirty = false;
      clearRestoreTimers();
      notifyHostLoadAck(requestId, targetBoardId, true, '');
      document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', {
        detail: { ok: true, requestId: requestId || '', boardId: targetBoardId || state.boardId }
      }));
      return true;
    }
    if (Array.isArray(parsed.pages) && Array.isArray(window.pages)) {
      window.pages = parsed.pages.slice();
      if (typeof parsed.currentPageIndex === 'number') window.currentPageIndex = parsed.currentPageIndex;
      try {
        if (window.canvasManager && typeof window.canvasManager.render === 'function') {
          window.canvasManager.render();
        }
      } catch (_) {}
      state.dirty = false;
      clearRestoreTimers();
      notifyHostLoadAck(requestId, targetBoardId, true, '');
      document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', {
        detail: { ok: true, requestId: requestId || '', boardId: targetBoardId || state.boardId }
      }));
      return true;
    }
    if (parsed.storageKey && typeof parsed.raw === 'string') {
      localStorage.setItem(parsed.storageKey, parsed.raw);
      state.dirty = false;
      clearRestoreTimers();
      notifyHostLoadAck(requestId, targetBoardId, true, '');
      document.dispatchEvent(new CustomEvent('tanboard:snapshot-loaded', { detail: parsed }));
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

    if (snapshotJson === undefined || snapshotJson === null) {
      clearRestoreTimers();
      notifyHostLoadAck(reqId, bId, false, 'EMPTY_SNAPSHOT');
      return false;
    }

    var rawStr = '';
    var parsed = null;
    if (typeof snapshotJson === 'string') {
      var trimmed = snapshotJson.trim();
      if (!trimmed) {
        clearRestoreTimers();
        notifyHostLoadAck(reqId, bId, false, 'EMPTY_SNAPSHOT');
        return false;
      }
      if (trimmed === 'null') {
        clearRestoreTimers();
        notifyHostLoadAck(reqId, bId, false, 'NULL_SNAPSHOT');
        return false;
      }
      rawStr = snapshotJson;
      try {
        parsed = JSON.parse(trimmed);
      } catch (_) {
        clearRestoreTimers();
        notifyHostLoadAck(reqId, bId, false, 'INVALID_JSON');
        return false;
      }
    } else {
      parsed = snapshotJson;
      try {
        rawStr = JSON.stringify(parsed);
      } catch (_) {
        clearRestoreTimers();
        notifyHostLoadAck(reqId, bId, false, 'INVALID_JSON');
        return false;
      }
    }

    var validation = validateSnapshotObject(parsed);
    if (!validation.ok) {
      clearRestoreTimers();
      notifyHostLoadAck(reqId, bId, false, validation.error || 'INVALID_STRUCTURE');
      return false;
    }

    // Explicit empty snapshot `{}` MUST perform a real verified board reset (never a no-op).
    if (Object.keys(parsed).length === 0) {
      var emptyResetRes = resetBoardState({ requestId: reqId });
      if (!emptyResetRes.ok) {
        notifyHostLoadAck(reqId, bId, false, emptyResetRes.error || 'RESET_FAILED');
        return false;
      }
      notifyHostLoadAck(reqId, bId, true, '');
      return true;
    }

    // Always wipe previous board state BEFORE loading the new board so no objects leak across boards.
    var preLoadResetRes = resetBoardState({ requestId: reqId });
    if (!preLoadResetRes.ok) {
      notifyHostLoadAck(reqId, bId, false, preLoadResetRes.error || 'RESET_FAILED');
      return false;
    }

    try {
      if (applyRestoreNow(parsed, rawStr, 0, reqId, bId)) {
        return true;
      }
      // StateManager may not be constructed yet while main.js finishes boot: retry briefly.
      pendingSnapshotToRestore = { parsed: parsed, rawStr: rawStr, attempts: 0, requestId: reqId, boardId: bId };
      if (!restoreRetryTimer) {
        restoreRetryTimer = setInterval(function () {
          if (!pendingSnapshotToRestore) {
            clearRestoreTimers();
            return;
          }
          var cur = pendingSnapshotToRestore;
          if (cur.requestId && activeLoadRequestId && cur.requestId !== activeLoadRequestId) {
            clearRestoreTimers();
            return;
          }
          cur.attempts++;
          try {
            if (applyRestoreNow(cur.parsed, cur.rawStr, cur.attempts, cur.requestId, cur.boardId)) {
              clearRestoreTimers();
              return;
            }
          } catch (_) {}
          if (cur.attempts >= 25) {
            var failedReqId = cur.requestId;
            var failedBoardId = cur.boardId;
            clearRestoreTimers();
            notifyHostLoadAck(failedReqId, failedBoardId, false, 'LOAD_TIMEOUT');
          }
        }, 200);
      }
      return true;
    } catch (_) {
      clearRestoreTimers();
      notifyHostLoadAck(reqId, bId, false, 'LOAD_EXCEPTION');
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
    if (detail.boardId != null) state.boardId = bId;
    if (reqId) activeLoadRequestId = reqId;
    var resetRes = resetBoardState({ requestId: reqId });
    notifyHostLoadAck(reqId, bId, resetRes.ok, resetRes.ok ? '' : (resetRes.error || 'RESET_FAILED'));
  });
  document.addEventListener('tanboard:load-board', function (e) {
    var detail = e.detail || {};
    var reqId = detail.requestId ? String(detail.requestId) : '';
    var bId = detail.boardId != null ? String(detail.boardId) : state.boardId;
    if (detail.boardId != null) state.boardId = bId;
    if (detail.reset === true) {
      if (reqId) activeLoadRequestId = reqId;
      var resetRes = resetBoardState({ requestId: reqId });
      notifyHostLoadAck(reqId, bId, resetRes.ok, resetRes.ok ? '' : (resetRes.error || 'RESET_FAILED'));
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
