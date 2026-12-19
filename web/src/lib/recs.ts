import type { Meta, SavedTitle, UserData, WatchEntry } from './types'
import { isGame, javaHash, norm, tokens } from './util'

/**
 * Recomendações no estilo dos serviços de streaming. Sinais do gosto da pessoa:
 * o que terminou, o que largou no começo, o que guardou, trailers vistos e as notas
 * (amei, gostei, não gostei). Sinais recentes pesam mais. Depois de pontuar, a lista
 * é diversificada (não vêm dez títulos iguais em sequência) e recebe uma variação
 * diária, para a tela inicial não ficar sempre igual.
 */

const DAY = 86_400_000
const HALF_LIFE_DAYS = 45

const decay = (t: number, now: number): number => Math.pow(0.5, Math.max(0, now - t) / DAY / HALF_LIFE_DAYS)

export function savedToMeta(s: Pick<SavedTitle, 'id' | 'type' | 'name' | 'poster' | 'background' | 'genres'>): Meta {
  return { id: s.id, type: s.type, name: s.name, poster: s.poster ?? null, background: s.background ?? null, genres: s.genres ?? [], videos: [], cast: [] }
}

export function entryToMeta(e: Pick<WatchEntry, 'id' | 'type' | 'name' | 'poster' | 'background' | 'genres'>): Meta {
  return savedToMeta(e)
}

const STOP_WORDS = new Set(['the', 'and', 'dos', 'das', 'que', 'com', 'para', 'uma', 'um', 'por', 'los', 'las', 'del', 'of'])

/** Peso de cada gênero (e tipo) no gosto da pessoa, entre -1 e 1 (aproximadamente). */
export function affinity(u: UserData, now = Date.now(), pool: Meta[] = [], extra: Meta[] = []): Map<string, number> {
  const a = new Map<string, number>()
  const add = (genres: string[], type: string, w: number) => {
    for (const g of genres) a.set(g, (a.get(g) ?? 0) + w)
    const tk = `type:${type}`
    a.set(tk, (a.get(tk) ?? 0) + w * 0.5)
  }
  for (const e of Object.values(u.history)) {
    const frac = e.dur > 0 ? Math.min(1, e.pos / e.dur) : 0
    const base = e.done ? 0.45 : frac < 0.08 && now - e.t > 2 * DAY ? -0.4 : 1.8 * (0.35 + 0.65 * frac)
    add(e.genres, e.type, base * decay(e.t, now))
  }
  for (const s of u.list) add(s.genres, s.type, 1.0)
  u.trailers.forEach((s, i) => add(s.genres, s.type, 0.35 * Math.pow(0.93, i)))

  const known = new Map<string, { genres: string[]; type: string }>()
  for (const e of Object.values(u.history)) known.set(e.id, { genres: e.genres, type: e.type })
  for (const s of u.list) known.set(s.id, { genres: s.genres, type: s.type })
  for (const s of u.trailers) known.set(s.id, { genres: s.genres, type: s.type })
  for (const s of u.ratedTitles) known.set(s.id, { genres: s.genres, type: s.type })
  for (const [id, r] of Object.entries(u.ratings)) {
    const k = known.get(id)
    if (!k) continue
    add(k.genres, k.type, r === 2 ? 2.6 : r === 1 ? 1.4 : -2.4)
  }

  // Buscas recentes: procurar por um título ou gênero também revela o que a pessoa gosta.
  if (u.searches.length) {
    const map = new Map<string, Meta>()
    for (const m of [
      ...Object.values(u.history).map((e) => entryToMeta(e)),
      ...u.list.map(savedToMeta),
      ...u.ratedTitles.map(savedToMeta),
      ...u.trailers.map(savedToMeta),
      ...pool,
    ]) {
      if (!isGame(m.id, m.name) && !map.has(m.id)) map.set(m.id, m)
    }
    const knownPool = [...map.values()]
    const allGenres = [...new Set(knownPool.flatMap((m) => m.genres))]
    u.searches.slice(0, 10).forEach((raw, i) => {
      const ts = tokens(raw).filter((t) => t.length >= 3 && !STOP_WORDS.has(t))
      if (!ts.length) return
      const w = 0.9 * Math.pow(0.86, i)
      const match = (m: Meta, all: boolean): boolean => {
        const nt = tokens(m.name)
        const hit = (t: string) => nt.some((x) => x === t || x.startsWith(t) || (t.length >= 4 && x.includes(t)))
        return all ? ts.every(hit) : ts.some(hit)
      }
      const strict = knownPool.filter((m) => match(m, true)).slice(0, 6)
      const matches = strict.length ? strict : knownPool.filter((m) => match(m, false)).slice(0, 4)
      for (const m of matches) {
        if (m.genres.length) {
          const per = w / Math.sqrt(matches.length) / Math.sqrt(m.genres.length)
          for (const g of m.genres) a.set(g, (a.get(g) ?? 0) + per)
        }
        const tk = `type:${m.type}`
        a.set(tk, (a.get(tk) ?? 0) + (w * 0.2) / matches.length)
      }
      for (const g of allGenres) {
        const gt = tokens(g)
        if (gt.length && ts.some((t) => gt.some((x) => x === t || (t.length >= 4 && x.startsWith(t))))) {
          a.set(g, (a.get(g) ?? 0) + w * 0.6)
        }
      }
    })
  }
  if (extra.length) {
    const seeds = extra.filter((m) => !isGame(m.id, m.name) && m.genres.length)
    const uniq = seeds.filter((m, i, arr) => arr.findIndex((x) => x.id === m.id) === i).slice(0, 6)
    if (uniq.length) {
      const w = 0.9 / Math.sqrt(uniq.length)
      for (const m of uniq) add(m.genres, m.type, w)
    }
  }
  let mx = 0
  for (const v of a.values()) mx = Math.max(mx, Math.abs(v))
  if (mx > 0) for (const k of [...a.keys()]) a.set(k, (a.get(k) ?? 0) / mx)
  return a
}

