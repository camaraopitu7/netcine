import type { Meta } from './types'
import { allowedEdits, lev, norm, tokens } from './util'

/**
 * Busca inteligente: ignora acentos e maiúsculas, aceita erros de digitação, dá mais
 * peso ao nome exato e ao começo do nome, e usa nota do título e gosto da pessoa.
 */

function tokenScore(qt: string, nameTokens: string[]): number {
  let best = 0
  for (const nt of nameTokens) {
    let s = 0
    if (nt === qt) s = 1
    else if (qt.length >= 2 && nt.startsWith(qt)) s = 0.9
    else if (nt.length >= 3 && qt.startsWith(nt)) s = 0.6
    else {
      const d = lev(qt, nt, allowedEdits(qt.length))
      if (d <= allowedEdits(qt.length) && qt.length >= 4) s = 0.78 - 0.15 * d
    }
    if (s > best) best = s
    if (best === 1) break
  }
  return best
}

function scoreNorm(m: Pick<Meta, 'name' | 'rating'>, qn: string, qts: string[]): number {
  const n = norm(m.name)
  if (!n || !qn) return 0
  let base: number
  if (n === qn) base = 100
  else if (n.startsWith(qn)) base = 85
  else {
    const nts = n.split(' ')
    const cov = qts.reduce((acc, t) => acc + tokenScore(t, nts), 0) / qts.length
    base = cov >= 0.55 ? 30 + 45 * cov : 0
    if (n.includes(qn)) base = Math.max(base, 62)
    if (base === 0) return 0
  }
  base -= Math.min(15, Math.abs(n.length - qn.length) * 0.3)
  base += (parseFloat(m.rating ?? '') || 5) * 0.6
  return base
}

/** Pontuação de relevância do título para o texto digitado. 0 = não combina. */
export function score(m: Pick<Meta, 'name' | 'rating'>, query: string): number {
  const qn = norm(query)
  if (!qn) return 0
  return scoreNorm(m, qn, qn.split(' '))
}

/** Ordena por relevância; se nada combinar, devolve a lista como veio. */
export function rankSearch(list: Meta[], query: string, limit = 80, ratings?: Record<string, number>): Meta[] {
  const qn = norm(query)
  if (!qn) return list.slice(0, limit)
  const qts = qn.split(' ')
  const scored: { m: Meta; s: number }[] = []
  list.forEach((m, i) => {
    let s = scoreNorm(m, qn, qts)
    if (s > 0) {
      if (ratings && ratings[m.id] === -1) s -= 6
      s -= i * 0.01
      scored.push({ m, s })
    }
  })
  if (scored.length === 0) return list.slice(0, limit)
  return scored.sort((a, b) => b.s - a.s).map((x) => x.m).slice(0, limit)
}

/** Resultados instantâneos, só com o que o app já carregou (sem rede). */
export function localSearch(pool: Meta[], query: string, limit = 30): Meta[] {
  const qn = norm(query)
  if (qn.length < 2) return []
  const qts = qn.split(' ')
  return pool
    .map((m) => ({ m, s: scoreNorm(m, qn, qts) }))
    .filter((x) => x.s >= 40)
    .sort((a, b) => b.s - a.s)
    .slice(0, limit)
    .map((x) => x.m)
}

/** Tenta consertar erros de digitação usando palavras que o app já viu. */
export function correctQuery(query: string, vocab: Set<string>): string | null {
  const ts = tokens(query)
  if (ts.length === 0 || vocab.size === 0) return null
  let changed = false
  const fixed = ts.map((t) => {
    if (t.length < 4 || vocab.has(t)) return t
    let best: string | null = null
    let bestD = allowedEdits(t.length) + 1
    for (const v of vocab) {
      if (v[0] !== t[0] || Math.abs(v.length - t.length) > 2) continue
      const d = lev(t, v, bestD - 1)
      if (d < bestD) {
        bestD = d
        best = v
      }
    }
    if (best) {
      changed = true
      return best
    }
    return t
  })
  return changed ? fixed.join(' ') : null
}
