import type { Addon, ClipFeedItem, Meta, TrailerClip } from './types'
import { fetchJson } from './http'
import { cachedTranslation, translateNow, looksEnglish } from './translate'
import { titleSearchNames } from './titles'
import { clipTokens, norm } from './util'
import { mapLimit } from './repository'
import { curatedFeed } from './recs'

// ---------------------------------------------------------------- busca no Dailymotion

interface DmVideo {
  id?: string
  title?: string
  description?: string
  duration?: number
  thumbnail_720_url?: string
  language?: string
  'owner.screenname'?: string
  'owner.verified'?: boolean
  views_total?: number
}

interface QueryCacheEntry {
  at: number
  list: TrailerClip[]
}

const DM_CACHE_KEY = 'netcine_dm_queries_v2'
const queryCache = new Map<string, QueryCacheEntry>()
let dmCacheLoaded = false
let dmSaveTimer: number | null = null

function loadDmCache(): void {
  if (dmCacheLoaded) return
  dmCacheLoaded = true
  try {
    const raw = localStorage.getItem(DM_CACHE_KEY)
    if (!raw) return
    const obj = JSON.parse(raw) as Record<string, QueryCacheEntry>
    const now = Date.now()
    for (const [k, v] of Object.entries(obj).slice(0, 200)) {
      if (v && typeof v.at === 'number' && Array.isArray(v.list) && v.list.length <= 80 && now - v.at < 6 * 3600_000) {
        queryCache.set(k, v)
      }
    }
  } catch {
    /* cache antigo/corrompido */
  }
}

function saveDmCacheSoon(): void {
  if (dmSaveTimer != null) return
  dmSaveTimer = window.setTimeout(() => {
    dmSaveTimer = null
    try {
      const entries = [...queryCache.entries()].sort((a, b) => b[1].at - a[1].at).slice(0, 140)
      const obj: Record<string, QueryCacheEntry> = {}
      for (const [k, v] of entries) obj[k] = v
      localStorage.setItem(DM_CACHE_KEY, JSON.stringify(obj))
    } catch {
      /* cota cheia: mantém só na memória */
    }
  }, 250)
}

export function fmtClipDuration(seconds: number): string | null {
  if (!seconds || seconds <= 0) return null
  const h = Math.floor(seconds / 3600)
  const m = Math.floor((seconds % 3600) / 60)
  const s = seconds % 60
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${m}:${String(s).padStart(2, '0')}`
}

function parseClipDuration(raw: string | null | undefined): number {
  if (!raw) return 0
  const parts = raw.split(':').map((x) => parseInt(x, 10))
  if (parts.some((n) => isNaN(n))) return 0
  return parts.reduce((acc, n) => acc * 60 + n, 0)
}

export async function searchDailymotion(query: string, limit = 8): Promise<TrailerClip[]> {
  loadDmCache()
  const count = Math.min(20, Math.max(1, limit))
  const key = `${query.trim().toLowerCase()}|${count}`
  const now = Date.now()
  const hit = queryCache.get(key)
  if (hit) {
    const ttl = hit.list.length ? 30 * 60_000 : 3 * 60_000
    if (now - hit.at < ttl) return hit.list
  }
  let list: TrailerClip[] = []
  try {
    const url = `https://api.dailymotion.com/videos?search=${encodeURIComponent(query)}&fields=id,title,description,duration,thumbnail_720_url,language,owner.screenname,owner.verified,views_total&limit=${count}&sort=relevance`
    const data = await fetchJson<{ list?: DmVideo[] }>(url, { timeoutMs: 6000, retries: 1 })
    list = (data.list ?? [])
      .map((v): TrailerClip | null => {
        if (!v.id || !v.title) return null
        const desc = norm(v.description ?? '')
        const creator =
          !v['owner.verified'] &&
          ['youtube', 'youtu be', 'se inscreva', 'inscreva se', 'sininho', 'curta e compartilhe', 'like e compartilhe', 'no canal', 'do canal', 'nosso canal', 'meu canal'].some((x) => desc.includes(x))
        const duration = typeof v.duration === 'number' ? v.duration : 0
        return {
          id: `dm:${v.id}`,
          title: v.title.trim(),
          sourceTitle: v.title.trim(),
          duration: fmtClipDuration(duration),
          durationSeconds: duration,
          poster: v.thumbnail_720_url ?? null,
          source: 'Dailymotion',
          directUrl: null,
          language: v.language ?? null,
          owner: v['owner.screenname'] ?? null,
          verified: v['owner.verified'] === true,
          views: typeof v.views_total === 'number' ? v.views_total : 0,
          spam: creator,
        }
      })
      .filter((c): c is TrailerClip => c != null)
  } catch {
    list = []
  }
  queryCache.set(key, { at: now, list })
  if (queryCache.size > 300) {
    for (const [k, v] of queryCache) if (now - v.at > 6 * 3600_000) queryCache.delete(k)
  }
  saveDmCacheSoon()
  return list
}

/** Id interno "dm:xxxx" → dados para o player incorporado. */
export function dmVideoId(clipId: string): string {
  return clipId.startsWith('dm:') ? clipId.slice(3) : clipId
}

