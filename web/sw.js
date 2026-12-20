/* مُعِدّ الدروس: يخلي البرنامج يشتغل بدون إنترنت بعد أول فتح، ويجيب النسخة الجديدة كل ما يكون أكو إنترنت */
const CACHE = 'mo3id-web-v2';
const FILES = ['./', './index.html', './manifest.webmanifest', './icon-192.png', './icon-512.png', './icon-maskable-512.png'];

self.addEventListener('install', e => {
  self.skipWaiting();
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES.map(f => new Request(f, { cache: 'reload' })))));
});
self.addEventListener('activate', e => e.waitUntil(
  caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))).then(() => self.clients.claim())
));

self.addEventListener('fetch', e => {
  const req = e.request, url = new URL(req.url);
  if (req.method !== 'GET' || url.origin !== location.origin) return;
  const nav = req.mode === 'navigate';
  const key = nav ? './index.html' : req;
  // صفحة البرنامج: من الإنترنت أولاً (حتى التحديث يوصل فوراً)، وإذا ماكو إنترنت من النسخة المحفوظة
  // ملاحظة: طلب التنقّل ما ينعاد بخيارات، فنجيب الصفحة بعنوانها
  const get = () => fetch(nav ? new URL('./index.html', self.registration.scope).href : req.url, { cache: 'no-cache' });
  e.respondWith(caches.open(CACHE).then(async c => {
    const hit = await c.match(key, { ignoreSearch: true });
    if (nav) {
      try {
        const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 6000);
        const res = await fetch(new URL('./index.html', self.registration.scope).href, { cache: 'no-cache', signal: ctl.signal });
        clearTimeout(t);
        if (res.ok) { await c.put(key, res.clone()); return res; }
      } catch (_) {}
      return hit || get();
    }
    const fresh = get().then(async res => { if (res.ok) await c.put(key, res.clone()); return res; }).catch(() => hit);
    return hit || fresh;
  }));
});
