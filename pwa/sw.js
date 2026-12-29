// App-shell service worker for the PRIVORA PWA. Relay API calls are never cached.

const CACHE_NAME = 'privora-shell-v32';
const SHELL_FILES = [
  './',
  './index.html',
  './app.js',
  './crypto.js',
  './engine.js',
  './relay.js',
  './signal.js',
  './storage.js',
  './styles.css',
  './manifest.webmanifest',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './icons/icon-maskable-512.png',
  './vendor/signal_wasm.js',
  './vendor/signal_wasm_bg.wasm',
  './vendor/ed25519.js',
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches
      .open(CACHE_NAME)
      .then((cache) => cache.addAll(SHELL_FILES.map((file) => new Request(file, { cache: 'reload' }))))
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((key) => key !== CACHE_NAME).map((key) => caches.delete(key))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  // Relay API traffic must always reach the network.
  if (url.pathname.startsWith('/queues') || url.pathname.startsWith('/gifs/')) return;
  // The manifest must never come from a stale cache.
  if (url.pathname.endsWith('.webmanifest')) return;

  if (request.mode === 'navigate') {
    event.respondWith(
      caches.match('./index.html').then((cached) => cached || fetch(request)),
    );
    return;
  }

  event.respondWith(
    caches.match(request, { ignoreSearch: true }).then((cached) => {
      if (cached) return cached;
      return fetch(request).then((response) => {
        if (response.ok) {
          const copy = response.clone();
          caches.open(CACHE_NAME).then((cache) => cache.put(request, copy)).catch(() => {});
        }
        return response;
      });
    }),
  );
});