export function dmEmbedUrl(clip: Pick<TrailerClip, 'id'>, opts: { autoplay?: boolean; mute?: boolean; start?: number } = {}): string {
  const p = new URLSearchParams()
  if (opts.autoplay !== false) p.set('autoplay', '1')
  if (opts.mute !== false) p.set('mute', '1')
  p.set('controls', '1')
  p.set('ui-logo', 'false')
  p.set('sharing-enable', 'false')
  p.set('queue-enable', 'false')
  p.set('api', 'postMessage')
  if (opts.start && opts.start > 0) p.set('start', String(Math.round(opts.start)))
  return `https://www.dailymotion.com/embed/video/${encodeURIComponent(dmVideoId(clip.id))}?${p.toString()}`
}

// ---------------------------------------------------------------- pontuação dos clipes

function clipRaw(c: TrailerClip): string {
  return c.sourceTitle ?? c.title
}

/** O título da fonte indica áudio dublado em português? */
export function isDubbed(c: TrailerClip): boolean {
  const t = norm(clipRaw(c))
  return t.includes('dublado') || t.includes('dublada') || t.includes('dublagem') || /\bdub\b/.test(t)
}

/** O título da fonte indica português (dublado, legendado ou produção nacional)? */
export function isPortugueseClip(c: TrailerClip): boolean {
  const lang = (c.language ?? '').toLowerCase()
  if (lang === 'pt' || lang === 'por' || lang === 'pt-br') return true
  const t = norm(clipRaw(c))
  return ['portugues', 'brasil', 'nacional', 'pt br', 'ptbr', 'dublado', 'dublada', 'dublagem', 'legendado', 'legendada'].some((x) => t.includes(x))
}

/** Texto com marcas de espanhol (título, descrição ou idioma declarado). */
export function isSpanishClip(c: TrailerClip): boolean {
  const raw = clipRaw(c).toLowerCase()
  const t = norm(clipRaw(c))
  const esWords = ['tráiler', 'película', 'español', 'versión', 'próximamente', 'estreno', 'doblaje']
  if (/[áéíóúñü]/.test(raw) && esWords.some((x) => raw.includes(x))) return true
  const marks = ['doblado', 'doblada', 'doblaje', 'subtitulado', 'subtitulada', 'castellano', 'latino', 'latina', 'espanol', 'espanola', 'pelicula', 'proximamente', 'estreno', 'solo en cines', 'avance', 'tráiler', 'trailer español', 'en español']
  if (marks.some((x) => t.includes(x))) return true
  return (c.language ?? '').toLowerCase() === 'es' && !isPortugueseClip(c)
}

/**
 * Provavelmente tem áudio em inglês (trailer original/legendado de produção
 * estrangeira). Dublado nunca conta como inglês, mesmo quando o Dailymotion
 * marca o vídeo como `language: en` (caso da AdoroCinema).
 */
export function isEnglishAudio(c: TrailerClip): boolean {
  if (isDubbed(c)) return false
  if (isSpanishClip(c)) return false
  const lang = (c.language ?? '').toLowerCase()
  const t = norm(clipRaw(c))
  if (t.includes('legendado') || t.includes('legendada') || t.includes('original') || t.includes('subtitled')) return true
  if (lang === 'pt' || lang === 'por' || lang === 'pt-br') {
    return !t.includes('nacional') && !t.includes('portugues') && !t.includes('brasil')
  }
  return !['pt', 'por', 'pt-br'].includes(lang)
}

const CLIP_MARKERS = new Set(['trailer', 'teaser', 'avance', 'previa', 'previas', 'dublado', 'dublada', 'dublagem', 'legendado', 'legendada', 'oficial', 'official', 'novo', 'nova', 'final', 'hd', '4k', 'cine', 'cinema', 'estreia', 'assistir', 'online', 'movie', 'filme'])
/** Marcadores que realmente iniciam o rótulo do clipe (o nome do título vem antes). */
const CLIP_HARD_MARKERS = new Set(['trailer', 'teaser', 'avance', 'previa', 'previas', 'dublado', 'dublada', 'dublagem', 'legendado', 'legendada', 'assistir', 'online', 'estreia'])
/** Palavras fracas que podem anteceder o marcador ("Novo Trailer", "Trailer Oficial") e não fazem parte do título. */
const CLIP_WEAK_TAIL = new Set(['novo', 'nova', 'final', 'oficial', 'official', 'hd', '4k', 'dublado', 'dublada', 'dublagem', 'legendado', 'legendada'])
const CLIP_EXTRA = new Set(['temporada', 'season', 'parte', 'part', 'capitulo', 'chapter', 'episodio', 'episode', 'volume', 'vol', 'nova', 'novo', 'new', 'oficial', 'official', 'final', 'hd', '4k', 'dublado', 'legendado', 'l', 'e'])
const CLIP_ARTICLES = new Set(['the', 'a', 'o', 'os', 'as', 'um', 'uma'])
const CLIP_PART_WORDS = new Set(['parte', 'part', 'chapter', 'capitulo', 'volume', 'vol'])
const CLIP_PART_RE = /\b(?:parte|part|chapter|capitulo|volume|vol)\s+(\d{1,2})\b/

