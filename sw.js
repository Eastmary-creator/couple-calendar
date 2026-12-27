// 커플 달력 v1.2.12 — Service Worker
// 항상 최신 HTML/manifest/sync.js를 받아 오도록 캐시를 우회합니다(no-store).
// 오프라인에서도 설치는 되지만, 내용은 네트워크에서 최신본을 가져옵니다.
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));
self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method === 'GET' && req.url.startsWith(self.location.origin)) {
    event.respondWith(
      fetch(req, { cache: 'no-store' }).catch(() => fetch(req))
    );
    return;
  }
  event.respondWith(fetch(req));
});
