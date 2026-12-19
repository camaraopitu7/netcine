import type { Addon, CatalogDef, HomeRow, Meta, StreamItem, SubtitleItem, Video } from './types'
import {
  DEFAULT_ADDONS, addonSupports, addonSupportsType, cinemetaMeta, fetchCatalog, fetchMeta,
  fetchManifestWithRaw, fetchStreams, fetchSubtitles, normalizeUrl, parseManifest, rankStreams,
} from './addons'
import { fetchText } from './http'
import { INSTALLED_KEY, kvGet, kvSet, lsGet, lsSet, lsRemove } from './storage'
import { rankSearch } from './search'
import { norm, typeLabel } from './util'
import { localizeMetaName } from './titles'

// ---------------------------------------------------------------- add-ons instalados

const MANIFEST_PREFIX = 'netcine_manifest_v1::'

export function installedUrls(): string[] {
  const raw = lsGet<string[] | null>(INSTALLED_KEY, null)
  return Array.isArray(raw) && raw.length ? raw : DEFAULT_ADDONS
}

export function saveInstalled(urls: string[]): void {
  lsSet(INSTALLED_KEY, urls)
}

function cacheManifest(url: string, raw: string): void {
  try {
    lsSet(MANIFEST_PREFIX + url, raw)
  } catch {
    /* cota cheia */
  }
}

function cachedAddon(url: string): Addon | null {
  const raw = lsGet<string | null>(MANIFEST_PREFIX + url, null)
  if (!raw) return null
  try {
    return parseManifest(url, raw)
  } catch {
    return null
  }
}

function offlineAddon(url: string): Addon {
  let host = url
  try {
    host = new URL(url).host
  } catch {
    /* mantém */
  }
  return {
    transportUrl: url,
    baseUrl: url.replace(/\/manifest\.json.*$/i, ''),
    id: url,
    name: host,
    description: 'Não consegui carregar este add-on agora. O servidor dele pode estar fora do ar ou bloquear o navegador.',
    version: '',
    logo: null,
    types: [],
    catalogs: [],
    resources: [],
    idPrefixes: null,
    configurable: false,
    configRequired: false,
    loadError: 'Sem resposta do add-on',
  }
}

/** Add-ons já conhecidos (cache local): a tela abre preenchida antes da rede. */
export function cachedAddons(): Addon[] {
  return installedUrls().map((u) => cachedAddon(u) ?? offlineAddon(u))
}

// Ordem das fileiras na tela inicial: o que já vem em português e é mais rico primeiro.
function addonPriority(a: Addon): number {
  const s = `${a.id} ${a.name} ${a.baseUrl}`.toLowerCase()
  if (s.includes('fenixflix')) return 0
  if (s.includes('cinemeta')) return 1
  if (s.includes('netflix') || s.includes('streaming catalog')) return 2
  if (s.includes('trakt')) return 3
  if (s.includes('tmdb') || s.includes('movie database')) return 4
  if (a.catalogs.length) return 5
  return 9
}

async function mapLimit<T, R>(list: T[], limit: number, fn: (item: T, index: number) => Promise<R>): Promise<R[]> {
  const out = new Array<R>(list.length)
  let next = 0
  async function worker() {
    while (true) {
      const i = next++
      if (i >= list.length) return
      out[i] = await fn(list[i], i)
    }
  }
  const workers = Array.from({ length: Math.min(limit, list.length) }, () => worker())
  await Promise.all(workers)
  return out
}

export { mapLimit }