const CLIP_BAD = [
  'resumo', 'explicado', 'parodia', 'fan made', 'fanmade', 'review', 'analise', 'react', 'reaction', 'reagindo', 'reacao', 'gameplay', 'melhores momentos',
  'teoria', 'curiosidades', 'erros de', 'making of', 'bastidores', 'entrevista', 'podcast', 'ao vivo', 'trailer fals', 'filme completo', 'full movie', 'compilado',
  'compilation', 'episodio completo', 'episodios completos',
  'data de estreia', 'data de lancamento', 'estreia dia', 'estreia em', 'chega dia', 'chega aos cinemas', 'chega ao streaming',
  'somente nos cinemas', 'so nos cinemas', 'apenas nos cinemas', 'vinheta', 'chamada oficial', 'divulgacao', 'teaser de data', 'date announcement',
  'contagem regressiva', 'countdown', 'comunicado', 'release date',
  'se inscreva', 'inscreva se', 'deixe seu like', 'deixa seu like', 'deixe o like', 'da um like', 'curta e compartilhe', 'like e compartilhe', 'compartilhe o video',
  'ative o sininho', 'sininho', 'notificacoes', 'no canal', 'do canal', 'nosso canal', 'meu canal', 'youtube', 'youtuber', 'top 10', 'top10', 'assistir online',
  'como baixar', 'tutorial', 'dublado completo', 'trailer completo',
]
const CLIP_BAD_WORDS = /\b(?:spot|spots|promo|promos|promocao|promocional|comercial|propaganda|anuncio|anuncios|vinheta|contagem\s+regressiva|countdown|em\s+breve|dia\s+\d{1,2}|\d{1,2}\s+(?:de\s+)?[a-z]+\s+(?:no|nos|nas|em|de)\s+(?:streaming|cinemas|cinema|tv)|disponivel\s+(?:dia|em|a\s+partir|no|na)|assista\s+(?:dia|em|a\s+partir)|coming\s+soon|somente\s+em|apenas\s+em)\b/
const CLIP_GOOD_CHANNELS = ['adorocinema', 'filmow', 'ingresso', 'cinemark', 'kinoplex', 'warner', 'disney', 'marvel', 'paramount', 'universal', 'sony', 'netflix', 'amazon', 'prime video', 'globoplay', 'telecine', 'hbo', 'max', 'star', 'fox', 'apple tv', 'lionsgate', 'dreamworks', 'pixar', 'dc', 'studiocanal', 'imagem filmes', 'paris filmes', 'diamond films', 'galeria distribuidora', 'sinister', 'playarte', 'globo', 'cinephile', 'portal de filmes', 'tomatazos']

/**
 * Nome que vem antes de "Trailer/Teaser/Dublado..." no título do vídeo.
 * Corta no primeiro marcador forte, para títulos como "Um Novo Dia" ou
 * "Destino Final" não perderem palavras que também são marcadores fracos.
 */
function clipBaseTokens(raw: string, year: string | null): string[][] {
  const ts = clipTokens(raw)
  const clean = (list: string[]) => (year ? list.filter((t) => t !== year) : list)
  const out: string[][] = []
  const push = (list: string[]) => {
    if (!list.length) return
    const k = list.join(' ')
    if (!out.some((x) => x.join(' ') === k)) out.push(list)
  }
  const cut = ts.findIndex((t) => CLIP_HARD_MARKERS.has(t))
  if (cut > 0) {
    const head = clean(ts.slice(0, cut))
    push(head)
    let end = head.length
    while (end > 0 && CLIP_WEAK_TAIL.has(head[end - 1])) end--
    if (end > 0 && end < head.length) push(head.slice(0, end))
  } else if (cut === -1) {
    push(clean(ts))
  }
  if (!out.length) {
    let i = 0
    while (i < ts.length) {
      const tok = ts[i]
      const n = /^\d+$/.test(tok) ? parseInt(tok, 10) : NaN
      if (CLIP_MARKERS.has(tok) || (n >= 1 && n <= 9)) i++
      else break
    }
    push(clean(ts.slice(i)))
  }
  return out
}

/** Chave do título do trailer (sem marcadores como "trailer dublado", "4K"...). */
export function clipTitleKey(c: TrailerClip): string {
  const base = clipBaseTokens(clipRaw(c), null)[0] ?? clipTokens(clipRaw(c))
  return base.join(' ')
}

/** Assinatura para não repetir o mesmo trailer vindo de canais/IDs diferentes. */
export function clipSignature(c: TrailerClip): string {
  const title = clipTitleKey(c)
  const d = c.durationSeconds
  const bucket = d > 0 ? Math.round(d / 5) : 0
  return `${title}|${bucket}`
}

function dedupeClips(list: TrailerClip[]): TrailerClip[] {
  const seenId = new Set<string>()
  const seenSig = new Set<string>()
  const out: TrailerClip[] = []
  for (const c of list) {
    if (seenId.has(c.id)) continue
    const sig = clipSignature(c)
    if (seenSig.has(sig)) continue
    seenId.add(c.id)
    seenSig.add(sig)
    out.push(c)
  }
  return out
}

function clipAliasVariants(aliases: string[]): string[][] {
  const out: string[][] = []
  const seen = new Set<string>()
  for (const a of aliases) {
    const toks = clipTokens(a)
    if (!toks.length) continue
    const list: string[][] = [toks]
    if (toks.length > 1 && CLIP_ARTICLES.has(toks[0])) list.push(toks.slice(1))
    for (const v of list) {
      const k = v.join(' ')
      if (k && !seen.has(k)) {
        seen.add(k)
        out.push(v)
      }
    }
  }
  return out.sort((a, b) => b.length - a.length)
}

