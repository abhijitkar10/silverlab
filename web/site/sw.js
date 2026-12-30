// Keeps a copy of the site, so it works without internet. The newest version always wins when there is a connection.
const ALL = ['./', 'style.css', 'app.js', 'exif.js', 'worker.js', 'jpeg.js', 'engine.wasm', 'films.jpg', 'icon-192.png', 'manifest.webmanifest', 'licences.txt']
oninstall = e => e.waitUntil(caches.open('site').then(c => c.addAll(ALL)).then(() => skipWaiting()))
onactivate = e => e.waitUntil(clients.claim())
onfetch = e => {
  if (e.request.method !== 'GET' || new URL(e.request.url).origin !== location.origin) return
  e.respondWith(fetch(e.request, { cache: 'no-cache' }).then(r => { if (r.ok) { const copy = r.clone(); e.waitUntil(caches.open('site').then(c => c.put(e.request, copy))) } return r }, () => caches.match(e.request, { ignoreSearch: true }).then(r => r ?? Response.error())))
}