/** Busca os manifests de todos os instalados (com cache de reserva). Emite a lista a cada um que muda. */
export async function loadAddons(onUpdate?: (addons: Addon[]) => void): Promise<Addon[]> {
  const urls = installedUrls()
  let current = urls.map((u) => cachedAddon(u) ?? offlineAddon(u))
  onUpdate?.(current)
  await mapLimit(urls, 8, async (url, i) => {
    const fetched = await Promise.race([
      fetchManifestWithRaw(url).catch(() => null),
      new Promise<null>((r) => setTimeout(() => r(null), 9000)),
    ])
    if (fetched) {
      cacheManifest(fetched.addon.transportUrl, fetched.raw)
      // Preserva a ordem original (prioridade) e troca só o que chegou.
      const nextList = [...current]
      const idx = nextList.findIndex((x) => x.transportUrl === fetched.addon.transportUrl || x.transportUrl === url)
      const updated = fetched.addon
      if (idx >= 0) nextList[idx] = updated
      else nextList[i] = updated
      current = nextList
    } else if (!current[i] || current[i].loadError) {
      current = current.map((x, j) => (j === i ? offlineAddon(url) : x))
    }
    onUpdate?.(current)
  })
  // Remove duplicados e ordena por prioridade (mantém origem).
  const seen = new Set<string>()
  const dedup = current.filter((a) => (seen.has(a.transportUrl) ? false : (seen.add(a.transportUrl), true)))
  return dedup.sort((a, b) => addonPriority(a) - addonPriority(b))
}

export async function installAddon(rawUrl: string): Promise<Addon> {
  const { addon, raw } = await fetchManifestWithRaw(rawUrl)
  const urls = installedUrls()
  if (!urls.includes(addon.transportUrl)) saveInstalled([...urls, addon.transportUrl])
  cacheManifest(addon.transportUrl, raw)
  return addon
}

export function removeAddon(transportUrl: string): void {
  saveInstalled(installedUrls().filter((u) => u !== transportUrl))
  lsRemove(MANIFEST_PREFIX + transportUrl)
}

// ---------------------------------------------------------------- seleção de add-ons

function pick(addons: Addon[], resource: string, type: string, id: string): Addon[] {
  const strict = addons.filter((a) => !a.loadError && addonSupports(a, resource, type, id))
  const loose = addons.filter((a) => !a.loadError && !strict.includes(a) && addonSupportsType(a, resource, type))
  return [...new Set([...strict, ...loose])]
}

// ---------------------------------------------------------------- catálogos

export interface CatalogRef {
  addon: Addon
  catalog: CatalogDef
  order: number
}

function catalogPriority(a: Addon, c: CatalogDef): number {
  const s = a.baseUrl.toLowerCase()
  if (s.includes('fenixflix')) {
    if (c.id === 'populares_fenix' && c.type === 'movie') return 0
    if (c.id === 'populares_fenix' && c.type === 'series') return 1
    if (c.id === 'recentes_servidor' && c.type === 'series') return 2
    if (c.id === 'recentes_servidor' && c.type === 'movie') return 3
    return 4
  }
  if (s.includes('cinemeta')) {
    if (c.id === 'top' && c.type === 'movie') return 0
    if (c.id === 'top' && c.type === 'series') return 1
    if (c.id === 'year' && c.type === 'movie') return 2
    if (c.id === 'year' && c.type === 'series') return 3
    return 4
  }
  if (c.id === 'nfx' && c.type === 'movie') return 0
  if (c.id === 'nfx' && c.type === 'series') return 1
  if (c.id === 'hbm' && c.type === 'movie') return 2
  if (c.id === 'hbm' && c.type === 'series') return 3
  if (c.type === 'movie') return 1
  if (c.type === 'series') return 2
  return 5
}

export function homeCatalogs(addons: Addon[]): CatalogRef[] {
  const out: CatalogRef[] = []
  const sorted = [...addons].filter((a) => !a.loadError).sort((a, b) => addonPriority(a) - addonPriority(b))
  let order = 0
  for (const a of sorted) {
    const max = a.baseUrl.toLowerCase().includes('fenixflix') ? 4 : 3
    const cats = a.catalogs
      .filter((c) => c.requiredExtras.length === 0 && (c.type === 'movie' || c.type === 'series'))
      .sort((x, y) => catalogPriority(a, x) - catalogPriority(a, y))
      .slice(0, max)
    for (const c of cats) {
      if (out.length >= 26) return out
      out.push({ addon: a, catalog: c, order: order++ })
    }
  }
  return out
}

export function rowTitle(ref: CatalogRef): string {
  const a = ref.addon
  const cat = ref.catalog
  if (a.baseUrl.toLowerCase().includes('fenixflix')) return cat.name
  return `${cat.name} · ${typeLabel(cat.type)}`
}