function sameTokens(a: string[], b: string[]): boolean {
  return a.length === b.length && a.every((x, i) => x === b[i])
}

/** 100 = nome do vídeo é exatamente o título; 80 = título + temporada/parte/ligação. */
function clipBaseMatch(alias: string[], base: string[], isSeries: boolean): number {
  if (!alias.length || !base.length) return 0
  if (sameTokens(base, alias)) return 100
  if (base.length > alias.length && alias.every((x, i) => base[i] === x)) {
    const extra = base.slice(alias.length)
    if (isSeries || extra.every((x) => CLIP_EXTRA.has(x))) return 80
  }
  return 0
}

export function clipMatch(aliases: string[], c: TrailerClip, isSeries: boolean, year: string | null): number {
  const variants = clipAliasVariants(aliases)
  if (!variants.length) return 0
  let best = 0
  for (const base of clipBaseTokens(clipRaw(c), year)) {
    for (const v of variants) {
      const s = clipBaseMatch(v, base, isSeries)
      if (s > best) best = s
      if (best === 100) return 100
    }
  }
  return best
}

function clipExpectedPart(aliases: string[]): number {
  const toks = clipTokens(aliases[0] ?? '')
  for (let i = 0; i < toks.length; i++) {
    if (CLIP_PART_WORDS.has(toks[i]) && i + 1 < toks.length) {
      const n = /^\d+$/.test(toks[i + 1]) ? parseInt(toks[i + 1], 10) : NaN
      if (n >= 1 && n <= 20) return n
    }
  }
  const lastTok = toks[toks.length - 1] ?? ''
  const last = /^\d+$/.test(lastTok) ? parseInt(lastTok, 10) : NaN
  return last >= 2 && last <= 20 ? last : 1
}

function clipResultPart(title: string): number | null {
  const t = clipTokens(title).join(' ')
  const m = CLIP_PART_RE.exec(t)
  return m ? parseInt(m[1], 10) : null
}

function clipYearMismatch(c: TrailerClip, year: string | null): boolean {
  if (!year || year.length !== 4) return false
  const years = clipRaw(c).match(/\b(?:19|20)\d{2}\b/g)
  if (!years || !years.length) return false
  return !years.includes(year)
}

/** Título do vídeo indica anúncio/data/vinheta em vez de trailer puro? */
export function isPromoOrAnnouncement(c: TrailerClip): boolean {
  const t = norm(clipRaw(c))
  if (CLIP_BAD.some((x) => t.includes(x))) return true
  return CLIP_BAD_WORDS.test(t)
}

/** O resultado realmente é trailer do título pedido (e não resumo, reação, sequência ou outro filme)? */
export function clipRelevant(aliases: string[], c: TrailerClip, year: string | null = null, isSeries = false): boolean {
  const raw = clipRaw(c)
  const t = norm(raw)
  if (c.spam) return false
  if (isPromoOrAnnouncement(c)) return false
  if (!(t.includes('trailer') || t.includes('teaser') || t.includes('avance') || t.includes('previa') || t.includes('previas'))) return false
  if (c.durationSeconds > 0 && (c.durationSeconds < 12 || c.durationSeconds > 360)) return false
  const owner = norm(c.owner ?? '')
  const trusted = owner.length > 0 && CLIP_GOOD_CHANNELS.some((x) => owner.includes(x))
  if (c.source === 'Dailymotion' && !c.verified && !trusted && c.views < 200 && !(t.includes('oficial') || t.includes('official'))) return false
  if (!isSeries && clipYearMismatch(c, year)) return false
  if (clipMatch(aliases, c, isSeries, year) <= 0) return false
  if (!isSeries) {
    const exp = clipExpectedPart(aliases)
    const got = clipResultPart(raw)
    if (got != null && got !== exp) return false
  }
  return true
}

