import type { Addon, CatalogDef, DirEntry, Meta, ResourceDef, StreamItem, SubtitleItem, Video } from './types'
import { fetchJson, fetchText } from './http'
import { absoluteUrl, genrePt, isGame, runtimeShort } from './util'
import { artworkBackground, artworkLogo, artworkPoster } from './artwork'
import { localizeMetaName } from './titles'

// ---------------------------------------------------------------- add-ons padrão

export const DEFAULT_ADDONS = [
  'https://v3-cinemeta.strem.io/manifest.json',
  'https://opensubtitles-v3.strem.io/manifest.json',
  'https://fenixflix.fenixhub.online/manifest.json',
  'https://torrentio.strem.fun/manifest.json',
  'https://comet.elfhosted.com/manifest.json',
  'https://mediafusion.elfhosted.com/manifest.json',
  'https://aiometadata.elfhosted.com/manifest.json',
  'https://94c8cb9f702d-tmdb-addon.baby-beamup.club/manifest.json',
  'https://2ecbbd610840-trakt.baby-beamup.club/manifest.json',
  'https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club/manifest.json',
  'https://94c8cb9f702d-brazuca-torrents.baby-beamup.club/manifest.json',
]

/** Add-ons que só fazem sentido fora do navegador (fluxo de torrent). */
const BROWSER_NOISE = /torrentio|comet\.|mediafusion|brazuca|torrents/i

// ---------------------------------------------------------------- URLs e manifests

const looksLikeManifest = (raw: string): boolean => {
  try {
    const o = JSON.parse(raw) as Record<string, unknown>
    return o != null && typeof o === 'object' && (Array.isArray(o.resources) || Array.isArray(o.catalogs) || (typeof o.id === 'string' && typeof o.name === 'string'))
  } catch {
    return false
  }
}

