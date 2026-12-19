// Utilitários de texto, gêneros, tempo e identificadores usados em todo o app.

const MARKS = /\p{M}+/gu
const NON_ALNUM = /[^a-z0-9]+/g

/** Texto sem acento, minúsculo, só letras e números separados por um espaço. */
export function norm(s: string): string {
  return s
    .toLowerCase()
    .normalize('NFD')
    .replace(MARKS, '')
    .replace(NON_ALNUM, ' ')
    .trim()
}

export function tokens(q: string): string[] {
  const n = norm(q)
  return n ? n.split(' ') : []
}

// Números por extenso (português/inglês/ordinais) e romanos viram algarismos, para
// "Parte Dois", "Part Two" e "Parte 2" combinarem com o mesmo título.
const CLIP_NUMBERS: Record<string, string> = {
  um: '1', uma: '1', dois: '2', duas: '2', tres: '3', quatro: '4', cinco: '5',
  seis: '6', sete: '7', oito: '8', nove: '9', dez: '10',
  one: '1', two: '2', three: '3', four: '4', five: '5', six: '6', seven: '7',
  eight: '8', nine: '9', ten: '10',
  primeiro: '1', primeira: '1', segundo: '2', segunda: '2', terceiro: '3', terceira: '3',
  i: '1', ii: '2', iii: '3', iv: '4', v: '5', vi: '6', vii: '7', viii: '8', ix: '9', x: '10',
}

/** Tokens para comparar títulos de trailer/clipe, já com os números padronizados. */
export function clipTokens(s: string): string[] {
  return tokens(s).map((t) => CLIP_NUMBERS[t] ?? t)
}

export function lev(a: string, b: string, max: number): number {
  if (Math.abs(a.length - b.length) > max) return max + 1
  let prev = new Array<number>(b.length + 1)
  let cur = new Array<number>(b.length + 1)
  for (let j = 0; j <= b.length; j++) prev[j] = j
  for (let i = 1; i <= a.length; i++) {
    cur[0] = i
    let rowMin = cur[0]
    for (let j = 1; j <= b.length; j++) {
      const c = a[i - 1] === b[j - 1] ? 0 : 1
      cur[j] = Math.min(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + c)
      if (cur[j] < rowMin) rowMin = cur[j]
    }
    if (rowMin > max) return max + 1
    const t = prev
    prev = cur
    cur = t
  }
  return prev[b.length]
}

export function allowedEdits(len: number): number {
  return len >= 7 ? 2 : len >= 4 ? 1 : 0
}

// ---------------------------------------------------------------- gêneros

const GENRES_PT: Record<string, string> = {
  action: 'Ação', adventure: 'Aventura', animation: 'Animação', animated: 'Animação',
  comedy: 'Comédia', crime: 'Crime', documentary: 'Documentário', drama: 'Drama',
  family: 'Família', fantasy: 'Fantasia', history: 'História', horror: 'Terror',
  music: 'Música', musical: 'Musical', mystery: 'Mistério', romance: 'Romance',
  'sci-fi': 'Ficção científica', 'science fiction': 'Ficção científica',
  'science-fiction': 'Ficção científica', scifi: 'Ficção científica',
  thriller: 'Suspense', suspense: 'Suspense', war: 'Guerra', western: 'Faroeste',
  biography: 'Biografia', sport: 'Esporte', sports: 'Esporte', 'sporting-event': 'Esporte',
  'reality-tv': 'Reality', reality: 'Reality', 'talk-show': 'Talk show', news: 'Notícias',
  'film-noir': 'Film noir', short: 'Curta', 'game-show': 'Game show', adult: 'Adulto',
  'tv movie': 'Filme para TV', 'tv-movie': 'Filme para TV', kids: 'Infantil', soap: 'Novela',
  politics: 'Política', anime: 'Anime', 'fan-film': 'Fan film', holiday: 'Natalino',
  indie: 'Independente', road: 'Road movie', disaster: 'Catástrofe', eastern: 'Oriental',
  donghua: 'Donghua', none: 'Outro', 'film-noir ': 'Film noir', 'action & adventure': 'Ação',
  'sci-fi & fantasy': 'Ficção científica', 'war & politics': 'Guerra',
}

/** Nome do gênero em português (também usado como chave canônica nas recomendações). */
export function genrePt(g: string): string {
  const raw = g.trim()
  if (!raw) return raw
  const hit = GENRES_PT[raw.toLowerCase()]
  if (hit) return hit
  // Já está em português? Devolve como está.
  return raw
}

export function canonGenres(list: string[] | null | undefined): string[] {
  const out: string[] = []
  const seen = new Set<string>()
  for (const g of list ?? []) {
    if (!g) continue
    const p = genrePt(String(g))
    const k = norm(p)
    if (!k || seen.has(k)) continue
    seen.add(k)
    out.push(p)
  }
  return out
}