/** Nota do clipe: dublado > legendado, oficial/verificado, trailer principal, audiência e duração. */
export function clipScore(c: TrailerClip, aliases: string[], year: string | null, isSeries: boolean): number {
  const raw = clipRaw(c)
  const t = norm(raw)
  const lang = (c.language ?? '').toLowerCase()
  let s = 0
  if (isDubbed(c)) s += 180
  else {
    if (isPortugueseClip(c)) s += 48
    if (t.includes('legendado') || t.includes('legendada') || t.includes('sub ')) s += 22
    if (t.includes('original')) s -= 12
  }
  if (lang === 'pt' || lang === 'por' || lang === 'pt-br') s += 12
  if (isSpanishClip(c)) s -= 160
  else if (['es', 'fr', 'it', 'de', 'ja', 'ko', 'ru', 'ar'].includes(lang)) s -= 90
  if (t.includes('oficial') || t.includes('official')) s += 12
  if (c.verified) s += 90
  const owner = norm(c.owner ?? '')
  if (owner && CLIP_GOOD_CHANNELS.some((x) => owner.includes(x))) s += 60
  if (c.views >= 100_000) s += 30
  else if (c.views >= 10_000) s += 18
  else if (c.views >= 1_000) s += 8
  else if (c.views >= 1 && c.views < 100) s -= 25
  if (t.includes('trailer oficial') || t.includes('teaser oficial') || t.includes('official trailer') || t.includes('official teaser')) s += 22
  if (t.includes('trailer')) s += 10
  if (/\bteaser\b/.test(t)) s -= 20
  if (/\btrailer\s*(?:#|n[ºo°]?\.?\s*)?[2-9]\b/.test(t)) s -= 10
  if (/\b(?:trailer|teaser)\s+(?:final|oficial|oficial dublado|dublado)\b/.test(t)) s += 10
  if (year && t.includes(year)) s += 16
  const match = clipMatch(aliases, c, isSeries, year)
  if (match === 100) {
    const longest = Math.max(1, ...aliases.map((a) => clipTokens(a).length))
    s += 78 + Math.min(20, longest * 4)
  } else if (match > 0) s += 50
  if (/\b(?:4k|uhd|hd|1080p|fullhd|full hd|ultra hd|alta qualidade|qualidade maxima)\b/.test(t)) s += 18
  const d = c.durationSeconds
  if (d >= 45 && d <= 210) s += 24
  else if (d >= 30 && d <= 240) s += 20
  else if (d >= 241 && d <= 330) s += 4
  else if (d > 360) s -= 60
  else if (d >= 1 && d <= 29) s += 2
  return s
}

// ---------------------------------------------------------------- aliases em português

const TITLES_KEY = 'netcine_titles_v3::'

/** Nome original + tradução/aliases em português (para buscar trailers dublados). */
export async function titleAliases(m: Pick<Meta, 'name'>): Promise<string[]> {
  const clean = m.name.trim()
  if (!clean) return []
  const key = TITLES_KEY + norm(clean)
  const known = titleSearchNames(clean)
  // Aliases conhecidos (ex.: Homem-Aranha ↔ Spider-Man, Duna ↔ Dune) vêm antes do cache.
  if (known.length > 1) return known.slice(0, 4)
  let cached: string[] | null = null
  try {
    cached = JSON.parse(localStorage.getItem(key) || 'null') as string[] | null
  } catch {
    cached = null
  }
  if (Array.isArray(cached) && cached.length) return [...new Set([...known, ...cached])]
  const out = new Set<string>(known)
  if (looksEnglish(clean)) {
    const tr = cachedTranslation(clean) ?? (await Promise.race([translateNow(clean), new Promise<string>((r) => setTimeout(() => r(''), 2500))]))
    if (tr && tr.length >= 2 && tr.length <= 90 && norm(tr) !== norm(clean)) out.add(tr.trim())
  }
  const list = [...out].slice(0, 5)
  try {
    localStorage.setItem(key, JSON.stringify(list))
    // Cache por título cresce sem limite: mantém no máximo ~350 chaves antigas.
    const prefix = TITLES_KEY
    const keys: string[] = []
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i)
      if (k && k.startsWith(prefix) && k !== key) keys.push(k)
    }
    if (keys.length > 350) {
      for (const k of keys.slice(0, keys.length - 350)) localStorage.removeItem(k)
    }
  } catch {
    /* sem espaço */
  }
  return list
}

// ---------------------------------------------------------------- listas de clipes

function yearOf(m: Pick<Meta, 'releaseInfo'>): string | null {
  const y = m.releaseInfo?.trim().slice(0, 4) ?? ''
  return /^\d{4}$/.test(y) ? y : null
}

export function labelClips(list: TrailerClip[]): TrailerClip[] {
  return list.map((c, i) => ({
    ...c,
    title: i === 0 ? 'Trailer oficial' : `Trailer ${i + 1}`,
    season: null,
  }))
}

const searchGate = (() => {
  let active = 0
  const waiters: (() => void)[] = []
  const max = 8
  return async function run<T>(fn: () => Promise<T>): Promise<T> {
    if (active >= max) await new Promise<void>((r) => waiters.push(r))
    active++
    try {
      return await fn()
    } finally {
      active--
      waiters.shift()?.()
    }
  }
})()

const dmSearch = (q: string, limit = 8): Promise<TrailerClip[]> => searchGate(() => searchDailymotion(q, limit))

function rankedRelevant(aliases: string[], year: string | null, isSeries: boolean, raw: TrailerClip[]): TrailerClip[] {
  const relevant = raw
    .filter((c) => c.id && !isSpanishClip(c) && clipRelevant(aliases, c, year, isSeries))
    .sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries))
  // Ordena antes de deduplicar para nunca descartar a versão dublada em favor da legendada.
  return dedupeClips(relevant)
}

function isPortugueseSubbed(c: TrailerClip): boolean {
  const t = norm(clipRaw(c))
  return t.includes('legendado') || t.includes('legendada') || t.includes('subtitulado') || t.includes('vose')
}

/**
 * Mantém só o que tem áudio dublado ou, quando não há dublado, o que está em
 * português (áudio nacional ou trailer legendado em pt-BR). Trailer só com
 * áudio em inglês fica de fora para não aparecer no lugar de um dublado.
 */
function bestLanguageClips(list: TrailerClip[]): TrailerClip[] {
  const dubbed = list.filter(isDubbed)
  if (dubbed.length) return dubbed
  const ptAudio = list.filter((c) => !isEnglishAudio(c) && !isSpanishClip(c) && !isPortugueseSubbed(c))
  if (ptAudio.length) return ptAudio
  return list.filter((c) => isPortugueseSubbed(c) && !isSpanishClip(c))
}

