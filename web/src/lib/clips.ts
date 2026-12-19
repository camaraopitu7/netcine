import type { Addon, ClipFeedItem, Meta, TrailerClip } from './types'
import { fetchJson } from './http'
import { translateNow, cachedTranslation } from './translate'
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

const queryCache = new Map<string, { at: number; list: TrailerClip[] }>()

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
  const count = Math.min(20, Math.max(1, limit))
  const key = `${query.trim().toLowerCase()}|${count}`
  const now = Date.now()
  const hit = queryCache.get(key)
  if (hit) {
    const ttl = hit.list.length ? 20 * 60_000 : 3 * 60_000
    if (now - hit.at < ttl) return hit.list
  }
  let list: TrailerClip[] = []
  try {
    const url = `https://api.dailymotion.com/videos?search=${encodeURIComponent(query)}&fields=id,title,description,duration,thumbnail_720_url,language,owner.screenname,owner.verified,views_total&limit=${count}&sort=relevance`
    const data = await fetchJson<{ list?: DmVideo[] }>(url, { timeoutMs: 6500, retries: 1 })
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
    for (const [k, v] of queryCache) if (now - v.at > 30 * 60_000) queryCache.delete(k)
  }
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
function isSpanishClip(c: TrailerClip): boolean {
  const raw = clipRaw(c).toLowerCase()
  const t = norm(clipRaw(c))
  const esWords = ['tráiler', 'película', 'español', 'versión', 'próximamente', 'estreno', 'doblaje']
  if (/[áéíóúñü]/.test(raw) && esWords.some((x) => raw.includes(x))) return true
  const marks = ['doblado', 'doblada', 'doblaje', 'subtitulado', 'subtitulada', 'castellano', 'latino', 'latina', 'espanol', 'espanola', 'pelicula', 'proximamente', 'estreno', 'solo en cines', 'avance']
  if (marks.some((x) => t.includes(x))) return true
  return (c.language ?? '').toLowerCase() === 'es' && !isPortugueseClip(c)
}

const CLIP_MARKERS = new Set(['trailer', 'teaser', 'avance', 'previa', 'previas', 'dublado', 'dublada', 'dublagem', 'legendado', 'legendada', 'oficial', 'official', 'novo', 'nova', 'final', 'hd', '4k', 'cine', 'cinema', 'estreia', 'assistir', 'online', 'movie', 'filme'])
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
const CLIP_GOOD_CHANNELS = ['adorocinema', 'filmow', 'ingresso', 'cinemark', 'kinoplex', 'warner', 'disney', 'marvel', 'paramount', 'universal', 'sony', 'netflix', 'amazon', 'prime video', 'globoplay', 'telecine', 'hbo', 'max', 'star', 'fox', 'apple tv', 'lionsgate', 'dreamworks', 'pixar', 'dc', 'studiocanal', 'imagem filmes', 'paris filmes', 'diamond films', 'galeria distribuidora', 'sinister', 'playarte', 'globo']

