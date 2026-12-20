const CACHE_NAME = 'tanboard-offline-v1';
const CORE_ASSETS = [
  './', './index.html', './styles.css', './manifest.json',
  './assets/pdf.min.js', './assets/pdf.worker.min.js',
  './src/free-edition.js', './src/gifler.min.js',
  './src/jspdf.umd.min.js', './src/state-manager.js', './src/laser-pointer.js',
  './src/math-tools.js', './src/encouragement-games.js', './src/shapes-manager.js',
  './src/canvas-manager.js', './src/water-gun.js', './src/super-laser.js',
  './src/trace-logger.js', './src/tanboard-bridge-adapter.js',
  './src/tanboard-resource-client.js', './src/main.js'
];

self.addEventListener('message', (event) => {
  if (event.data && event.data.type === 'SKIP_WAITING') self.skipWaiting();
});

self.addEventListener('install', (event) => {
  event.waitUntil((async () => {
    const cache = await caches.open(CACHE_NAME);
    await Promise.all(CORE_ASSETS.map(async (assetPath) => {
      const url = new URL(assetPath, self.registration.scope);
      try {
        const response = await fetch(url.toString(), { cache: 'reload' });
        if (response && response.ok && response.type === 'basic') {
          await cache.put(url.toString(), response);
        }
      } catch (error) {
        console.warn('[TanBoard SW] Could not pre-cache:', url.pathname, error);
      }
    }));
    await self.skipWaiting();
  })());
});

self.addEventListener('activate', (event) => {
  event.waitUntil((async () => {
    const keys = await caches.keys();
    await Promise.all(keys.map((key) =>
      ((key.startsWith('morningboard-') || key.startsWith('tanboard-')) && key !== CACHE_NAME)
        ? caches.delete(key)
        : Promise.resolve()
    ));
    await self.clients.claim();
  })());
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  event.respondWith((async () => {
    const cached = await caches.match(request);
    if (cached) return cached;
    try {
      const network = await fetch(request);
      if (network && network.ok && network.type === 'basic') {
        const cache = await caches.open(CACHE_NAME);
        cache.put(request, network.clone());
      }
      return network;
    } catch {
      return cached || Response.error();
    }
  })());
});
