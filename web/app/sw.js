/* ZX-SMS: работа без интернета. Сначала сеть (чтобы обновления с покрова.рф приходили сразу), без сети — кэш. */
var CACHE = 'zxsms-app-v3.10';
var FILES = ['index.html', 'zxcodec.js', 'zxmath.js', 'codec2.js', 'codec2.wasm', 'corpus.txt', 'corpus_en.txt', 'dict_ru.txt', 'formulas.txt', 'zx.ttf', 'manifest.webmanifest', 'icon-180.png', 'icon-192.png', 'icon-512.png',
  'snd/zx_click.wav', 'snd/zx_send.wav', 'snd/zx_recv.wav', 'snd/zx_error.wav', 'snd/b_zx.wav',
  'snd/n_zx.wav', 'snd/n_lcd.wav', 'snd/n_pip.wav', 'snd/n_mod.wav', 'snd/n_tg.wav'];
self.addEventListener('install', function (e) {
  e.waitUntil(caches.open(CACHE).then(function (c) { return c.addAll(FILES); }).then(function () { return self.skipWaiting(); }));
});
self.addEventListener('activate', function (e) {
  e.waitUntil(caches.keys().then(function (keys) {
    return Promise.all(keys.filter(function (k) { return k !== CACHE; }).map(function (k) { return caches.delete(k); }));
  }).then(function () { return self.clients.claim(); }));
});
self.addEventListener('fetch', function (e) {
  if (e.request.method !== 'GET') return;
  var url = new URL(e.request.url);
  if (url.origin !== location.origin) return;
  e.respondWith(fetch(e.request).then(function (r) {
    if (r.ok && url.pathname.indexOf('version.json') < 0) {
      var copy = r.clone();
      caches.open(CACHE).then(function (c) { c.put(e.request, copy); });
    }
    return r;
  }).catch(function () {
    return caches.match(e.request, { ignoreSearch: true }).then(function (r) { return r || caches.match('index.html'); });
  }));
});
self.addEventListener('message', function (e) {
  if (e.data === 'update') caches.delete(CACHE);
});