function catalogKey(ref: CatalogRef): string {
  return `cat::${ref.addon.baseUrl}|${ref.catalog.type}|${ref.catalog.id}`
}

export async function fetchCatalogRef(ref: CatalogRef, search?: string | null, skip = 0): Promise<Meta[]> {
  const items = await fetchCatalog(ref.addon, ref.catalog, search, skip)
  if (!search && skip === 0 && items.length) {
    kvSet(catalogKey(ref), items.slice(0, 120)).catch(() => {})
  }
  return items
}

function localizeMetaItem(m: Meta): Meta {
  const name = localizeMetaName(m.name, { id: m.id, releaseInfo: m.releaseInfo, genres: m.genres })
  return name === m.name ? m : { ...m, name }
}

export async function cachedCatalogRows(addons: Addon[]): Promise<HomeRow[]> {
  const refs = homeCatalogs(addons)
  const rows = await Promise.all(
    refs.map(async (ref) => {
      const items = await kvGet<Meta[]>(catalogKey(ref)).catch(() => null)
      if (!items || !items.length) return null
      return { key: `${ref.addon.transportUrl}|${ref.catalog.type}|${ref.catalog.id}`, title: rowTitle(ref), addon: ref.addon.name, type: ref.catalog.type, items: items.map(localizeMetaItem) } as HomeRow
    }),
  )
  return rows.filter((r): r is HomeRow => r != null)
}

/** Fileiras da tela inicial: entrega as guardadas e depois cada catálogo conforme responde. */
export async function loadHomeRows(
  addons: Addon[],
  onRow: (row: HomeRow, order: number) => void,
  existingKeys?: Set<string>,
): Promise<void> {
  const refs = homeCatalogs(addons)
  await Promise.all(
    refs.map(async (ref) => {
      const key = `${ref.addon.transportUrl}|${ref.catalog.type}|${ref.catalog.id}`
      if (existingKeys?.has(key)) return
      const items = await Promise.race([
        fetchCatalogRef(ref).catch(() => [] as Meta[]),
        new Promise<Meta[]>((r) => setTimeout(() => r([]), 11000)),
      ])
      if (items.length) onRow({ key, title: rowTitle(ref), addon: ref.addon.name, type: ref.catalog.type, items }, ref.order)
    }),
  )
}

// ---------------------------------------------------------------- busca

function searchRefs(addons: Addon[]): CatalogRef[] {
  const all: CatalogRef[] = []
  for (const a of addons) {
    if (a.loadError) continue
    const cats = a.catalogs
      .filter((c) => c.searchable && c.requiredExtras.every((r) => r === 'search' || r === 'skip') && (c.type === 'movie' || c.type === 'series'))
      .sort((x, y) => catalogPriority(a, x) - catalogPriority(a, y))
    cats.forEach((c, i) => all.push({ addon: a, catalog: c, order: i }))
  }
  return all
}

/**
 * Busca agregada nos add-ons. Emite resultados parciais conforme cada catálogo
 * responde e devolve a lista final já ordenada por relevância.
 */
export async function searchAll(
  addons: Addon[],
  query: string,
  onPartial?: (list: Meta[]) => void,
  signal?: AbortSignal,
): Promise<Meta[]> {
  const q = query.trim()
  if (!q) return []
  const refs = searchRefs(addons)
  const acc: Meta[] = []
  let version = 0
  const emit = () => {
    version++
    const list = rankSearch(acc, q, 100).filter((m, i, arr) => arr.findIndex((x) => x.id === m.id) === i)
    onPartial?.(list)
  }
  await mapLimit(refs, 10, async (ref) => {
    if (signal?.aborted) return
    try {
      const got = await Promise.race([
        fetchCatalog(ref.addon, ref.catalog, q, 0),
        new Promise<Meta[]>((r) => setTimeout(() => r([]), 8000)),
      ])
      if (got.length && !signal?.aborted) {
        for (const m of got) if (!acc.some((x) => x.id === m.id && x.type === m.type)) acc.push(m)
        emit()
      }
    } catch {
      /* um add-on fora não derruba a busca */
    }
  })
  if (signal?.aborted) return []
  void version
  return rankSearch(acc, q, 100).filter((m, i, arr) => arr.findIndex((x) => x.id === m.id) === i)
}