/** Nome que vem antes de "Trailer/Teaser/Dublado..." no título do vídeo. */
function clipBaseTokens(raw: string, year: string | null): string[][] {
  const ts = clipTokens(raw)
  let cut = ts.length
  for (let i = 0; i < ts.length; i++) {
    if (CLIP_MARKERS.has(ts[i])) {
      cut = i
      break
    }
  }
  const clean = (list: string[]) => (year ? list.filter((t) => t !== year) : list)
  const out: string[][] = []
  const head = clean(ts.slice(0, cut))
  if (head.length) out.push(head)
  if (!head.length) {
    let i = 0
    while (i < ts.length) {
      const tok = ts[i]
      const n = /^\d+$/.test(tok) ? parseInt(tok, 10) : NaN
      if (CLIP_MARKERS.has(tok) || (n >= 1 && n <= 9)) i++
      else break
    }
    const tail = clean(ts.slice(i))
    if (tail.length) out.push(tail)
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
  if (c.source === 'Dailymotion' && !c.verified && c.views >= 1 && c.views <= 199 && !(t.includes('oficial') || t.includes('official'))) return false
  if (!isSeries && clipYearMismatch(c, year)) return false
  if (clipMatch(aliases, c, isSeries, year) <= 0) return false
  if (!isSeries) {
    const exp = clipExpectedPart(aliases)
    const got = clipResultPart(raw)
    if (got != null && got !== exp) return false
  }
  return true
}

/** 100 = nome do vídeo é exatamente o título; nota: dublado > legendado, oficial/verificado, audiência e duração. */
export function clipScore(c: TrailerClip, aliases: string[], year: string | null, isSeries: boolean): number {
  const raw = clipRaw(c)
  const t = norm(raw)
  const lang = (c.language ?? '').toLowerCase()
  let s = 0
  if (isDubbed(c)) s += 160
  else {
    if (isPortugueseClip(c)) s += 48
    if (t.includes('legendado') || t.includes('legendada') || t.includes('sub ')) s += 22
  }
  if (lang === 'pt' || lang === 'por' || lang === 'pt-br') s += 12
  if (isSpanishClip(c)) s -= 160
  else if (['es', 'fr', 'it', 'de', 'ja', 'ko', 'ru', 'ar'].includes(lang)) s -= 90
  if (t.includes('oficial') || t.includes('official')) s += 8
  if (c.verified) s += 90
  const owner = norm(c.owner ?? '')
  if (owner && CLIP_GOOD_CHANNELS.some((x) => owner.includes(x))) s += 60
  if (c.views >= 100_000) s += 30
  else if (c.views >= 10_000) s += 18
  else if (c.views >= 1_000) s += 8
  else if (c.views >= 1 && c.views < 100) s -= 25
  if (t.includes('trailer oficial') || t.includes('teaser oficial') || t.includes('official trailer') || t.includes('official teaser')) s += 20
  if (year && t.includes(year)) s += 16
  const match = clipMatch(aliases, c, isSeries, year)
  if (match === 100) {
    const longest = Math.max(1, ...aliases.map((a) => clipTokens(a).length))
    s += 78 + Math.min(20, longest * 4)
  } else if (match > 0) s += 50
  if (/\b(?:4k|uhd|hd|1080p|fullhd|full hd|ultra hd|alta qualidade|qualidade maxima)\b/.test(t)) s += 18
  if (t.includes('trailer final') || t.includes('trailer oficial dublado') || t.includes('trailer oficial') || t.includes('official trailer')) s += 12
  const d = c.durationSeconds
  if (d >= 45 && d <= 210) s += 24
  else if (d >= 30 && d <= 240) s += 20
  else if (d >= 241 && d <= 330) s += 4
  else if (d > 360) s -= 60
  else if (d >= 1 && d <= 29) s += 2
  return s
}

// ---------------------------------------------------------------- aliases em português

const TITLES_KEY = 'netcine_titles_v1::'

/** Nome original + tradução em português (quando o título parece inglês). */
export async function titleAliases(m: Pick<Meta, 'name'>): Promise<string[]> {
  const clean = m.name.trim()
  if (!clean) return []
  const key = TITLES_KEY + norm(clean)
  let cached: string[] | null = null
  try {
    cached = JSON.parse(localStorage.getItem(key) || 'null') as string[] | null
  } catch {
    cached = null
  }
  if (Array.isArray(cached) && cached.length) return cached
  const out = new Set<string>([clean])
  const words = norm(clean).split(' ').filter(Boolean)
  if (words.length >= 2) {
    const tr = cachedTranslation(clean) ?? (await Promise.race([translateNow(clean), new Promise<string>((r) => setTimeout(() => r(''), 3000))]))
    if (tr && tr.length >= 2 && tr.length <= 90 && norm(tr) !== norm(clean)) out.add(tr.trim())
  }
  const list = [...out]
  try {
    localStorage.setItem(key, JSON.stringify(list))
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
    title: i === 0 ? 'Trailer oficial' : i === 1 ? 'Trailer extra' : `Trailer extra ${i}`,
    season: null,
  }))
}

