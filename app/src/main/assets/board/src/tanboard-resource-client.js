(async function () {
  'use strict';
  try {
    const config = await fetch('src/tanboard-resource-config.json', { cache: 'no-store' }).then(function (r) {
      if (!r.ok) throw new Error('config');
      return r.json();
    });
    const bridge = window.TanBoardHost;
    let manifest = null;

    if (bridge && typeof bridge.getCachedResourceManifest === 'function') {
      try {
        manifest = JSON.parse(bridge.getCachedResourceManifest() || 'null');
      } catch (_) {}
    }

    // Never block offline startup if no cached manifest is available yet.
    if (!manifest && navigator.onLine !== false) {
      try {
        const fetchedRaw = await fetch(config.manifestUrl, { cache: 'no-store' }).then(function (r) {
          if (!r.ok) throw new Error('manifest');
          return r.text();
        });
        const cleanRaw = fetchedRaw.replace(/^\uFEFF/, '');
        manifest = JSON.parse(cleanRaw);
        if (bridge && typeof bridge.acceptResourceManifest === 'function') {
          try { bridge.acceptResourceManifest(cleanRaw); } catch (_) {}
        }
      } catch (_) {
        manifest = null;
      }
    }

    window.TanBoardResourceClient = {
      config: config,
      manifest: manifest,
      resolve: function (path) {
        const clean = String(path || '').replace(/\\/g, '/').replace(/^\/+/, '');
        if (!clean || clean.split('/').some(function (part) { return !part || part === '.' || part === '..'; })) {
          throw new Error('invalid resource path');
        }
        return bridge && typeof bridge.getResourceUrl === 'function'
          ? (bridge.getResourceUrl(clean) || clean)
          : clean;
      },
      requestSync: function (options) {
        if (!bridge || typeof bridge.requestResourcePack !== 'function') return null;
        const version = (manifest && manifest.version) || config.version;
        const payload = Object.assign({
          packId: config.packId,
          version: version,
          networkPolicy: config.defaultNetworkPolicy,
          cellularRequiresExplicitConsent: true,
          verify: 'SHA-256',
          atomicInstall: true,
          retainPreviousVersion: true
        }, options || {});
        return bridge.requestResourcePack(config.manifestUrl, JSON.stringify(payload));
      }
    };

    if (manifest && manifest.packId === config.packId && Array.isArray(manifest.files)) {
      document.dispatchEvent(new CustomEvent('tanboard:resources-ready', {
        detail: { version: manifest.version, fileCount: manifest.files.length }
      }));
    } else {
      document.dispatchEvent(new CustomEvent('tanboard:resources-pending', {
        detail: { offline: navigator.onLine === false }
      }));
    }
  } catch (error) {
    document.dispatchEvent(new CustomEvent('tanboard:resource-client-error', {
      detail: { message: String(error) }
    }));
  }
}());