/** Itens extras de um catálogo (ex.: "Carregar mais"): usa skip. */
export async function fetchCatalogMore(ref: CatalogRef, skip: number): Promise<Meta[]> {
  try {
    return await fetchCatalog(ref.addon, ref.catalog, null, skip)
  } catch {
    return []
  }
}

// ---------------------------------------------------------------- detalhes (meta)

function ratingOf(m: Meta): number {
  return parseFloat(m.rating ?? '') || 0
}

function mergeVideoLists(base: Video[], extra: Video[]): Video[] {
  const map = new Map<string, Video>()
  for (const v of [...base, ...extra]) {
    const k = `${v.season}:${v.episode}:${v.id}`
    const cur = map.get(k)
    if (!cur) {
      map.set(k, { ...v })
      continue
    }
    cur.overview = cur.overview?.trim() ? cur.overview : v.overview
    cur.thumbnail = cur.thumbnail ?? v.thumbnail
    cur.runtime = cur.runtime ?? v.runtime
    cur.released = cur.released ?? v.released
    cur.title = cur.title && cur.title !== 'Episódio' ? cur.title : v.title
  }
  return [...map.values()].sort((a, b) => a.season - b.season || a.episode - b.episode)
}

const PT_HINTS = [' que ', ' não ', ' uma ', ' para ', ' com ', ' dos ', ' das ', ' do ', ' da ', ' os ', ' as ', ' um ', ' em ', ' é ', ' seu ', ' sua ', ' quando ', ' após ', ' sobre ', ' entre ', ' são ', ' está ', ' mais ', ' enquanto ', ' descobre ']
const EN_HINTS = [' the ', ' and ', ' of ', ' to ', ' in ', ' with ', ' his ', ' her ', ' their ', ' when ', ' after ', ' from ', ' this ', ' that ', ' is ', ' are ', ' was ', ' for ', ' on ', ' by ', ' an ', ' at ', ' who ', ' while ', ' discovers ', ' must ']

/** Texto em português? (heurística simples por palavras comuns) */
export function looksPortuguese(text: string): boolean {
  const l = ` ${text.toLowerCase()} `
  const pt = PT_HINTS.filter((w) => l.includes(w)).length
  const en = EN_HINTS.filter((w) => l.includes(w)).length
  return pt >= 2 && pt > en
}

function bestDescription(list: (string | null | undefined)[]): string | null {
  const clean = list.map((d) => d?.trim()).filter((d): d is string => !!d && d.length >= 20)
  // Prefere sinopse em português; entre iguais, a mais completa.
  clean.sort((a, b) => {
    const la = looksPortuguese(a) ? 1 : -1
    const lb = looksPortuguese(b) ? 1 : -1
    const enA = EN_HINTS.filter((w) => ` ${a.toLowerCase()} `.includes(w)).length
    const enB = EN_HINTS.filter((w) => ` ${b.toLowerCase()} `.includes(w)).length
    if (la !== lb) return lb - la
    if (enA !== enB) return enA - enB
    return b.length - a.length
  })
  return clean[0] ?? list.find((d) => d?.trim()) ?? null
}

function mergeMeta(a: Meta, b: Meta): Meta {
  return {
    ...a,
    poster: a.poster ?? b.poster,
    background: a.background ?? b.background,
    logo: a.logo ?? b.logo,
    description: bestDescription([a.description, b.description]),
    releaseInfo: a.releaseInfo ?? b.releaseInfo,
    rating: a.rating ?? b.rating,
    runtime: a.runtime ?? b.runtime,
    genres: a.genres.length ? a.genres : b.genres,
    videos: mergeVideoLists(a.videos, b.videos),
    cast: a.cast.length ? a.cast : b.cast,
    director: a.director ?? b.director,
    ageRating: a.ageRating ?? b.ageRating,
    posterShape: a.posterShape ?? b.posterShape,
  }
}