/**
 * Busca rápida (detalhes e feed de clipes): procura primeiro em português; se
 * houver trailer dublado, ele já lidera a lista. Legendado/outros idiomas ficam
 * no fim, quando existem.
 */
export async function quickTrailerList(m: Meta, preAliases?: string[]): Promise<TrailerClip[]> {
  if (!m.name.trim()) return []
  const isSeries = m.type === 'series'
  const year = yearOf(m)
  const aliases = preAliases ?? (await titleAliases(m).catch(() => [m.name]))
  const aliasNames = aliases.slice(1).filter((a) => norm(a) !== norm(m.name)).slice(0, 2)
  const firstQueries = [`${m.name} trailer dublado`, ...aliasNames.slice(0, 1).map((a) => `${a} trailer dublado`)]
  const first = (await Promise.all(firstQueries.map((q) => dmSearch(q, 6).catch(() => [] as TrailerClip[])))).flat()
  let list = rankedRelevant(aliases, year, isSeries, first)
  // Se já achou dublado, não precisa gastar outras buscas.
  if (!list.some(isDubbed)) {
    const extraQueries = [`${m.name} trailer oficial`, `${m.name} trailer legendado`, ...aliasNames.map((a) => `${a} trailer`)]
    const extra = (await Promise.all(extraQueries.slice(0, 4).map((q) => dmSearch(q, 6).catch(() => [] as TrailerClip[])))).flat()
    list = rankedRelevant(aliases, year, isSeries, [...first, ...extra])
  }
  const dubbed = bestLanguageClips(list)
  return labelClips(dubbed.slice(0, 3))
}

function mentionsSeason(title: string, season: number): boolean {
  const t = norm(title)
  if (t.includes(`temporada ${season}`) || t.includes(`season ${season}`) || t.includes(`${season}a`) || t.includes(`${season} temporada`)) return true
  return new RegExp(`\\bt${season}\\b`).test(t) || new RegExp(`\\bs0?${season}\\b`).test(t)
}

function seasonsOf(m: Meta): number[] {
  return [...new Set(m.videos.filter((v) => v.season > 0 && v.episode > 0).map((v) => v.season))].sort((a, b) => a - b)
}

/**
 * Lista completa de trailers: oficial dublado, extras dublados, por temporada
 * (séries) e depois legendados/outros idiomas. Usada na tela de detalhes e no player.
 */
export async function buildTrailerList(m: Meta): Promise<TrailerClip[]> {
  if (!m.name.trim()) return []
  const isSeries = m.type === 'series'
  const year = yearOf(m)
  const aliases = await Promise.race([titleAliases(m).catch(() => [m.name]), new Promise<string[]>((r) => setTimeout(() => r([m.name]), 3000))])
  const ptName = aliases.slice(1).find((a) => norm(a) !== norm(m.name))
  const seasons = isSeries ? seasonsOf(m).slice(0, 8) : []

  const queries: { q: string; season: number | null }[] = []
  const add = (q: string, season: number | null) => {
    if (!queries.some((x) => x.q === q && x.season === season)) queries.push({ q, season })
  }
  if (seasons.length > 1) {
    for (const s of seasons) {
      add(`${m.name} temporada ${s} trailer dublado`, s)
      if (ptName) add(`${ptName} temporada ${s} trailer dublado`, s)
    }
  }
  add(`${m.name} trailer dublado`, null)
  aliases.slice(1).slice(0, 3).forEach((a) => add(`${a} trailer dublado`, null))
  add(`${m.name} trailer legendado`, null)
  if (ptName) add(`${ptName} trailer legendado`, null)
  add(`${m.name} trailer oficial`, null)

  const results = await mapLimit(queries.slice(0, 14), 6, async (x) => ({ ...x, clips: await dmSearch(x.q, 8).catch(() => [] as TrailerClip[]) }))

  const seasonClips = new Map<number, TrailerClip[]>()
  const addSeasonClip = (s: number, c: TrailerClip) => {
    const list = seasonClips.get(s) ?? []
    if (list.length < 3 && !list.some((x) => x.id === c.id || clipSignature(x) === clipSignature(c))) list.push(c)
    seasonClips.set(s, list)
  }
  const generic: TrailerClip[] = []
  for (const { season, clips } of results) {
    const ranked = [...clips].sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries))
    for (const c of ranked) {
      if (isSpanishClip(c) || !clipRelevant(aliases, c, year, isSeries)) continue
      const title = c.sourceTitle ?? c.title
      if (season != null) {
        if (mentionsSeason(title, season)) addSeasonClip(season, c)
        else {
          const other = seasons.find((s) => s !== season && mentionsSeason(title, s))
          if (other != null) addSeasonClip(other, c)
          else generic.push(c)
        }
      } else if (isSeries && seasons.length > 1) {
        const matched = seasons.find((s) => mentionsSeason(title, s))
        if (matched != null) addSeasonClip(matched, c)
        else generic.push(c)
      } else generic.push(c)
    }
  }

  const final = new Map<string, TrailerClip>()
  const usedSigs = new Set<string>()
  const put = (c: TrailerClip, label: string, season: number | null = null) => {
    if (final.size >= 24 || final.has(c.id)) return false
    const sig = clipSignature(c)
    if (usedSigs.has(sig)) return false
    usedSigs.add(sig)
    final.set(c.id, { ...c, title: label, season })
    return true
  }
  const rankedGeneric = bestLanguageClips(rankedRelevant(aliases, year, isSeries, generic))
  const main = rankedGeneric[0]
  if (main) put(main, 'Trailer oficial')

  for (const s of [...seasonClips.keys()].sort((a, b) => a - b)) {
    const sorted = bestLanguageClips((seasonClips.get(s) ?? [])
      .filter((c, i, arr) => arr.findIndex((x) => x.id === c.id) === i)
      .sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries)))
      .slice(0, 3)
    let n = 0
    for (const c of sorted) {
      const label = sorted.length === 1 ? `Temporada ${s}` : `Temporada ${s} · ${n + 1}`
      if (put(c, label, s)) n++
    }
  }

  let extras = 0
  for (const c of rankedGeneric) {
    if (final.size >= 24 || extras >= 10) break
    if (c.id === main?.id || final.has(c.id)) continue
    extras++
    put(c, extras === 1 ? 'Trailer 2' : `Trailer ${extras + 1}`)
  }
  return [...final.values()]
}

