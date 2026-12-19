import type { Addon, Meta } from './types'
import { cinemetaMeta } from './addons'
import { fetchJson } from './http'
import { imdbId, norm } from './util'

/**
 * Coleção/franquia real de um título usando o Wikidata: P8345 (franquia) e
 * P179 (série de obras, ex.: trilogias). Assim "Breaking Bad" traz "Better Call
 * Saul" e "El Camino", sem trazer títulos que só têm nome parecido.
 */

interface Rel {
  imdb: string
  type: string
}

const cache = new Map<string, Rel[]>()
const failedAt = new Map<string, number>()

const SERIES_CLASSES = new Set([
  'Q5398426', // série de televisão
  'Q1259759', // minissérie
  'Q15416', // programa de televisão
  'Q117467246', // série de televisão de animação
])
const MOVIE_CLASSES = new Set([
  'Q11424', // filme
  'Q506240', // telefilme
  'Q24862', // curta-metragem
  'Q93204', // filme documental
  'Q17517379', // curta-metragem de animação
  'Q202866', // filme de animação
])

function typeOf(kinds: Set<string>): string | null {
  const isMovie = [...kinds].some((k) => MOVIE_CLASSES.has(k))
  const isSeries = [...kinds].some((k) => SERIES_CLASSES.has(k))
  if (isMovie && !isSeries) return 'movie'
  if (isSeries && !isMovie) return 'series'
  if (isSeries) return 'series'
  if (isMovie) return 'movie'
  return null
}

/** Outras obras da mesma franquia/série (sem o próprio título). */
export async function relatedTitles(seedId: string): Promise<Rel[]> {
  const seed = seedId.trim()
  if (!/^tt\d{5,}$/.test(seed)) return []
  const hit = cache.get(seed)
  if (hit) return hit
  const failed = failedAt.get(seed) ?? 0
  if (failed && Date.now() - failed < 5 * 60_000) return []

  const query = `SELECT DISTINCT ?imdb ?kind WHERE {
  VALUES ?seed { "${seed}" }
  ?work wdt:P345 ?seed .
  {
    ?work wdt:P8345 ?grp . ?item wdt:P8345 ?grp .
  } UNION {
    ?work wdt:P179 ?grp . ?item wdt:P179 ?grp .
  }
  ?item wdt:P345 ?imdb ; wdt:P31 ?kind .
  FILTER(?imdb != ?seed)
} LIMIT 60`.trim()

  let body: string
  try {
    body = await Promise.race([
      fetchJson<{ results?: { bindings?: unknown[] } }>(
        `https://query.wikidata.org/sparql?format=json&query=${encodeURIComponent(query)}`,
        { timeoutMs: 7000, retries: 1 },
      ).then((x) => JSON.stringify(x)),
      new Promise<never>((_, rej) => setTimeout(() => rej(new Error('tempo esgotado')), 7500)),
    ])
  } catch {
    failedAt.set(seed, Date.now())
    return []
  }

  const kinds = new Map<string, Set<string>>()
  try {
    const arr = JSON.parse(body) as { results?: { bindings?: { imdb?: { value?: string }; kind?: { value?: string } }[] } }
    for (const b of arr.results?.bindings ?? []) {
      const imdb = b.imdb?.value?.trim() ?? ''
      const kind = b.kind?.value?.split('/').pop() ?? ''
      if (!imdb || !kind || imdb === seed) continue
      let set = kinds.get(imdb)
      if (!set) {
        set = new Set()
        kinds.set(imdb, set)
      }
      set.add(kind)
    }
  } catch {
    /* resposta inesperada */
  }
  const out: Rel[] = []
  for (const [imdb, ks] of kinds) {
    const t = typeOf(ks)
    if (t) out.push({ imdb, type: t })
  }
  cache.set(seed, out)
  return out
}

async function fallbackByName(m: Meta, search: (q: string) => Promise<Meta[]>): Promise<Meta[]> {
  const base = m.name.split(':')[0].replace(/\s+(\d+|[IVX]+)$/i, '').trim()
  if (base.length < 3) return []
  const n = norm(base)
  const out = (await search(base).catch(() => [] as Meta[]))
    .filter((c) => c.id !== m.id && c.type === m.type)
    .filter((c) => {
      const cn = norm(c.name)
      return cn === n || cn.startsWith(`${n} `) || cn.startsWith(`${n}:`)
    })
  return out.filter((c, i, arr) => arr.findIndex((x) => x.id === c.id) === i).slice(0, 12)
}

/** Monta os cartões da coleção: busca cada obra relacionada no catálogo do Cinemeta. */
export async function loadCollection(m: Meta, search: (q: string) => Promise<Meta[]>): Promise<Meta[]> {
  const imdb = imdbId(m.id)
  if (!imdb) return fallbackByName(m, search)
  const rel = await relatedTitles(imdb)
  if (!rel.length) return fallbackByName(m, search)
  const sameType = rel.filter((r) => r.type === m.type)
  const others = rel.filter((r) => r.type !== m.type && r.type === 'movie')
  const ordered: Rel[] = []
  const seen = new Set<string>()
  for (const r of [...sameType, ...others]) {
    if (seen.has(r.imdb)) continue
    seen.add(r.imdb)
    ordered.push(r)
    if (ordered.length >= 10) break
  }
  const metas = await Promise.all(
    ordered.map((r) =>
      Promise.race([
        cinemetaMeta(r.type, r.imdb).catch(() => null),
        new Promise<null>((res) => setTimeout(() => res(null), 6000)),
      ]),
    ),
  )
  const found: Meta[] = []
  for (const mm of metas) {
    if (mm && mm.id !== m.id) found.push(mm)
  }
  const unique = found.filter((x, i, arr) => arr.findIndex((y) => y.id === x.id) === i)
  if (unique.length) return unique
  return fallbackByName(m, search)
}