// O FenixFlix entrega sinopse, elenco e arte em português; TMDB vem depois; o resto completa.
const metaOrder = (a: Addon): number => {
  const s = `${a.id} ${a.name} ${a.baseUrl}`.toLowerCase()
  if (s.includes('fenixflix')) return 0
  if (s.includes('tmdb') || s.includes('movie database')) return 1
  return 2
}

export async function loadMeta(addons: Addon[], type: string, id: string, signal?: AbortSignal): Promise<Meta | null> {
  const CINEMETA_ADDON: Addon = {
    transportUrl: 'https://v3-cinemeta.strem.io/manifest.json',
    baseUrl: 'https://v3-cinemeta.strem.io',
    id: 'com.linvo.cinemeta',
    name: 'Cinemeta',
    description: '',
    version: '',
    logo: null,
    types: ['movie', 'series'],
    catalogs: [],
    resources: [],
    idPrefixes: null,
    configurable: false,
    configRequired: false,
  }
  const candidates = pick(addons, 'meta', type, id).sort((a, b) => metaOrder(a) - metaOrder(b))
  if ((type === 'movie' || type === 'series') && !candidates.some((a) => a.baseUrl.includes('v3-cinemeta.strem.io'))) {
    candidates.push(CINEMETA_ADDON)
  }
  const found = (
    await Promise.all(
      candidates.map(async (a) => {
        if (signal?.aborted) return null
        if (a.baseUrl.includes('v3-cinemeta.strem.io')) {
          if (type !== 'movie' && type !== 'series') return null
          return cinemetaMeta(type, id).catch(() => null)
        }
        return Promise.race([
          fetchMeta(a, type, id).catch(() => null),
          new Promise<null>((r) => setTimeout(() => r(null), 6500)),
        ])
      }),
    )
  ).filter((m): m is Meta => m != null)

  if (!found.length) return null
  const base = found.find((m) => m.videos.length > 0 || type !== 'series') ?? found[0]
  let merged = found.filter((m) => m !== base).reduce((acc, m) => mergeMeta(acc, m), base)
  // Sinopse em português tem preferência quando o restante já está em inglês (ex.: Cinemeta).
  const withVideos = found.filter((m) => m.videos.length > 0)
  if (withVideos.length > 1) merged = { ...merged, videos: mergeVideoLists(merged.videos, withVideos.flatMap((m) => m.videos)) }
  if (!merged.videos.length && type === 'series') {
    // Fallback de episódios: Cinemeta costuma ter temporadas mesmo quando o add-on principal não manda.
    const cm = await cinemetaMeta(type, id).catch(() => null)
    if (cm?.videos.length) merged = { ...merged, videos: cm.videos }
  }
  merged = {
    ...merged,
    name: localizeMetaName(merged.name, { id: merged.id, releaseInfo: merged.releaseInfo, genres: merged.genres }),
  }
  return merged
}

/** Completa metadados abrindo outra fonte pelo nome (títulos sem sinopse ou sem episódios). */
export async function fallbackMeta(
  addons: Addon[],
  type: string,
  id: string,
  name: string,
  target?: Pick<Meta, 'releaseInfo' | 'genres'>,
): Promise<Meta | null> {
  const n = norm(localizeMetaName(name, { id, releaseInfo: target?.releaseInfo, genres: target?.genres }))
  if (!n) return null
  const found = await searchAll(addons, name)
  const targetYear = parseInt((target?.releaseInfo ?? '').slice(0, 4), 10)
  const targetAnim = (target?.genres ?? []).some((g) => /^anim|anime|infantil/i.test(g))
  const cands = found
    .filter((m) => m.id !== id && m.type === type)
    .filter((m) => norm(localizeMetaName(m.name, m)) === n)
    .filter((m) => {
      // Nunca mistura obras diferentes com o mesmo nome (ex.: Avatar animação x live action).
      const y = parseInt((m.releaseInfo ?? '').slice(0, 4), 10)
      if (Number.isFinite(targetYear) && Number.isFinite(y) && Math.abs(targetYear - y) > 1) return false
      const anim = m.genres.some((g) => /^anim|anime|infantil/i.test(g))
      if (target && (target.genres ?? []).length && m.genres.length && anim !== targetAnim) return false
      return true
    })
    .slice(0, 2)
  let best: Meta | null = null
  for (const c of cands) {
    const full = await loadMeta(addons, type, c.id).catch(() => null)
    if (!full) continue
    if (!best) best = full
    else {
      const rich = metaWeight(best) >= metaWeight(full) ? best : full
      best = mergeMeta(rich, rich === best ? full : best)
    }
  }
  return best
}