// ---------------------------------------------------------------- feed de clipes

/** Destaques pedidos: famosos e lançamentos primeiro, sempre com trailer dublado se existir. */
const FEATURED: { name: string; type: string; queries: string[] }[] = [
  { name: 'Vingadores: Doutor Destino', type: 'movie', queries: ['Vingadores Doutor Destino trailer dublado', 'Vingadores Doutor Destino trailer oficial dublado', 'Avengers Doomsday trailer dublado'] },
  { name: 'Homem-Aranha: Um Novo Dia', type: 'movie', queries: ['Homem-Aranha Um Novo Dia trailer dublado', 'Homem-Aranha: Um Novo Dia trailer oficial dublado', 'Homem-Aranha trailer dublado'] },
  { name: 'La Casa de Papel', type: 'series', queries: ['La Casa de Papel trailer dublado', 'La Casa de Papel Berlim trailer dublado'] },
  { name: 'Round 6', type: 'series', queries: ['Round 6 trailer dublado', 'Round 6 temporada final trailer dublado'] },
  { name: 'Stranger Things', type: 'series', queries: ['Stranger Things trailer dublado', 'Stranger Things 5 trailer dublado'] },
  { name: 'Duna: Parte 3', type: 'movie', queries: ['Duna Parte 3 trailer dublado', 'Duna Parte Três trailer oficial dublado', 'Duna Parte 2 trailer dublado'] },
  { name: 'Deadpool & Wolverine', type: 'movie', queries: ['Deadpool Wolverine trailer dublado', 'Deadpool & Wolverine trailer oficial dublado'] },
  { name: 'Wandinha', type: 'series', queries: ['Wandinha trailer dublado', 'Wandinha 2 temporada trailer dublado'] },
]

function syntheticMeta(name: string, type: string, poster: string | null): Meta {
  return { id: `clip:${norm(name).replace(/ /g, '-')}`, type, name, poster, background: poster, genres: [], videos: [], cast: [] }
}

// ---------------------------------------------------------------- cache do feed

const FEED_CACHE_KEY = 'netcine_clip_feed_v2'
const FEED_FRESH_MS = 30 * 60_000
const FEED_MAX_AGE_MS = 12 * 3600_000

export interface CachedClipFeed {
  items: ClipFeedItem[]
  fresh: boolean
}

/** Último feed salvo no aparelho: abre a aba Clipes na hora, mesmo antes da rede. */
export function readClipFeedCache(): CachedClipFeed | null {
  try {
    const raw = localStorage.getItem(FEED_CACHE_KEY)
    if (!raw) return null
    const obj = JSON.parse(raw) as { at?: number; items?: ClipFeedItem[] }
    if (!obj || typeof obj.at !== 'number' || !Array.isArray(obj.items) || !obj.items.length) return null
    const age = Date.now() - obj.at
    if (age < 0 || age > FEED_MAX_AGE_MS) return null
    const items = obj.items.filter(
      (it) => it && it.meta && typeof it.meta.id === 'string' && typeof it.meta.name === 'string' && it.clip && typeof it.clip.id === 'string' && typeof it.clip.title === 'string',
    ).slice(0, 40)
    if (!items.length) return null
    return { items, fresh: age < FEED_FRESH_MS }
  } catch {
    return null
  }
}

function saveClipFeedCache(items: ClipFeedItem[]): void {
  if (!items.length) return
  try {
    localStorage.setItem(FEED_CACHE_KEY, JSON.stringify({ at: Date.now(), items: items.slice(0, 40) }))
  } catch {
    /* cota cheia: segue sem cache */
  }
}

export interface ClipFeedProgress {
  items: ClipFeedItem[]
  done: boolean
}

/**
 * Monta o feed de clipes: primeiro os destaques famosos/lançamentos, depois
 * títulos ranqueados pelo gosto e pelo que está sendo assistido agora. Emite a
 * lista parcial a cada trailer encontrado.
 */
