/* Service worker do Netcine: guarda a interface para abrir offline e mantém
 * capas em cache. Os vídeos baixados ficam no IndexedDB, não aqui. */
const VERSION = 'netcine-shell-v4'
const IMG_CACHE = 'netcine-img-v1'
const IMG_CACHE_MAX = 300
const SHELL = [
  './',
  './index.html',
  './manifest.webmanifest',
  './favicon.ico',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './icons/apple-touch-icon.png',
]

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(VERSION).then((cache) => cache.addAll(SHELL).catch(() => {})),
  )
  self.skipWaiting()
})

// Mantém o cache de capas limitado: descarta as entradas mais antigas.
function trimImageCache(cache) {
  cache.keys().then((keys) => {
    if (keys.length <= IMG_CACHE_MAX) return
    const excess = keys.slice(0, keys.length - IMG_CACHE_MAX)
    return Promise.all(excess.map((k) => cache.delete(k)))
  }).catch(() => {})
}

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((keys) => Promise.all(
      keys.filter((k) => k !== VERSION && k !== IMG_CACHE).map((k) => caches.delete(k)),
    )).then(() => self.clients.claim()),
  )
})

self.addEventListener('fetch', (event) => {
  const req = event.request
  if (req.method !== 'GET') return
  // Faixas de vídeo/áudio passam direto para o player.
  if (req.headers.has('range')) return
  const url = new URL(req.url)
  const sameOrigin = url.origin === self.location.origin

  if (sameOrigin) {
    if (req.mode === 'navigate') {
      // Abre sempre a interface guardada quando estiver offline.
      event.respondWith(
        fetch(req).then((res) => {
          if (res && res.ok) {
            const copy = res.clone()
            caches.open(VERSION).then((c) => c.put('./index.html', copy)).catch(() => {})
          }
          return res
        }).catch(() => caches.match('./index.html').then((r) => r || caches.match('./')).then((r) => r || Response.error())),
      )
      return
    }
    // Arquivos do próprio site (JS, CSS, ícones): cache primeiro, rede depois.
    event.respondWith(
      caches.match(req).then((cached) => {
        if (cached) return cached
        return fetch(req).then((res) => {
          if (res && res.ok) {
            const copy = res.clone()
            caches.open(VERSION).then((c) => c.put(req, copy)).catch(() => {})
          }
          return res
        }).catch(() => Response.error())
      }),
    )
    return
  }

  // Capas e imagens de terceiros: cache primeiro para rolar mais rápido e funcionar offline.
  if (req.destination === 'image') {
    event.respondWith(
      caches.match(req).then((cached) => {
        if (cached) return cached
        return fetch(req).then((res) => {
          if (res && (res.ok || res.type === 'opaque')) {
            const copy = res.clone()
            caches.open(IMG_CACHE).then((c) => c.put(req, copy).then(() => trimImageCache(c))).catch(() => {})
          }
          return res
        }).catch(() => cached || Response.error())
      }),
    )
  }
})