function seenIds(u: UserData): Set<string> {
  const out = new Set<string>()
  for (const e of Object.values(u.history)) out.add(e.id)
  for (const s of u.list) out.add(s.id)
  for (const s of u.ratedTitles) out.add(s.id)
  for (const s of u.trailers) out.add(s.id)
  for (const k of Object.keys(u.ratings)) out.add(k)
  return out
}

/** Variação estável de cada dia: o mesmo título tem o mesmo "empurrãozinho" o dia todo. */
function jitter(id: string, profile: string, now: number): number {
  const day = Math.trunc(now / DAY)
  let h = (javaHash(id) * 31 + javaHash(profile.toLowerCase())) | 0
  h = (Math.imul(h, 31) + (day | 0)) | 0
  h = (Math.imul(h, 31) + (Math.floor(day / 4294967296) | 0)) | 0
  h ^= h >>> 16
  h = Math.imul(h, 0x45d9f3b)
  h ^= h >>> 16
  const r = (h & 0x7fffffff) % 1000
  return (r / 1000 - 0.5) * 0.5
}

export function overlap(a: Pick<Meta, 'genres' | 'type'>, b: Pick<Meta, 'genres' | 'type'>): number {
  if (!a.genres.length || !b.genres.length) return a.type === b.type ? 0.15 : 0
  const inter = a.genres.filter((g) => b.genres.includes(g)).length
  const uni = a.genres.length + b.genres.length - inter
  return inter / uni + (a.type === b.type ? 0.15 : 0)
}

/** Ordena um conjunto de títulos do mais ao menos provável de agradar, com variedade. */
export function rankRecs(pool: Meta[], u: UserData, now = Date.now(), extra: Meta[] = []): Meta[] {
  const aff = affinity(u, now, pool, extra)
  const seen = seenIds(u)
  const uniq: Meta[] = []
  const ids = new Set<string>()
  for (const m of pool) {
    if (isGame(m.id, m.name) || seen.has(m.id) || u.ratings[m.id] === -1 || ids.has(m.id)) continue
    ids.add(m.id)
    uniq.push(m)
  }
  if (!uniq.length) return []
  const freq = new Map<string, number>()
  for (const m of uniq) for (const g of m.genres) freq.set(g, (freq.get(g) ?? 0) + 1)
  const n = uniq.length
  const idf = (g: string) => Math.log(1 + n / (1 + (freq.get(g) ?? 0))) / Math.log(1 + n)

  const scored = uniq
    .map((m) => {
      const g = m.genres.length ? m.genres.reduce((acc, x) => acc + (aff.get(x) ?? 0) * (0.6 + idf(x)), 0) / Math.sqrt(m.genres.length) : 0
      const t = aff.get(`type:${m.type}`) ?? 0
      const q = (parseFloat(m.rating ?? '') || 6.5) / 10
      return { m, s: 1.0 * g + 0.25 * t + 0.18 * q + jitter(m.id, u.name, now) }
    })
    .sort((x, y) => y.s - x.s)

  // Diversificação (MMR): desconta o que se parece com os últimos escolhidos.
  const remaining = [...scored]
  const picked: Meta[] = []
  const top = Math.min(48, remaining.length)
  while (picked.length < top && remaining.length) {
    const recent = picked.slice(-8)
    let bestIdx = 0
    let bestVal = -Infinity
    for (let i = 0; i < Math.min(remaining.length, 80); i++) {
      const { m, s } = remaining[i]
      const pen = recent.length ? Math.max(...recent.map((r) => overlap(m, r))) : 0
      const v = s - 0.5 * pen
      if (v > bestVal) {
        bestVal = v
        bestIdx = i
      }
    }
    picked.push(remaining.splice(bestIdx, 1)[0].m)
  }
  return [...picked, ...remaining.map((x) => x.m)]
}

