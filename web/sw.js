/* مُعِدّ الدروس: يخلي البرنامج يشتغل بدون إنترنت بعد أول فتح، ويحدّثه بهدوء بالخلفية */
const CACHE = 'mo3id-web';
const FILES = ['./', './index.html', './manifest.webmanifest', './icon-192.png', './icon-512.png', './icon-maskable-512.png'];

self.addEventListener('install', e => {
  self.skipWaiting();
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES)));
});
self.addEventListener('activate', e => e.waitUntil(self.clients.claim()));

self.addEventListener('fetch', e => {
  const req = e.request, url = new URL(req.url);
  if (req.method !== 'GET' || url.origin !== location.origin) return;
  const key = req.mode === 'navigate' ? './index.html' : req;
  e.respondWith(caches.open(CACHE).then(async c => {
    const hit = await c.match(key, { ignoreSearch: true });
    // من النسخة المحفوظة فوراً، وبنفس الوقت نجيب الجديدة للمرة الجاية
    const fresh = fetch(req, { cache: 'no-cache' }).then(async res => {
      if (res.ok) {
        const old = hit ? hit.headers.get('etag') || hit.headers.get('last-modified') : null;
        const neu = res.headers.get('etag') || res.headers.get('last-modified');
        await c.put(key, res.clone());
        if (hit && req.mode === 'navigate' && old && neu && old !== neu) {
          (await self.clients.matchAll()).forEach(cl => cl.postMessage({ type: 'mo3id-updated' }));
        }
      }
      return res;
    }).catch(() => hit);
    return hit || fresh;
  }));
});