function metaWeight(m: Meta): number {
  return (
    (m.description?.trim() ? 30 : 0) +
    (m.videos.length ? 20 : 0) +
    m.videos.filter((v) => v.overview?.trim()).length * 2 +
    m.genres.length * 3 +
    (m.poster ? 4 : 0) +
    (m.background ? 4 : 0)
  )
}

// ---------------------------------------------------------------- fontes (streams)

export interface StreamsResult {
  items: StreamItem[]
  askedAddons: number
  torrents: number
  failedAddons: number
  others: number
  final: boolean
  errors: string[]
}

/** Fontes agregadas: cada add-on que responde já atualiza a lista ordenada. */
export async function loadStreams(
  addons: Addon[],
  type: string,
  id: string,
  onUpdate?: (res: StreamsResult) => void,
  signal?: AbortSignal,
): Promise<StreamsResult> {
  const asked = pick(addons, 'stream', type, id)
  if (!asked.length) {
    const empty: StreamsResult = { items: [], askedAddons: 0, torrents: 0, failedAddons: 0, others: 0, final: true, errors: [] }
    onUpdate?.(empty)
    return empty
  }
  const raw: StreamItem[] = []
  const errors: string[] = []
  let torrents = 0
  let others = 0
  let failed = 0
  let done = 0
  let latest: StreamsResult = { items: [], askedAddons: asked.length, torrents: 0, failedAddons: 0, others: 0, final: false, errors: [] }

  await Promise.all(
    asked.map(async (a) => {
      try {
        if (signal?.aborted) throw new Error('cancelado')
        const r = await Promise.race([
          fetchStreams(a, type, id),
          new Promise<never>((_, rej) => setTimeout(() => rej(new Error('tempo esgotado')), 5500)),
        ])
        raw.push(...r.items)
        torrents += r.torrents
        others += r.others
        if (!r.items.length && !r.torrents && !r.others) errors.push(`${a.name}: sem fontes para este título`)
      } catch (e) {
        failed++
        const msg = e instanceof Error ? e.message : 'falhou'
        if (msg !== 'cancelado') errors.push(`${a.name}: ${msg}`)
      }
      done++
      latest = {
        items: rankStreams(raw),
        askedAddons: asked.length,
        torrents,
        failedAddons: failed,
        others,
        final: done === asked.length,
        errors: [...errors],
      }
      if (!signal?.aborted) onUpdate?.(latest)
    }),
  )
  latest = { ...latest, final: true }
  return latest
}

// ---------------------------------------------------------------- legendas

export async function loadSubtitles(addons: Addon[], type: string, id: string): Promise<SubtitleItem[]> {
  const asked = pick(addons, 'subtitles', type, id)
  const lists = await Promise.all(
    asked.map((a) =>
      Promise.race([
        fetchSubtitles(a, type, id).catch(() => [] as SubtitleItem[]),
        new Promise<SubtitleItem[]>((r) => setTimeout(() => r([]), 6500)),
      ]),
    ),
  )
  const seen = new Set<string>()
  const rankLang = (l: string) => (/^(por|pt|pob)/i.test(l) ? 0 : /^(spa|es)/i.test(l) ? 2 : 1)
  return lists
    .flat()
    .filter((s) => (seen.has(s.url) ? false : (seen.add(s.url), true)))
    .sort((a, b) => rankLang(a.lang) - rankLang(b.lang))
    .slice(0, 24)
}

// ---------------------------------------------------------------- importação
export { fetchText, normalizeUrl }