/** Títulos parecidos com `base`: gêneros em comum, mesmo tipo, nomes da mesma franquia e nota. */
export function similarRecs(base: Meta, pool: Meta[], limit = 12): Meta[] {
  const baseWords = new Set(tokens(base.name).filter((w) => w.length >= 4))
  return pool
    .filter((m) => m.id !== base.id)
    .map((m) => {
      const shared = tokens(m.name).filter((w) => baseWords.has(w)).length
      const s = overlap(m, base) * 3 + (shared > 0 ? 1.2 : 0) + ((parseFloat(m.rating ?? '') || 6) / 10) * 0.4
      return { m, s }
    })
    .filter((x) => x.s >= 1.0)
    .sort((a, b) => b.s - a.s)
    .slice(0, limit)
    .map((x) => x.m)
}

export function hasTaste(u: UserData): boolean {
  return Object.keys(u.history).length > 0 || u.list.length > 0 || Object.keys(u.ratings).length > 0 || u.trailers.length > 0 || u.searches.length > 0
}

export function lastWatched(u: UserData): WatchEntry | null {
  const list = Object.values(u.history)
  if (!list.length) return null
  return list.reduce((a, b) => (b.t > a.t ? b : a))
}

/** Um título que a pessoa amou (ou gostou), para a linha "Porque você gostou de X". Varia a cada dia. */
export function lovedBase(u: UserData, now = Date.now()): Meta | null {
  const loved = Object.entries(u.ratings).filter(([, r]) => r >= 1)
  if (!loved.length) return null
  const byId = new Map<string, Meta>()
  for (const s of u.ratedTitles) byId.set(s.id, savedToMeta(s))
  for (const s of u.list) if (!byId.has(s.id)) byId.set(s.id, savedToMeta(s))
  for (const e of Object.values(u.history)) if (!byId.has(e.id)) byId.set(e.id, entryToMeta(e))
  const cands = loved
    .sort((a, b) => b[1] - a[1])
    .map(([id]) => byId.get(id))
    .filter((m): m is Meta => m != null)
  if (!cands.length) return null
  const top = cands.slice(0, 3)
  return top[Math.floor(now / DAY) % top.length]
}

// ---------------------------------------------------------------- curadoria (clipes)

const HOT = [
  'vingadores doutor destino', 'doutor destino', 'avengers doomsday', 'doomsday',
  'homem aranha', 'spider man', 'aranha verso', 'spider verse',
  'la casa de papel', 'casa de papel', 'berlim',
  'deadpool', 'wolverine', 'duna', 'dune', 'avatar', 'batman', 'superman',
  'velozes e furiosos', 'fast furious', 'missao impossivel', 'mission impossible',
  'jurassic', 'matrix', 'senhor dos aneis', 'lord of the rings', 'aneis de poder',
  'rings of power', 'star wars', 'round 6', 'squid game', 'stranger things',
  'wandinha', 'wednesday', 'the last of us', 'house of the dragon', 'casa do dragao',
  'one piece', 'gladiador', 'gladiator', 'sonic', 'super mario', 'barbie',
  'oppenheimer', 'interestelar', 'interstellar', 'top gun', 'piratas do caribe',
  'transformers', 'pantera negra', 'black panther', 'capitao america',
  'guardioes da galaxia', 'thor', 'hulk', 'flash', 'aquaman', 'mulher maravilha',
  'wonder woman', 'john wick', 'resident evil', 'godzilla', 'kong', 'mortal kombat',
  'street fighter', 'arcane', 'herois', 'the boys', 'cobraland', 'cobrakai',
  'dark', 'round', 'la casa', 'elite', 'elita',
]