const searchGate = (() => {
  let active = 0
  const waiters: (() => void)[] = []
  return async function run<T>(fn: () => Promise<T>): Promise<T> {
    if (active >= 6) await new Promise<void>((r) => waiters.push(r))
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

/**
 * Busca rápida (detalhes e feed de clipes): procura primeiro em português; se
 * houver trailer dublado, ele já lidera a lista. Legendado/outros idiomas ficam
 * no fim, quando existem.
 */
export async function quickTrailerList(m: Meta, preAliases?: string[]): Promise<TrailerClip[]> {
  if (!m.name.trim()) return []
  const isSeries = m.type === 'series'
  const year = yearOf(m)
  const original = `${m.name} trailer dublado`
  const official = `${m.name} trailer oficial`
  const [rawOriginal, rawOfficial, aliases] = await Promise.all([
    dmSearch(original, 8).catch(() => [] as TrailerClip[]),
    dmSearch(official, 6).catch(() => [] as TrailerClip[]),
    preAliases ? Promise.resolve(preAliases) : titleAliases(m).catch(() => [m.name]),
  ])
  const aliasSearches = aliases
    .slice(1)
    .filter((a) => norm(a) !== norm(m.name))
    .slice(0, 2)
    .map((a) => dmSearch(`${a} trailer dublado`, 6).catch(() => [] as TrailerClip[]))
  const rawAlias = (await Promise.all(aliasSearches)).flat()

  const all = [...rawOriginal, ...rawAlias, ...rawOfficial]
    .filter((c) => c.id && clipRelevant(aliases, c, year, isSeries))
    .sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries))
  const uniq = all.filter((c, i, arr) => arr.findIndex((x) => x.id === c.id) === i)
  const dubbed = uniq.filter(isDubbed)
  return labelClips((dubbed.length ? dubbed : uniq).slice(0, 3))
}

function mentionsSeason(title: string, season: number): boolean {
  const t = norm(title)
  if (t.includes(`temporada ${season}`) || t.includes(`season ${season}`) || t.includes(`${season}ª`) || t.includes(`${season}a temporada`)) return true
  return new RegExp(`\\bt${season}\\b`).test(t) || new RegExp(`\\bs0?${season}\\b`).test(t)
}

function seasonsOf(m: Meta): number[] {
  return [...new Set(m.videos.filter((v) => v.season > 0).map((v) => v.season))].sort((a, b) => a - b)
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
    if (list.length < 3 && !list.some((x) => x.id === c.id)) list.push({ ...c, season: s })
    seasonClips.set(s, list)
  }
  const generic: TrailerClip[] = []
  for (const { season, clips } of results) {
    for (const c of clips) {
      if (!clipRelevant(aliases, c, year, isSeries)) continue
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
  const put = (c: TrailerClip, label: string, season: number | null = null) => {
    if (final.size >= 24 || final.has(c.id)) return
    final.set(c.id, { ...c, title: label, season })
  }
  const uniqueGeneric = generic.filter((c, i, arr) => arr.findIndex((x) => x.id === c.id) === i)
  const rankedGeneric = uniqueGeneric.sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries))
  const dubbedGeneric = rankedGeneric.filter(isDubbed)
  const main = (dubbedGeneric.length ? dubbedGeneric : rankedGeneric)[0]
  if (main) put(main, 'Trailer oficial')

  for (const s of [...seasonClips.keys()].sort((a, b) => a - b)) {
    const sorted = (seasonClips.get(s) ?? [])
      .filter((c, i, arr) => arr.findIndex((x) => x.id === c.id) === i)
      .sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries))
      .slice(0, 3)
    sorted.forEach((c, i) => put(c, sorted.length === 1 ? `Temporada ${s}` : `Temporada ${s} · ${i + 1}`, s))
  }

  let extras = 0
  const extrasSource = dubbedGeneric.length ? [...dubbedGeneric, ...rankedGeneric.filter((c) => !isDubbed(c))] : rankedGeneric
  for (const c of extrasSource) {
    if (final.size >= 24 || extras >= 10) break
    if (c.id === main?.id || final.has(c.id)) continue
    extras++
    put(c, extras === 1 ? 'Trailer extra' : `Trailer extra ${extras}`)
  }
  return [...final.values()]
}

// ---------------------------------------------------------------- feed de clipes

/** Destaques pedidos: famosos e lançamentos primeiro, sempre com trailer dublado se existir. */
const FEATURED: { name: string; type: string; queries: string[]; relax?: boolean }[] = [
  { name: 'Vingadores: Doutor Destino', type: 'movie', queries: ['Vingadores Doutor Destino trailer dublado', 'Avengers Doomsday trailer dublado'] },
  { name: 'Homem-Aranha', type: 'movie', queries: ['Homem-Aranha trailer dublado', 'Homem-Aranha Um Novo Dia trailer dublado'], relax: true },
  { name: 'La Casa de Papel', type: 'series', queries: ['La Casa de Papel trailer dublado', 'La Casa de Papel Berlim trailer dublado'] },
  { name: 'Round 6', type: 'series', queries: ['Round 6 trailer dublado', 'Round 6 temporada final trailer dublado'] },
  { name: 'Stranger Things', type: 'series', queries: ['Stranger Things trailer dublado', 'Stranger Things 5 trailer dublado'] },
  { name: 'Duna', type: 'movie', queries: ['Duna trailer dublado', 'Duna Parte 3 trailer dublado'], relax: true },
  { name: 'Deadpool & Wolverine', type: 'movie', queries: ['Deadpool Wolverine trailer dublado'] },
  { name: 'Wandinha', type: 'series', queries: ['Wandinha trailer dublado', 'Wednesday trailer dublado'] },
]

