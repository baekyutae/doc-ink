// doc-ink 서비스 워커: 오프라인 사용(앱 파일 캐시)과 다른 앱의 "공유"로 받은 파일 처리
const CACHE = 'doc-ink-app-v1';
const SHARE = 'doc-ink-share';

self.addEventListener('install', (e) => {
  e.waitUntil(caches.open(CACHE).then((c) => c.addAll(['./', './manifest.webmanifest', './icon-192.png'])).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (e) => {
  e.waitUntil(
    caches.keys().then((keys) => Promise.all(keys.filter((k) => k !== CACHE && k !== SHARE).map((k) => caches.delete(k)))).then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (e) => {
  const req = e.request;
  const url = new URL(req.url);

  // 공유로 받은 파일: 잠시 보관한 뒤 앱을 ?shared 로 연다
  if (req.method === 'POST' && url.origin === location.origin && url.pathname.endsWith('/share')) {
    e.respondWith(
      (async () => {
        const form = await req.formData();
        const cache = await caches.open(SHARE);
        let i = 0;
        for (const f of form.getAll('file')) {
          if (!(f instanceof File)) continue;
          await cache.put(`./__shared/${Date.now()}-${i++}`, new Response(f, { headers: { 'x-name': encodeURIComponent(f.name) } }));
        }
        return Response.redirect('./?shared=1', 303);
      })()
    );
    return;
  }
  if (req.method !== 'GET') return;

  // 앱 화면(HTML)은 새 버전을 먼저 시도하고, 오프라인이면 저장해 둔 것
  if (req.mode === 'navigate') {
    e.respondWith(
      fetch(req)
        .then((res) => {
          const copy = res.clone();
          caches.open(CACHE).then((c) => c.put('./', copy));
          return res;
        })
        .catch(() => caches.match('./'))
    );
    return;
  }

  // 같은 주소의 파일(이름에 해시가 붙은 js, wasm 등)과 글꼴: 캐시 우선
  const fonts = url.hostname === 'fonts.googleapis.com' || url.hostname === 'fonts.gstatic.com';
  if (url.origin === location.origin || fonts) {
    e.respondWith(
      caches.match(req).then(
        (hit) =>
          hit ||
          fetch(req).then((res) => {
            if (res.ok || res.type === 'opaque') {
              const copy = res.clone();
              caches.open(CACHE).then((c) => c.put(req, copy));
            }
            return res;
          })
      )
    );
  }
});