function decodeStremio(input: string): string {
  let u = input.trim().replace(/^["'<>\s]+|["'<>\s]+$/g, '')
  if (/^stremio:/i.test(u)) {
    u = u.slice('stremio:'.length)
    if (u.startsWith('//')) u = u.slice(2)
    if (/%3A%2F%2F/i.test(u)) {
      try {
        u = decodeURIComponent(u)
      } catch {
        /* mantém */
      }
    }
  }
  if (u.startsWith('//')) u = `https:${u}`
  if (!/^https?:\/\//i.test(u)) u = `https://${u}`
  return u
}

const PRIVATE_HOST = /^(localhost|.*\.(local|localhost|internal|lan|home|home\.arpa|localdomain)|0\.|127\.|10\.|192\.168\.|169\.254\.|172\.(1[6-9]|2\d|3[01])\.|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.|198\.(1[89])\.|\[?::1\]?$)/i

/** Só HTTPS público: bloqueia HTTP, localhost, IPs privados e nomes internos. */
export function assertSafeAddonUrl(url: string): string {
  let u: URL
  try {
    u = new URL(url)
  } catch {
    throw new Error('Link de add-on inválido.')
  }
  if (u.protocol !== 'https:') throw new Error('Por segurança, o add-on precisa usar https://.')
  const host = u.hostname.toLowerCase()
  if (!host || PRIVATE_HOST.test(host) || host.includes(':')) {
    throw new Error('Este endereço de add-on não é permitido.')
  }
  return u.toString()
}

/** Aceita link de manifest, stremio:// ou endereço do site e devolve a URL do manifest.json. */
export function normalizeUrl(input: string): string {
  let u = decodeStremio(input).split('#')[0]
  const qi = u.indexOf('?')
  const path = (qi >= 0 ? u.slice(0, qi) : u).replace(/\/+$/, '')
  const query = qi >= 0 ? u.slice(qi) : ''
  const full = /manifest\.json$/i.test(path) ? path + query : `${path}/manifest.json${query}`
  return assertSafeAddonUrl(full)
}

/** URL base do add-on (sem manifest.json, preservando a configuração depois de "?"). */
export function baseUrlOf(transportUrl: string): string {
  const noQuery = transportUrl.split('?')[0]
  return /\/manifest\.json$/i.test(noQuery) ? noQuery.slice(0, -'/manifest.json'.length) : noQuery.replace(/\/+$/, '')
}

const URL_RE = /(?:stremio:(?:\/\/)?|https?:\/\/)[^\s"'<>\\]+/gi

function manifestCandidates(text: string): string[] {
  const clean = text.replace(/\\\//g, '/').replace(/&amp;/g, '&').replace(/&#x2F;|&#47;/gi, '/')
  const out = new Set<string>()
  for (const m of clean.matchAll(URL_RE)) {
    const u = m[0].replace(/[.,;)\]}'\\]+$/, '')
    if (/^stremio:/i.test(u) || /manifest\.json/i.test(u)) out.add(u)
  }
  return [...out]
}

function str(o: Record<string, unknown>, key: string): string | null {
  const v = o[key]
  if (typeof v !== 'string') return null
  const t = v.trim()
  return t ? t : null
}

function strList(v: unknown): string[] {
  if (!Array.isArray(v)) return []
  return v.filter((x): x is string => typeof x === 'string' && x.length > 0)
}

// ---------------------------------------------------------------- parsing

export function parseManifest(url: string, raw: string): Addon {
  const o = JSON.parse(raw) as Record<string, unknown>
  const resources: ResourceDef[] = []
  if (Array.isArray(o.resources)) {
    for (const r of o.resources) {
      if (typeof r === 'string' && r.trim()) resources.push({ name: r.trim(), types: null, idPrefixes: null })
      else if (r && typeof r === 'object') {
        const ro = r as Record<string, unknown>
        const n = str(ro, 'name')
        if (n) resources.push({ name: n, types: ro.types ? strList(ro.types) : null, idPrefixes: ro.idPrefixes ? strList(ro.idPrefixes) : null })
      }
    }
  }
  const catalogs: CatalogDef[] = []
  if (Array.isArray(o.catalogs)) {
    for (const c of o.catalogs) {
      if (!c || typeof c !== 'object') continue
      const co = c as Record<string, unknown>
      const supported = new Set<string>()
      const required = new Set<string>()
      let genres: string[] = []
      if (Array.isArray(co.extra)) {
        for (const e of co.extra) {
          if (!e || typeof e !== 'object') continue
          const eo = e as Record<string, unknown>
          const n = typeof eo.name === 'string' ? eo.name : ''
          if (!n) continue
          supported.add(n)
          if (eo.isRequired) required.add(n)
          if (n === 'genre') genres = strList(eo.options)
        }
      }
      strList(co.extraSupported).forEach((x) => supported.add(x))
      strList(co.extraRequired).forEach((x) => required.add(x))
      const id = str(co, 'id')
      if (!id) continue
      catalogs.push({
        type: str(co, 'type') ?? 'movie',
        id,
        name: str(co, 'name') ?? str(co, 'type')?.replace(/^./, (x) => x.toUpperCase()) + ' · ' + id,
        searchable: supported.has('search'),
        requiredExtras: [...required],
        genres,
      })
    }
  }
  const declared = strList(o.types)
  const types = declared.length
    ? declared
    : [...new Set([...resources.flatMap((r) => r.types ?? []), ...catalogs.map((c) => c.type)])]
  const hints = (o.behaviorHints ?? {}) as Record<string, unknown>
  const id = str(o, 'id') ?? str(o, 'name') ?? url
  return {
    transportUrl: url,
    baseUrl: baseUrlOf(url),
    id,
    name: str(o, 'name') ?? id,
    description: str(o, 'description') ?? '',
    version: str(o, 'version') ?? '',
    logo: str(o, 'logo'),
    types,
    catalogs,
    resources,
    idPrefixes: Array.isArray(o.idPrefixes) ? strList(o.idPrefixes) : null,
    configurable: hints.configurable === true,
    configRequired: hints.configurationRequired === true,
  }
}

/** Link de add-on → manifest. Aceita manifest direto, stremio:// ou página HTML do add-on. */
export async function fetchManifestWithRaw(rawInput: string): Promise<{ addon: Addon; raw: string }> {
  const directUrl = normalizeUrl(rawInput)
  try {
    const direct = await fetchText(directUrl, { timeoutMs: 9000, retries: 1 })
    if (looksLikeManifest(direct)) return { addon: parseManifest(directUrl, direct), raw: direct }
  } catch {
    /* tenta a página */
  }
  let pageUrl: string
  try {
    pageUrl = assertSafeAddonUrl(decodeStremio(rawInput).split('#')[0])
  } catch {
    pageUrl = directUrl
  }
  try {
    const page = await fetchText(pageUrl, { timeoutMs: 9000, retries: 1 })
    if (looksLikeManifest(page)) return { addon: parseManifest(pageUrl, page), raw: page }
    for (const c of manifestCandidates(page)) {
      try {
        const url = normalizeUrl(c)
        const raw = await fetchText(url, { timeoutMs: 7000, retries: 1 })
        if (looksLikeManifest(raw)) return { addon: parseManifest(url, raw), raw }
      } catch {
        /* próximo candidato */
      }
    }
  } catch {
    /* sem página */
  }
  throw new Error('Não encontrei um add-on válido nesse link. Use o endereço do manifest.json ou a página do add-on.')
}

/** Metadados de um item vindo de catálogo/busca/meta, no formato interno. */
export function parseMeta(input: unknown, defaultType: string): Meta | null {
  if (!input || typeof input !== 'object') return null
  const o = input as Record<string, unknown>
  const id = str(o, 'id')
  const name = str(o, 'name')
  if (!id || !name) return null
  if (isGame(id, name)) return null

  const videos: Video[] = []
  if (Array.isArray(o.videos)) {
    for (const raw of o.videos) {
      if (!raw || typeof raw !== 'object') continue
      const v = raw as Record<string, unknown>
      const season = typeof v.season === 'number' ? v.season : parseInt(String(v.season ?? 0), 10) || 0
      const epRaw = v.episode ?? v.number
      const episode = typeof epRaw === 'number' ? epRaw : parseInt(String(epRaw ?? 0), 10) || 0
      let vid = str(v, 'id')
      if (!vid) {
        if (season > 0 || episode > 0) vid = `${id}:${season}:${episode}`
        else continue
      }
      const rt = str(v, 'runtime')
      videos.push({
        id: vid,
        title: str(v, 'title') ?? str(v, 'name') ?? 'Episódio',
        season,
        episode,
        released: str(v, 'released')?.slice(0, 10) ?? null,
        thumbnail: str(v, 'thumbnail'),
        overview: str(v, 'overview') ?? str(v, 'description'),
        seasonName: str(v, 'seasonName') ?? str(v, 'season_name'),
        runtime: rt ? runtimeShort(rt) : null,
      })
    }
  }
  videos.sort((a, b) => a.season - b.season || a.episode - b.episode)

  let genres: string[] = []
  if (Array.isArray(o.genres) || Array.isArray(o.genre)) genres = strList(o.genres ?? o.genre)
  else if (typeof o.genres === 'string') genres = o.genres.split(',').map((x) => x.trim()).filter(Boolean)
  genres = [...new Set(genres.map((g) => genrePt(g)))]

  const cert = str(o, 'certification') ?? str(o, 'contentRating') ?? str(o, 'classification') ?? str(o, 'rated')
  const ratingRaw = o.imdbRating ?? o.rating
  const rating = typeof ratingRaw === 'number' ? String(ratingRaw) : (str(o, 'imdbRating') ?? str(o, 'rating'))
  const dirs = strList(o.director)
  const releaseInfo = str(o, 'releaseInfo') ?? str(o, 'year')
  const runtimeRaw = str(o, 'runtime')

  return {
    id,
    type: str(o, 'type') ?? defaultType,
    name: localizeMetaName(name, { id, releaseInfo, genres }),
    poster: str(o, 'poster'),
    background: str(o, 'background'),
    logo: str(o, 'logo'),
    description: str(o, 'description') ?? str(o, 'overview'),
    releaseInfo,
    rating: rating?.trim() || null,
    runtime: runtimeRaw ? runtimeShort(runtimeRaw) : null,
    genres,
    videos,
    cast: strList(o.cast),
    director: dirs.length ? dirs.join(', ') : str(o, 'director'),
    ageRating: cert && !/^(n\/a|not rated)$/i.test(cert) ? cert : null,
    posterShape: str(o, 'posterShape'),
  }
}

// ---------------------------------------------------------------- endpoints

function pathId(id: string): string {
  // Ids de episódio têm dois-pontos (tt123:2:5): mantém e codifica o resto.
  return encodeURIComponent(id).replace(/%3A/g, ':')
}

function endpoint(a: Addon, path: string): string {
  const qi = a.transportUrl.indexOf('?')
  const suffix = qi >= 0 ? a.transportUrl.slice(qi) : ''
  return `${a.baseUrl}/${path}.json${suffix}`
}

function withArtwork(m: Meta, base?: string): Meta {
  const abs = (u: string | null) => (u ? absoluteUrl(base ?? '', u) : null)
  return {
    ...m,
    poster: m.poster ? artworkPoster(abs(m.poster)) : null,
    background: m.background ? artworkBackground(abs(m.background)) : null,
    logo: m.logo ? artworkLogo(abs(m.logo)) : null,
  }
}

// ---------------------------------------------------------------- recursos

export function addonSupports(a: Addon, resource: string, type: string, id?: string | null): boolean {
  const r = a.resources.find((x) => x.name.toLowerCase() === resource.toLowerCase())
  if (!r) return false
  const allowed = (r.types ?? a.types).filter(Boolean)
  if (allowed.length && !allowed.some((t) => t.toLowerCase() === type.toLowerCase() || t === '*')) return false
  if (id !== undefined && id !== null) {
    const prefixes = (r.idPrefixes ?? a.idPrefixes)?.filter(Boolean) ?? []
    if (prefixes.length && !prefixes.some((p) => id.toLowerCase().startsWith(p.toLowerCase()))) return false
  }
  return true
}

export function addonSupportsType(a: Addon, resource: string, type: string): boolean {
  const r = a.resources.find((x) => x.name.toLowerCase() === resource.toLowerCase())
  if (!r) return false
  const allowed = (r.types ?? a.types).filter(Boolean)
  return allowed.length === 0 || allowed.some((t) => t.toLowerCase() === type.toLowerCase() || t === '*')
}

export async function fetchCatalog(a: Addon, c: CatalogDef, search?: string | null, skip = 0): Promise<Meta[]> {
  const extra: string[] = []
  if (search && search.trim()) extra.push(`search=${encodeURIComponent(search.trim())}`)
  if (skip > 0) extra.push(`skip=${skip}`)
  const path = extra.length
    ? `catalog/${c.type}/${pathId(c.id)}/${extra.join('&')}`
    : `catalog/${c.type}/${pathId(c.id)}`
  const data = await fetchJson<{ metas?: unknown[] }>(endpoint(a, path), { timeoutMs: 8500, retries: 1 })
  return (data.metas ?? []).map((o) => parseMeta(o, c.type)).filter((m): m is Meta => m != null).map((m) => withArtwork(m, a.baseUrl))
}

export async function fetchMeta(a: Addon, type: string, id: string): Promise<Meta | null> {
  const data = await fetchJson<{ meta?: unknown }>(endpoint(a, `meta/${type}/${pathId(id)}`), { timeoutMs: 6500, retries: 1 })
  const m = parseMeta(data.meta, type)
  return m ? withArtwork(m, a.baseUrl) : null
}

/** Cinemeta direto: caminho rápido para capas, fundo, sinopse e episódios. */
export async function cinemetaMeta(type: string, id: string): Promise<Meta | null> {
  try {
    const data = await fetchJson<{ meta?: unknown }>(`https://v3-cinemeta.strem.io/meta/${type}/${pathId(id)}.json`, { timeoutMs: 6500, retries: 1 })
    const m = parseMeta(data.meta, type)
    return m ? withArtwork(m) : null
  } catch {
    return null
  }
}

// ---------------------------------------------------------------- fontes (streams)

const DUB_MARKS = ['dublado', 'dublada', 'dual', 'pt-br', 'ptbr', 'dub pt', 'audio pt', '🇧🇷']
const BAD_MARKS = ['hdcam', 'camrip', 'telesync', 'hdts', 'telecine', ' cam ']
const AD_MARKS = ['audiodescri', 'audio descri', 'audio-descri', 'descriptive audio', 'audiodescripci', 'descriptive video']

function resolutionOf(text: string): number {
  if (/\b(2160|4k|uhd)\b/.test(text)) return 2160
  if (/\b1080p?\b/.test(text)) return 1080
  if (/\b720p?\b/.test(text)) return 720
  if (/\b(480p?|576p?)\b/.test(text)) return 480
  if (/\b360p?\b/.test(text)) return 360
  return 0
}

function qualityLabel(res: number): string {
  return res === 2160 ? '4K' : res ===1080 ? '1080p' : res === 720 ? '720p' : res === 480 ? '480p' : res === 360 ? '360p' : ''
}

/**
 * Ordena as fontes: dublado em português primeiro, melhor resolução depois,
 * links CAM e "notWebReady" para o fim. Espelha o núcleo do app Android.
 */
export function rankStreams(items: StreamItem[]): StreamItem[] {
  const seen = new Set<string>()
  const out: StreamItem[] = []
  for (const it of items) {
    const url = it.url.trim()
    if (!/^https?:\/\//i.test(url)) continue
    if (seen.has(url)) continue
    seen.add(url)
    const text = `${it.name} ${it.title} ${it.description}`.toLowerCase()
    const res = resolutionOf(text)
    const dubbed = DUB_MARKS.some((m) => text.includes(m))
    const ad = AD_MARKS.some((m) => text.includes(m))
    const hdr = /\bhdr\b/.test(text)
    const bad = BAD_MARKS.some((m) => text.includes(m)) || /\bcam\b/.test(text) || /\bts\b/.test(text)
    const notWebReady = it.notWebReady || /magnet:|\.torrent/i.test(url)
    let s = res === 2160 ? 380 : res === 1080 ? 400 : res === 720 ? 300 : res === 480 ? 150 : res === 360 ? 80 : 120
    if (dubbed) s += 1000
    if (hdr) s += 10
    if (bad) s -= 600
    if (notWebReady) s -= 300
    // MP4 direto toca em qualquer navegador; HLS depende de CORS; .mkv costuma falhar.
    if (/\.mp4(\?|#|$)/i.test(url) || /fenixhub\.online/i.test(url)) s += 40
    if (/\.mkv(\?|#|$)/i.test(url)) s -= 250
    out.push({ ...it, url, quality: qualityLabel(res), dubbed, audioDescription: ad, resolution: res ? `${res}p` : null, notWebReady })
  }
  return out
    .map((it, i) => ({ it, i }))
    .sort((a, b) => (b.it.score ?? 0) - (a.it.score ?? 0) || a.i - b.i)
    .map(({ it }) => it)
}

export interface RawStreamsResult {
  items: StreamItem[]
  torrents: number
  others: number
}

export async function fetchStreams(a: Addon, type: string, id: string): Promise<RawStreamsResult> {
  const o = await fetchJson<{ streams?: unknown[]; err?: string; error?: string; detail?: string }>(endpoint(a, `stream/${type}/${pathId(id)}`), { timeoutMs: 7000, retries: 1 })
  const arr = o.streams
  if (!Array.isArray(arr)) {
    const err = o.err || o.error || o.detail
    if (err) throw new Error(`O add-on respondeu: ${err}`)
    return { items: [], torrents: 0, others: 0 }
  }
  const items: StreamItem[] = []
  let torrents = 0
  let others = 0
  for (const raw of arr) {
    if (!raw || typeof raw !== 'object') continue
    const s = raw as Record<string, any>
    let url: string | null = str(s, 'url') ? absoluteUrl(a.baseUrl, str(s, 'url')!) : null
    if (!url || !/^https?:\/\//i.test(url)) {
      const ext = typeof s.externalUrl === 'string' ? absoluteUrl(a.baseUrl, s.externalUrl) : null
      if (ext && /^https?:\/\//i.test(ext) && /\.(mp4|m3u8|webm|mkv|mov|m4v|ts)(\?|#|$)/i.test(ext)) url = ext
      else if (url && !/^https?:\/\//i.test(url)) url = null
    }
    if (!url) {
      if (s.infoHash) torrents++
      else others++
      continue
    }
    const hints = (s.behaviorHints ?? {}) as Record<string, any>
    const headers: Record<string, string> = {}
    const addHeaders = (h: unknown) => {
      if (!h || typeof h !== 'object') return
      for (const [k, v] of Object.entries(h as Record<string, unknown>)) {
        if (typeof v === 'string' && k.trim() && v.trim() && !/[\r\n]/.test(k + v)) headers[k] = v
      }
    }
    addHeaders(s.headers)
    addHeaders(hints.headers)
    addHeaders(hints.proxyHeaders?.request)
    const resRaw = str(s, 'resolution')
    items.push({
      addon: a.name,
      name: str(s, 'name') ?? '',
      title: str(s, 'title') ?? '',
      description: str(s, 'description') ?? str(s, 'filename') ?? '',
      url,
      quality: resRaw ?? '',
      dubbed: false,
      headers,
      notWebReady: hints.notWebReady === true,
      audioDescription: false,
      resolution: resRaw,
    })
  }
  return { items, torrents, others }
}

// ---------------------------------------------------------------- legendas

export async function fetchSubtitles(a: Addon, type: string, id: string): Promise<SubtitleItem[]> {
  const data = await fetchJson<{ subtitles?: unknown[] }>(endpoint(a, `subtitles/${type}/${pathId(id)}`), { timeoutMs: 6500, retries: 1 })
  const out: SubtitleItem[] = []
  for (const raw of data.subtitles ?? []) {
    if (!raw || typeof raw !== 'object') continue
    const s = raw as Record<string, unknown>
    const url = str(s, 'url')
    if (!url) continue
    out.push({ lang: str(s, 'lang') ?? str(s, 'language') ?? 'und', url: absoluteUrl(a.baseUrl, url), id: str(s, 'id') ?? undefined })
  }
  return out
}

// ---------------------------------------------------------------- diretório de add-ons

const OFFICIAL_DIRECTORY = 'https://api.strem.io/addonscollection.json'

function dirFromManifest(transportUrl: string, m: Record<string, any>): DirEntry | null {
  const name = str(m, 'name') ?? str(m, 'id')
  if (!name) return null
  const resources: string[] = []
  if (Array.isArray(m.resources)) {
    for (const r of m.resources) {
      if (typeof r === 'string' && r.trim()) resources.push(r.trim())
      else if (r && typeof r === 'object' && typeof r.name === 'string') resources.push(r.name)
    }
  }
  const hints = (m.behaviorHints ?? {}) as Record<string, any>
  return {
    name,
    description: str(m, 'description') ?? '',
    logo: str(m, 'logo'),
    url: transportUrl,
    types: strList(m.types),
    resources,
    configurable: hints.configurable === true,
    configRequired: hints.configurationRequired === true,
  }
}

async function bundledDirectory(): Promise<DirEntry[]> {
  try {
    const base = (import.meta as any).env?.BASE_URL || './'
    const res = await fetch(`${base}addons_extra.json`)
    if (!res.ok) return []
    const arr = (await res.json()) as unknown[]
    const out: DirEntry[] = []
    for (const raw of arr) {
      if (!raw || typeof raw !== 'object') continue
      const o = raw as Record<string, any>
      const url = str(o, 'url')
      if (!url) continue
      out.push({
        name: str(o, 'name') ?? url,
        description: str(o, 'description') ?? '',
        logo: str(o, 'logo'),
        url,
        types: strList(o.types),
        resources: strList(o.resources),
        configurable: o.configurable === true,
        configRequired: o.configRequired === true,
      })
    }
    return out
  } catch {
    return []
  }
}

/** Catálogo de add-ons: lista oficial do Stremio + lista comunitária embutida no site. */
export async function fetchDirectory(): Promise<DirEntry[]> {
  const official = await fetchJson<unknown[]>(OFFICIAL_DIRECTORY, { timeoutMs: 12000, retries: 1 })
    .then((arr) => {
      const out: DirEntry[] = []
      if (!Array.isArray(arr)) return out
      for (const raw of arr) {
        if (!raw || typeof raw !== 'object') continue
        const e = raw as Record<string, any>
        const url = str(e, 'transportUrl')
        const manifest = e.manifest as Record<string, any> | undefined
        if (!url || !manifest) continue
        const d = dirFromManifest(url, manifest)
        if (d) out.push(d)
      }
      return out
    })
    .catch(() => [] as DirEntry[])
  const extra = await bundledDirectory()
  const seen = new Set<string>()
  return [...official, ...extra].filter((d) => (seen.has(d.url) ? false : (seen.add(d.url), true)))
}
