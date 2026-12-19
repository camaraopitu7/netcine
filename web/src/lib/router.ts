import { useSyncExternalStore } from 'react'

/**
 * Roteador por hash (#/...): funciona em qualquer hospedagem estática, em
 * subpastas (GitHub Pages) e no modo offline do PWA sem regras de servidor.
 */

export interface Route {
  hash: string
  path: string
  parts: string[]
  params: URLSearchParams
}

export function parseHash(hash: string): Route {
  const clean = hash.replace(/^#/, '') || '/'
  const qi = clean.indexOf('?')
  const path = (qi >= 0 ? clean.slice(0, qi) : clean) || '/'
  const params = new URLSearchParams(qi >= 0 ? clean.slice(qi + 1) : '')
  const parts = path.split('/').filter(Boolean).map((p) => {
    try {
      return decodeURIComponent(p)
    } catch {
      return p
    }
  })
  return { hash: clean, path, parts, params }
}

function subscribe(cb: () => void): () => void {
  window.addEventListener('hashchange', cb)
  window.addEventListener('popstate', cb)
  return () => {
    window.removeEventListener('hashchange', cb)
    window.removeEventListener('popstate', cb)
  }
}

let cachedRaw = ''
let cachedRoute: Route = parseHash('')

function snapshot(): Route {
  const raw = window.location.hash || '#/'
  if (raw !== cachedRaw) {
    cachedRaw = raw
    cachedRoute = parseHash(raw)
  }
  return cachedRoute
}

export function useRoute(): Route {
  return useSyncExternalStore(subscribe, snapshot, () => parseHash(''))
}

function toHash(to: string): string {
  if (to.startsWith('#')) return to
  return `#${to.startsWith('/') ? to : `/${to}`}`
}

/** Navega para uma rota interna (empilha no histórico). */
export function navigate(to: string, opts: { replace?: boolean } = {}): void {
  const target = toHash(to)
  if (window.location.hash === target) return
  if (opts.replace) {
    const url = `${window.location.pathname}${window.location.search}${target}`
    window.history.replaceState(null, '', url)
    window.dispatchEvent(new HashChangeEvent('hashchange'))
  } else {
    window.location.hash = target
  }
}

export function goBack(fallback = '/'): void {
  if (window.history.length > 1) window.history.back()
  else navigate(fallback)
}

export function detailsUrl(type: string, id: string): string {
  return `/t/${encodeURIComponent(type)}/${encodeURIComponent(id)}`
}

export function playerUrl(type: string, id: string, videoId?: string | null, extra?: Record<string, string>): string {
  const p = new URLSearchParams()
  if (videoId) p.set('v', videoId)
  if (extra) for (const [k, v] of Object.entries(extra)) p.set(k, v)
  const q = p.toString()
  return `/assistir/${encodeURIComponent(type)}/${encodeURIComponent(id)}${q ? `?${q}` : ''}`
}

export function searchUrl(q: string): string {
  return `/buscar${q.trim() ? `?q=${encodeURIComponent(q.trim())}` : ''}`
}
