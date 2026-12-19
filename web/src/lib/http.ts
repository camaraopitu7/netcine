// Camada HTTP: tempo limite de verdade, nova tentativa e proxy opcional.
// Muitos add-ons e fontes já liberam CORS; quando não liberam, o proxy
// configurado em Ajustes (ou os proxies públicos de reserva) entra em ação.

let mediaProxy = ''

/** Atualiza o proxy de mídia (chamado pelo estado ao carregar/mudar Ajustes). */
export function setMediaProxy(url: string): void {
  mediaProxy = (url || '').trim()
}

export function getMediaProxy(): string {
  return mediaProxy
}

/** Passa uma URL pelo proxy configurado, se houver. */
export function proxied(url: string, proxy = mediaProxy): string {
  const p = (proxy || '').trim()
  if (!p) return url
  if (p.includes('{url}')) return p.replace('{url}', encodeURIComponent(url))
  if (p.includes('{raw}')) return p.replace('{raw}', url)
  if (p.endsWith('=')) return p + encodeURIComponent(url)
  if (p.endsWith('/')) return p + url
  return `${p}${p.includes('?') ? '&' : '?'}url=${encodeURIComponent(url)}`
}

/** Proxies públicos de reserva: só entram quando o pedido direto falha por CORS/rede. */
const PUBLIC_PROXIES = [
  'https://api.allorigins.win/raw?url={url}',
  'https://api.codetabs.com/v1/proxy/?quest={url}',
]

export class HttpError extends Error {
  status: number
  url: string
  constructor(status: number, url: string, message?: string) {
    super(message || `HTTP ${status}`)
    this.name = 'HttpError'
    this.status = status
    this.url = url
  }
}

export interface FetchOpts {
  timeoutMs?: number
  signal?: AbortSignal
  method?: string
  body?: BodyInit | null
  headers?: Record<string, string>
  /** Tentativas em falha de rede (não repete 4xx/5xx). */
  retries?: number
  /** Não usa proxy nenhum (ex.: chamada que já vai para o proxy). */
  direct?: boolean
}

export class TimeoutError extends Error {
  constructor(ms: number) {
    super(`Tempo esgotado (${Math.round(ms / 100) / 10}s)`)
    this.name = 'TimeoutError'
  }
}

function linkAbort(ctrl: AbortController, outer?: AbortSignal): () => void {
  if (!outer) return () => {}
  if (outer.aborted) {
    ctrl.abort()
    return () => {}
  }
  const fn = () => ctrl.abort()
  outer.addEventListener('abort', fn, { once: true })
  return () => outer.removeEventListener('abort', fn)
}

async function rawFetch(url: string, opts: FetchOpts, timeoutMs: number): Promise<Response> {
  const ctrl = new AbortController()
  const unlink = linkAbort(ctrl, opts.signal)
  let timedOut = false
  const timer = setTimeout(() => {
    timedOut = true
    ctrl.abort()
  }, timeoutMs)
  try {
    const res = await fetch(url, {
      method: opts.method || 'GET',
      body: opts.body ?? undefined,
      headers: opts.headers,
      signal: ctrl.signal,
      mode: 'cors',
      credentials: 'omit',
      cache: 'no-store',
      redirect: 'follow',
      referrerPolicy: 'no-referrer',
    })
    return res
  } catch (e) {
    if (opts.signal?.aborted) throw e
    if (timedOut) throw new TimeoutError(timeoutMs)
    throw e
  } finally {
    clearTimeout(timer)
    unlink()
  }
}

async function fetchDirect(url: string, opts: FetchOpts): Promise<Response> {
  const timeout = opts.timeoutMs ?? 9000
  const retries = Math.max(1, opts.retries ?? 1)
  let last: unknown
  for (let i = 0; i < retries; i++) {
    try {
      const res = await rawFetch(url, opts, timeout)
      if (!res.ok) throw new HttpError(res.status, url)
      return res
    } catch (e) {
      last = e
      if (e instanceof HttpError) throw e
      if (opts.signal?.aborted) throw e
      if (i < retries - 1) await new Promise((r) => setTimeout(r, 350 * (i + 1)))
    }
  }
  throw last instanceof Error ? last : new Error('Falha de rede')
}

/**
 * GET de texto/JSON com fallback de proxy. Direto primeiro; se falhar por
 * rede/CORS (não por HTTP 4xx/5xx nem por tempo esgotado), tenta o proxy
 * configurado e depois os públicos, em paralelo amigável (um por vez).
 */
export async function fetchText(url: string, opts: FetchOpts = {}): Promise<string> {
  let directErr: unknown
  try {
    const res = await fetchDirect(url, opts)
    return await res.text()
  } catch (e) {
    directErr = e
    if (opts.direct) throw e
    if (e instanceof HttpError) throw e
    if (e instanceof TimeoutError) throw e
    if (opts.signal?.aborted) throw e
    if (opts.method && opts.method !== 'GET') throw e
  }
  // Falha de rede/CORS: tenta proxy configurado e depois os públicos.
  const proxies: string[] = []
  if (mediaProxy) proxies.push(mediaProxy)
  for (const p of PUBLIC_PROXIES) proxies.push(p)
  for (const p of proxies) {
    const wrapped = proxied(url, p)
    try {
      const res = await rawFetch(wrapped, { ...opts, timeoutMs: Math.min(opts.timeoutMs ?? 9000, 8000) }, Math.min(opts.timeoutMs ?? 9000, 8000))
      if (!res.ok) continue
      const text = await res.text()
      if (text) return text
    } catch {
      /* tenta o próximo */
    }
    if (opts.signal?.aborted) break
  }
  throw directErr instanceof Error ? directErr : new Error('Falha de rede')
}

export async function fetchJson<T = unknown>(url: string, opts: FetchOpts = {}): Promise<T> {
  const text = await fetchText(url, opts)
  try {
    return JSON.parse(text.replace(/^\uFEFF/, '').trim()) as T
  } catch {
    throw new Error('Resposta inválida do servidor')
  }
}

/** HEAD/GET leve só para saber se a URL responde, sem baixar o arquivo. */
export async function probeUrl(url: string, timeoutMs = 5000): Promise<boolean> {
  try {
    const res = await rawFetch(url, { method: 'GET', headers: { Range: 'bytes=0-0' } }, timeoutMs)
    return res.ok || res.status === 206 || res.type === 'opaque'
  } catch {
    return false
  }
}