const UNIVERSES = [
  'vingadores', 'avengers', 'marvel', 'homem de ferro', 'iron man', 'spider',
  'aranha', 'casa de papel', 'dc comics', 'liga da justica', 'justice league',
  'harry potter', 'monstros sa', 'toy story', 'frozen', 'shrek', 'kung fu panda',
  'como treinar seu dragao', 'how to train your dragon', 'divertida mente',
  'inside out', 'moana', 'encanto', 'o poderoso chefao', 'godfather',
  'missao impossivel', 'velozes', 'jurassic', 'star wars', 'senhor dos aneis',
  'hobbit', 'matrix', 'duna', 'avatar', 'planeta dos macacos', 'alien',
  'predador', 'predator', 'exterminador', 'terminator', 'robo cop', 'ghostbusters',
  'caca fantasmas', 'os incriveis', 'incredibles', 'liga da justica',
]

/** Títulos que a pessoa está assistindo agora (em andamento), dos mais recentes aos antigos. */
export function currentlyWatching(u: UserData): Meta[] {
  const seen = new Set<string>()
  return Object.values(u.history)
    .filter((e) => !e.done && e.dur > 0 && e.pos > 15_000 && e.pos < e.dur * 0.97)
    .sort((a, b) => b.t - a.t)
    .filter((e) => (seen.has(e.id) ? false : (seen.add(e.id), true)))
    .slice(0, 4)
    .map(entryToMeta)
}

function hits(t: string, phrase: string): boolean {
  const p = norm(phrase)
  return p.length <= 4 ? new RegExp(`\\b${p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`).test(t) : t.includes(p)
}

/**
 * Ordena os candidatos (já sem os títulos vistos) para o feed de clipes: dá
 * destaque a famosos e lançamentos (Vingadores: Doutor Destino, Homem-Aranha,
 * La Casa de Papel...) e ao que se parece com o que está sendo assistido agora.
 */
export function pickCurated(ranked: Meta[], u: UserData, now = Date.now(), limit = 36): Meta[] {
  if (!ranked.length) return []
  const watching = currentlyWatching(u)
  const year = new Date(now).getFullYear()
  const seen = new Set<string>()
  const pool = ranked.filter((m) => (seen.has(m.id) ? false : (seen.add(m.id), true))).slice(0, 160)
  const n = Math.max(1, pool.length)
  const scored = pool.map((m, idx) => {
    const t = norm(m.name)
    let s = 1.4 * (1 - idx / n)
    if (HOT.some((h) => hits(t, h))) s += 3.4
    if (UNIVERSES.some((h) => hits(t, h))) s += 1.5
    const yRaw = m.releaseInfo?.slice(0, 4) ?? ''
    const y = /^\d{4}$/.test(yRaw) ? parseInt(yRaw, 10) : null
    if (y != null) {
      if (y >= year) s += 1.3
      else if (y === year - 1) s += 0.9
      else if (y === year - 2) s += 0.45
    }
    const rating = parseFloat(m.rating ?? '')
    if (rating >= 8.2) s += 0.7
    else if (rating >= 7.5) s += 0.4
    if (watching.length) s += 2.4 * Math.max(...watching.map((w) => overlap(m, w)))
    return { m, s }
  })
  return scored
    .sort((a, b) => b.s - a.s)
    .slice(0, limit)
    .map((x) => x.m)
}

/** Títulos do feed de clipes: ranqueia pelos gostos e depois aplica a curadoria. */
export function curatedFeed(pool: Meta[], u: UserData, limit = 48): Meta[] {
  let ranked = rankRecs(pool, u)
  // Sem histórico (primeiro uso): a curadoria usa o pool inteiro, com famosos e lançamentos primeiro.
  if (ranked.length < Math.min(12, pool.length)) {
    const extra = rankRecs(pool, u, Date.now(), pool.slice(0, 40)).filter((m) => !ranked.some((x) => x.id === m.id))
    ranked = [...ranked, ...extra]
  }
  const picked = pickCurated(ranked, u, Date.now(), limit)
  const seen = new Set(picked.map((m) => m.id))
  for (const m of pool) {
    if (picked.length >= limit) break
    if (!seen.has(m.id)) {
      picked.push(m)
      seen.add(m.id)
    }
  }
  return picked
}
