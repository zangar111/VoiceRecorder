// Service worker: приложение открывается без интернета, скачанные модели Vosk берутся из кэша.
// При изменении файлов приложения увеличьте VERSION — тогда браузер обновит кэш.

const VERSION = 'v2';
const SHELL = 'vr-shell-' + VERSION;
const MODELS = 'vr-models';

const ASSETS = [
  './',
  'index.html',
  'css/style.css',
  'js/app.js',
  'js/prefs.js',
  'js/db.js',
  'js/recorder.js',
  'js/asr.js',
  'js/summary.js',
  'js/words.js',
  'js/ui.js',
  'vendor/vosk.js',
  'manifest.webmanifest',
  'icons/icon-192.png',
  'icons/icon-512.png',
  'icons/apple-touch-icon.png',
];

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(SHELL).then((c) => c.addAll(ASSETS)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(keys
        .filter((k) => k.startsWith('vr-shell-') && k !== SHELL)
        .map((k) => caches.delete(k))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;   // DeepSeek и прочее — мимо кэша

  // Модели: только из кэша, куда их кладёт экран настроек; иначе — сеть
  if (url.pathname.includes('/models/')) {
    event.respondWith(
      caches.open(MODELS).then((c) => c.match(req.url)).then((hit) => hit || fetch(req)),
    );
    return;
  }

  // Локальный ключ и серверный прокси не кэшируем
  if (url.pathname.endsWith('/config.local.js') || url.pathname.includes('/api/')) return;

  // Файлы приложения: сразу из кэша, а в фоне обновляем (stale-while-revalidate)
  event.respondWith(
    caches.open(SHELL).then(async (cache) => {
      const cached = await cache.match(req, { ignoreSearch: true });
      const network = fetch(req).then((resp) => {
        if (resp && resp.ok) cache.put(req, resp.clone());
        return resp;
      }).catch(() => null);
      if (cached) { event.waitUntil(network); return cached; }
      const resp = await network;
      if (resp) return resp;
      if (req.mode === 'navigate') return cache.match('index.html');
      return Response.error();
    }),
  );
});
