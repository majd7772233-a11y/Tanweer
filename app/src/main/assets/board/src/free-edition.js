/* TanBoard — integrated edition inside Tanweer.
 * Removes legacy standalone subscription/login overlays and exposes every
 * built-in educational tool without paywalls or AI services.
 */
(function () {
  'use strict';
  var alwaysPro = function () { return true; };
  var ignoreUpgrade = function () { return false; };

  function pinGlobal(name, value) {
    try {
      Object.defineProperty(window, name, {
        configurable: false,
        enumerable: true,
        get: function () { return value; },
        set: function () { /* Legacy plan state disabled in Tanweer edition. */ }
      });
    } catch (error) {
      try { window[name] = value; } catch (_) {}
    }
  }

  pinGlobal('isProUser', alwaysPro);
  pinGlobal('openProUpgradeModal', ignoreUpgrade);
  window.isPro = true;
  window.__tanBoardIntegrated = true;

  var removalSelectors = [
    '#login-overlay',
    '#btn-top-subscribe',
    '#btn-choose-pro',
    '#card-choose-pro',
    '#auth-view-plans',
    '#auth-view-already',
    '#box-subscribe-google',
    '#box-subscribe-desktop',
    '#btn-subscribe-google',
    '#btn-activate-submit',
    '#about-subscription-info',
    '.sapah-auth-overlay',
    '.sapah-plans-grid',
    '.sapah-plan-card',
    '.pro-crown-tag',
    '.crown-mini',
    '.pro-badge',
    '.pro-tag',
    '.pro-tag-crown',
    '.pro-crown-icon',
    '.cartoon-card-pro-crown'
  ].join(',');

  function removeLegacyUi(root) {
    if (!root || root.nodeType !== 1) return;
    if (root.matches && root.matches(removalSelectors)) {
      root.remove();
      return;
    }
    if (root.querySelectorAll) {
      root.querySelectorAll(removalSelectors).forEach(function (element) {
        element.remove();
      });
    }
  }

  function activateIntegratedEdition() {
    document.documentElement.classList.add('free-edition', 'tanboard-integrated');
    if (document.body) {
      removeLegacyUi(document.body);
      var observer = new MutationObserver(function (mutations) {
        mutations.forEach(function (mutation) {
          mutation.addedNodes.forEach(removeLegacyUi);
        });
      });
      observer.observe(document.body, { childList: true, subtree: true });
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', activateIntegratedEdition, { once: true });
  } else {
    activateIntegratedEdition();
  }
})();