export async function buildClipFeed(
  poolArg: Meta[] | (() => Meta[]),
  user: import('./types').UserData,
  emit: (progress: ClipFeedProgress) => void,
  signal?: AbortSignal,
): Promise<void> {
  const readPool = typeof poolArg === 'function' ? poolArg : () => poolArg
  const items: ClipFeedItem[] = []
  const usedMeta = new Set<string>()
  const usedNames = new Set<string>()
  const usedClipIds = new Set<string>()
  const usedSigs = new Set<string>()
  const usedTitleKeys = new Set<string>()
  const push = (item: ClipFeedItem) => {
    if (signal?.aborted) return
    items.push(item)
    emit({ items: [...items], done: false })
  }
  const unavailable = (c: TrailerClip) => usedClipIds.has(c.id) || usedSigs.has(clipSignature(c)) || usedTitleKeys.has(clipTitleKey(c))
  const markClip = (c: TrailerClip) => {
    usedClipIds.add(c.id)
    usedSigs.add(clipSignature(c))
    usedTitleKeys.add(clipTitleKey(c))
  }

  // 1) Destaques famosos/lançamentos: já aparecem sem esperar os catálogos da tela inicial.
  await mapLimit(FEATURED, 4, async (f) => {
    if (signal?.aborted) return
    try {
      const nameN = norm(f.name)
      const pool = readPool()
      const poolHit = pool.find((m) => {
        const n = norm(m.name)
        return n === nameN || n.startsWith(nameN) || (n.length >= 8 && nameN.startsWith(n))
      })
      const baseName = poolHit?.name ?? f.name
      const names = [f.name, baseName, poolHit?.name].filter((x): x is string => !!x)
      if (names.some((n) => usedNames.has(norm(n)))) return
      const aliases = [...new Set(names.map((n) => n.trim()))]
      if (norm(baseName) !== nameN) aliases.push(f.name)
      if (nameN.includes('vingadores') && (nameN.includes('doutor destino') || nameN.includes('doomsday'))) {
        aliases.push('Vingadores Doomsday', 'Avengers Doomsday', 'Vingadores: Doutor Destino')
      }
      // Destaque só usa o trailer do próprio título (nunca outra obra da franquia).
      const isSeries = (poolHit?.type ?? f.type) === 'series'
      const year = poolHit ? yearOf(poolHit) : null
      const lists = await Promise.all(f.queries.slice(0, 3).map((q) => dmSearch(q, 8).catch(() => [] as TrailerClip[])))
      const relevant = lists
        .flat()
        .filter((c) => !isSpanishClip(c) && clipRelevant(aliases, c, isSeries ? null : year, isSeries))
        .sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries))
      const clips = dedupeClips(relevant)
        .filter((c) => !unavailable(c))
      if (!clips.length || signal?.aborted) return
      const clip = bestLanguageClips(clips)[0]
      if (!clip) return
      markClip(clip)
      names.forEach((n) => {
        titleSearchNames(n).forEach((x) => usedNames.add(norm(x)))
        usedNames.add(norm(n))
      })
      const meta = poolHit ?? syntheticMeta(baseName, f.type, clip.poster ?? null)
      if (usedMeta.has(meta.id)) return
      usedMeta.add(meta.id)
      push({ meta, clip: { ...clip, title: 'Trailer oficial' }, dubbed: isDubbed(clip) })
    } catch {
      /* destaque indisponível no momento */
    }
  })

  // 2) Feed personalizado: famosos/lançamentos + o que está sendo assistido + parecidos.
  // Se a tela inicial ainda não trouxe o pool, espera um pouco (os destaques já estão na tela).
  let pool = readPool()
  if (!pool.length && !signal?.aborted) {
    const start = Date.now()
    await new Promise<void>((resolve) => {
      const timer = window.setInterval(() => {
        if (signal?.aborted || readPool().length > 0 || Date.now() - start > 4500) {
          window.clearInterval(timer)
          resolve()
        }
      }, 100)
    })
    pool = readPool()
  }
  const curated = curatedFeed(pool, user, 22)
  await mapLimit(curated, 5, async (m) => {
    if (signal?.aborted) return
    if (usedMeta.has(m.id) || usedNames.has(norm(m.name))) return
    try {
      const list = await quickTrailerList(m)
      if (!list.length || signal?.aborted) return
      // Outro destaque pode ter entrado enquanto esta busca rodava.
      if (usedMeta.has(m.id) || usedNames.has(norm(m.name))) return
      const clip = list.find((c) => !unavailable(c) && (isDubbed(c) || !isEnglishAudio(c)))
      if (!clip) return
      // Evita trailers do mesmo título que já entraram por outro destaque.
      if (usedMeta.has(m.id) || usedNames.has(norm(m.name)) || unavailable(clip)) return
      markClip(clip)
      usedMeta.add(m.id)
      usedNames.add(norm(m.name))
      push({ meta: m, clip, dubbed: isDubbed(clip) })
    } catch {
      /* próximo */
    }
  })
  if (signal?.aborted) return
  saveClipFeedCache(items)
  emit({ items: [...items], done: true })
}

let prefetchStarted = false

/** Aquece em segundo plano as buscas dos destaques (para a aba Clipes abrir na hora). */
export async function prefetchClipFeed(): Promise<void> {
  if (prefetchStarted) return
  prefetchStarted = true
  const queries = [...new Set(FEATURED.flatMap((f) => f.queries))]
  await mapLimit(queries, 5, async (q) => {
    await dmSearch(q, 8).catch(() => [] as TrailerClip[])
  })
}

export { parseClipDuration, dedupeClips }