function syntheticMeta(name: string, type: string, poster: string | null): Meta {
  return { id: `clip:${norm(name).replace(/ /g, '-')}`, type, name, poster, background: poster, genres: [], videos: [], cast: [] }
}

/** Regra mais solta só para os destaques: trailer do personagem/franquia, mesmo com subtítulo diferente. */
function featuredRelevant(f: { name: string; relax?: boolean }, aliases: string[], c: TrailerClip, year: string | null, isSeries: boolean): boolean {
  if (clipRelevant(aliases, c, year, isSeries)) return true
  if (!f.relax) return false
  const t = norm(clipRaw(c))
  if (c.spam || isPromoOrAnnouncement(c)) return false
  if (!(t.includes('trailer') || t.includes('teaser')) || c.durationSeconds < 12 || c.durationSeconds > 360) return false
  return aliases.some((a) => t.includes(norm(a)))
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
  pool: Meta[],
  user: import('./types').UserData,
  emit: (progress: ClipFeedProgress) => void,
  signal?: AbortSignal,
): Promise<void> {
  const items: ClipFeedItem[] = []
  const usedMeta = new Set<string>()
  const usedNames = new Set<string>()
  const usedClipIds = new Set<string>()
  const push = (item: ClipFeedItem) => {
    if (signal?.aborted) return
    items.push(item)
    emit({ items: [...items], done: false })
  }

  // 1) Destaques famosos/lançamentos.
  await mapLimit(FEATURED, 4, async (f) => {
    try {
      const nameN = norm(f.name)
      const poolHit = f.relax
        ? undefined
        : pool.find((m) => {
            const n = norm(m.name)
            return n === nameN || n.startsWith(nameN) || n.startsWith(`${nameN}:`)
          })
      const baseName = poolHit?.name ?? f.name
      const aliases = [baseName]
      if (norm(baseName) !== nameN) aliases.push(f.name)
      // "Vingadores: Doutor Destino" também aparece como "Vingadores: Doomsday".
      if (nameN.includes('doutor destino')) aliases.push('Vingadores Doomsday', 'Avengers Doomsday')
      const isSeries = (poolHit?.type ?? f.type) === 'series'
      const year = poolHit && !f.relax ? yearOf(poolHit) : null
      const lists = await Promise.all(f.queries.map((q) => dmSearch(q, 8).catch(() => [] as TrailerClip[])))
      const clips = lists
        .flat()
        .filter((c) => featuredRelevant(f, aliases, c, isSeries ? null : year, isSeries))
        .sort((a, b) => clipScore(b, aliases, year, isSeries) - clipScore(a, aliases, year, isSeries))
      const dubbed = clips.filter(isDubbed)
      const clip = (dubbed[0] ?? clips[0]) as TrailerClip | undefined
      if (!clip || signal?.aborted) return
      if (usedClipIds.has(clip.id)) return
      usedClipIds.add(clip.id)
      const meta = poolHit ?? syntheticMeta(baseName, f.type, clip.poster ?? null)
      if (usedMeta.has(meta.id)) return
      usedMeta.add(meta.id)
      usedNames.add(nameN)
      push({ meta, clip: { ...clip, title: 'Trailer oficial' }, dubbed: isDubbed(clip) })
    } catch {
      /* destaque indisponível no momento */
    }
  })

  // 2) Feed personalizado: famosos/lançamentos + o que está sendo assistido + parecidos.
  const curated = curatedFeed(pool, user, 22)
  await mapLimit(curated, 4, async (m) => {
    if (signal?.aborted) return
    if (usedMeta.has(m.id) || usedNames.has(norm(m.name))) return
    try {
      const list = await quickTrailerList(m)
      if (!list.length || signal?.aborted) return
      const clip = list.find((c) => !usedClipIds.has(c.id))
      if (!clip) return
      usedClipIds.add(clip.id)
      usedMeta.add(m.id)
      usedNames.add(norm(m.name))
      push({ meta: m, clip, dubbed: isDubbed(clip) })
    } catch {
      /* próximo */
    }
  })
  emit({ items: [...items], done: true })
}

export { parseClipDuration }