// ---------------------------------------------------------------- tipos e tempo

export function typeLabel(type: string): string {
  if (type === 'movie') return 'Filmes'
  if (type === 'series') return 'Séries'
  if (type === 'tv') return 'TV'
  if (type === 'anime') return 'Animes'
  return type.charAt(0).toUpperCase() + type.slice(1)
}

export function typeLabelSingular(type: string): string {
  if (type === 'movie') return 'Filme'
  if (type === 'series') return 'Série'
  if (type === 'tv') return 'TV'
  if (type === 'anime') return 'Anime'
  return type.charAt(0).toUpperCase() + type.slice(1)
}

/** "53 min" / "53" / "1h 5min" -> "53m" / "1h 5m". */
export function runtimeShort(r: string | null | undefined): string | null {
  const raw = r?.trim()
  if (!raw) return null
  const n = Array.from(raw.matchAll(/(\d+)/g)).map((m) => parseInt(m[1], 10))
  if (n.length === 0) return raw
  const low = raw.toLowerCase()
  if (low.includes('h') && n.length >= 2) return `${n[0]}h ${n[1]}m`
  if (low.includes('h')) return `${n[0]}h`
  return `${n[0]}m`
}

/** Segundos -> "1:02:03" ou "2:05". */
export function fmtTime(seconds: number): string {
  if (!isFinite(seconds) || seconds < 0) seconds = 0
  const total = Math.floor(seconds)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
  return `${m}:${String(s).padStart(2, '0')}`
}

export function fmtDurationMs(ms: number): string {
  return fmtTime(Math.max(0, Math.round(ms / 1000)))
}

export function fmtDuration(seconds: number): string | null {
  if (!seconds || seconds <= 0) return null
  return fmtTime(seconds)
}

export function dateBr(iso: string | null | undefined): string | null {
  if (!iso) return null
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(iso)
  if (!m) return iso
  return `${m[3]}/${m[2]}/${m[1]}`
}

export function fmtBytes(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const i = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)))
  const v = bytes / Math.pow(1024, i)
  return `${v >= 10 || i === 0 ? v.toFixed(0) : v.toFixed(1)} ${units[i]}`
}

export function clamp(v: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, v))
}

export function sleep(ms: number): Promise<void> {
  return new Promise((r) => setTimeout(r, ms))
}

// ---------------------------------------------------------------- IMDb e ano

const IMDB_RE = /^tt\d{5,}$/

/** Id do IMDb dentro do id do título (tt1234567) ou do episódio (tt1234567:2:5). */
export function imdbId(id: string | null | undefined): string | null {
  const i = id?.trim()
  if (!i) return null
  if (IMDB_RE.test(i)) return i
  const head = i.split(':')[0].trim()
  return IMDB_RE.test(head) ? head : null
}

export function yearOf(m: { releaseInfo?: string | null; name?: string }): string | null {
  const r = m.releaseInfo?.slice(0, 4)
  if (r && /^\d{4}$/.test(r)) return r
  return null
}

export function isChannel(m: { type?: string; id?: string; posterShape?: string | null }): boolean {
  return m.type === 'tv' || !!m.id && (m.id.startsWith('kc-tv:') || m.id.startsWith('tv:')) ||
    (m.posterShape ?? '').toLowerCase() === 'landscape'
}

export function isLive(id?: string | null, type?: string | null): boolean {
  return type === 'tv' || !!id && (id.startsWith('kc-tv:') || id.startsWith('tv:'))
}

export function absoluteUrl(base: string, ref: string): string {
  const r = ref.trim()
  if (/^https?:\/\//i.test(r)) return r
  if (r.startsWith('//')) return `https:${r}`
  try {
    const b = base.endsWith('/') ? base : `${base}/`
    return new URL(r, b).toString()
  } catch {
    return r
  }
}

// Hash no estilo Java (estável para a variação diária das recomendações).
export function javaHash(s: string): number {
  let h = 0
  for (let i = 0; i < s.length; i++) {
    h = (Math.imul(31, h) + s.charCodeAt(i)) | 0
  }
  return h
}

// Filtro de jogos disfarçados de filme/série.
const KNOWN_GAMES = new Set(['tt26340796'])
const GAME_SUFFIX = /(:|\s[-–—]\s)\s*(o\s+jogo(\s+oficial)?|jogo\s+oficial|the\s+game(\s+official)?|the\s+video\s?game|o\s+game)\s*$/
const GAME_EDITION = /\b(game\s+of\s+the\s+year\s+edition|video\s?game|jogo\s+eletronico|jogo\s+oficial)\b/

export function isGame(id: string, name: string): boolean {
  if (KNOWN_GAMES.has(id.trim().toLowerCase())) return true
  const n = norm(name)
  return GAME_SUFFIX.test(n) || GAME_EDITION.test(n)
}
