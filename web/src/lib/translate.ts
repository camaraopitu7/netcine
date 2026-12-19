import { useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import { fetchText } from './http'
import { TR_CACHE_KEY } from './storage'
import { curatedTitle } from './titles'
import { norm } from './util'

/**
 * Tradução para pt-BR dos textos que os add-ons entregam em inglês (títulos,
 * sinopses, episódios). Textos que já estão em português não são tocados.
 *
 * A interface nunca mostra o inglês "piscando": enquanto a tradução de um texto
 * em inglês não chega, o componente recebe ready=false e mostra um marcador;
 * se o serviço falhar, cai para o original. Tudo fica guardado no aparelho.
 */

const englishWords = new Set([
  'the', 'and', 'of', 'to', 'in', 'is', 'his', 'her', 'with', 'for', 'that', 'on', 'as', 'at', 'by',
  'an', 'from', 'they', 'who', 'when', 'after', 'while', 'their', 'it', 'he', 'she', 'are', 'was',
  'has', 'into', 'him', 'must', 'but', 'this', 'will', 'out', 'up', 'one', 'new', 'life', 'your', 'you',
])

const englishTitleWords = new Set([
  ...englishWords,
  'last', 'new', 'day', 'man', 'woman', 'men', 'women', 'boy', 'girl', 'king', 'queen', 'lord', 'lady',
  'war', 'wars', 'star', 'stars', 'dark', 'night', 'house', 'home', 'world', 'game', 'games', 'life',
  'love', 'dead', 'walking', 'things', 'stranger', 'inside', 'frozen', 'lost', 'black', 'white', 'red',
  'blue', 'green', 'great', 'little', 'big', 'long', 'first', 'second', 'third', 'final', 'secret',
  'secrets', 'return', 'returns', 'rise', 'fall', 'falls', 'begin', 'begins', 'beginning', 'end', 'ends',
  'story', 'stories', 'tale', 'tales', 'legend', 'legends', 'hero', 'heroes', 'city', 'town', 'school',
  'high', 'mission', 'impossible', 'fast', 'furious', 'fury', 'iron', 'captain', 'america',
  'civil', 'winter', 'soldier', 'guardians', 'galaxy', 'thor', 'hulk', 'doctor', 'strange',
  'panther', 'ant', 'wasp', 'marvel', 'super', 'mario', 'bros', 'movie', 'sonic', 'hedgehog', 'alien',
  'club', 'fight', 'silence', 'lambs', 'mile', 'matrix', 'godfather', 'pulp', 'fiction',
  'breaking', 'bad', 'better', 'call', 'saul', 'crown', 'office', 'friends', 'chernobyl',
  'witcher', 'mandalorian', 'boys', 'bear', 'severance', 'succession', 'euphoria', 'lasso', 'umbrella',
  'academy', 'sandman', 'kingdom', 'dragon', 'dragons', 'thrones', 'flash',
  'arrow', 'prison', 'break', 'grey', 'anatomy', 'rick', 'morty', 'south', 'park', 'simpsons', 'family',
  'guy', 'attack', 'titan', 'demon', 'slayer', 'academia', 'hunter', 'ball', 'solo',
  'leveling', 'naruto', 'bleach', 'pokemon', 'invincible', 'minecraft', 'detective', 'pikachu', 'titanic',
  'oppenheimer', 'barbie', 'wicked', 'wonka', 'romulus', 'quiet', 'place', 'conjuring', 'thing', 'lion',
  'toy', 'finding', 'nemo', 'dory', 'out', 'moana', 'encanto', 'coco', 'soul',
  'luca', 'up', 'cars', 'shrek', 'madagascar', 'kung', 'fu', 'panda', 'train', 'your', 'ice',
  'age', 'despicable', 'minions', 'monsters', 'inc', 'incredibles', 'wall', 'brave', 'zootopia', 'tangled',
  'mermaid', 'beauty', 'beast', 'aladdin', 'mulan', 'hercules', 'tarzan', 'jungle', 'book',
  'wreck', 'nightmare', 'before', 'christmas', 'corpse', 'bride', 'princess', 'frog', 'turning',
  'dinosaur', 'onward', 'elemental', 'wish', 'flow', 'hunters',
])

const ptStrong = new Set([
  'de', 'da', 'do', 'das', 'dos', 'que', 'em', 'no', 'na', 'nos', 'nas', 'para', 'por', 'com', 'sem',
  'sobre', 'entre', 'quando', 'onde', 'como', 'mas', 'seu', 'sua', 'seus', 'suas', 'ele', 'ela', 'eles',
  'elas', 'voce', 'ao', 'aos', 'pelo', 'pela', 'pelos', 'pelas', 'sao', 'esta', 'estao', 'foi', 'era',
  'tem', 'mais', 'muito', 'tambem', 'apos', 'depois', 'antes', 'enquanto', 'descobre', 'precisa',
  'pode', 'faz', 'fazer', 'vida', 'mundo', 'uma', 'umas', 'uns', 'nao',
])

/** Texto já em português? Evita traduzir sinopses e títulos que já chegaram em pt-BR. */
export function looksPortuguese(text: string): boolean {
  const raw = text.trim()
  if (!raw) return false
  const words = norm(raw).split(' ').filter(Boolean)
  if (words.length < 2) return false
  let hits = 0
  for (const w of words) if (ptStrong.has(w)) hits++
  const accent = /[ãõçáéíóúâêôà]/i.test(raw)
  if (accent && hits >= 1) return true
  return hits >= 2 && hits / words.length >= 0.16
}

/** Parece inglês? Cobre títulos curtos, sinopses e nomes de episódios. */
export function looksEnglish(text: string): boolean {
  const raw = text.trim()
  if (!raw) return false
  const curated = curatedTitle(raw)
  if (curated != null) return norm(curated) !== norm(raw)
  if (looksPortuguese(raw)) return false
  const words = raw.toLowerCase().split(/[^a-z']+/).filter((w) => w.length > 0)
  if (!words.length) return false
  let hits = 0
  for (const w of words) if (englishTitleWords.has(w)) hits++
  if (words.length >= 3) return hits / words.length >= 0.18
  if (words.length === 2) return hits >= 1
  // Uma palavra só: só arrisca com títulos claramente em inglês, nunca nomes próprios curtos.
  if (['up', 'it', 'flow'].includes(words[0])) return false
  return englishTitleWords.has(words[0]) && !curatedTitle(raw)
}

const mem = new Map<string, string>()
const failedAt = new Map<string, number>()
const queue = new Set<string>()
const pending = new Set<string>()
let version = 0
let listeners = new Set<() => void>()
let flushTimer: number | null = null
let saveTimer: number | null = null
let hydrated = false

function emit(): void {
  version++
  for (const l of listeners) l()
}

function subscribe(cb: () => void): () => void {
  listeners.add(cb)
  return () => listeners.delete(cb)
}

function hydrate(): void {
  if (hydrated) return
  hydrated = true
  try {
    const raw = localStorage.getItem(TR_CACHE_KEY)
    if (!raw) return
    const arr = JSON.parse(raw) as [string, string][]
    if (Array.isArray(arr)) {
      for (const pair of arr) {
        if (Array.isArray(pair) && typeof pair[0] === 'string' && typeof pair[1] === 'string') {
          mem.set(pair[0], pair[1])
        }
      }
    }
  } catch {
    /* cache corrompido: ignora */
  }
}

function persistSoon(): void {
  if (saveTimer != null) return
  saveTimer = window.setTimeout(() => {
    saveTimer = null
    try {
      const arr = Array.from(mem.entries())
      // Guarda os mais recentes se passar do teto.
      const keep = arr.length > 3500 ? arr.slice(arr.length - 3500) : arr
      localStorage.setItem(TR_CACHE_KEY, JSON.stringify(keep))
    } catch {
      /* sem espaço: mantém só na memória */
    }
  }, 600)
}

// Cache em memória imediato para chamadas fora de componentes (clipes, busca).
hydrate()

/** Tradução já guardada, ou null. */
export function cachedTranslation(text: string): string | null {
  const curated = curatedTitle(text)
  if (curated != null) return curated
  hydrate()
  return mem.get(text) ?? null
}

/**
 * Texto em português para uso fora de componentes (nomes de clipes, consultas):
 * devolve a tradução se já existir; senão o original. Nunca bloqueia.
 */
export function ptText(text: string | null | undefined): string {
  if (!text) return ''
  return cachedTranslation(text) ?? text
}

/** Texto em português imediato ou null se ainda não houver tradução e for inglês. */
export function ptReady(text: string | null | undefined): string | null {
  if (!text) return ''
  const hit = cachedTranslation(text)
  if (hit != null) return hit
  if (!looksEnglish(text)) return text
  return null
}

/** Enfileira um texto para tradução (se parecer inglês e ainda não houver cache). */
export function requestTranslation(text: string | null | undefined): void {
  if (!text) return
  if (curatedTitle(text) != null) return
  hydrate()
  if (mem.has(text)) return
  if (!looksEnglish(text)) return
  const f = failedAt.get(text)
  if (f != null && Date.now() - f < 60_000) return
  if (pending.has(text) || queue.has(text)) return
  queue.add(text)
  if (flushTimer == null) flushTimer = window.setTimeout(() => void flush(), 40)
}

interface TrResult {
  text: string
  lang: string
}

function parseGoogle(raw: string): TrResult[] {
  const arr = JSON.parse(raw) as unknown
  const out: TrResult[] = []
  if (!Array.isArray(arr)) return out
  for (const entry of arr) {
    if (Array.isArray(entry)) {
      const text = typeof entry[0] === 'string' ? entry[0] : ''
      const lang = typeof entry[1] === 'string' ? entry[1] : ''
      out.push({ text, lang })
    } else if (typeof entry === 'string') {
      out.push({ text: entry, lang: '' })
    }
  }
  return out
}

async function googleBatch(texts: string[]): Promise<Map<string, string>> {
  const params = new URLSearchParams()
  for (const t of texts) params.append('q', t.slice(0, 1200))
  const raw = await fetchText(
    'https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=pt-BR',
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8' },
      body: params.toString(),
      timeoutMs: 8000,
    },
  )
  const res = parseGoogle(raw)
  const out = new Map<string, string>()
  texts.forEach((t, i) => {
    const r = res[i]
    if (!r) return
    const translated = r.text.trim()
    if (!translated) return
    // Se o serviço detectou que já é português, mantém o original.
    if (r.lang.toLowerCase().startsWith('pt')) {
      out.set(t, t)
    } else {
      out.set(t, translated)
    }
  })
  return out
}

async function myMemory(text: string): Promise<string | null> {
  const q = encodeURIComponent(text.slice(0, 450))
  const raw = await fetchText(
    `https://api.mymemory.translated.net/get?q=${q}&langpair=en|pt-BR`,
    { timeoutMs: 7000 },
  )
  const o = JSON.parse(raw) as { responseData?: { translatedText?: string } }
  const out = (o?.responseData?.translatedText ?? '').trim()
  if (!out || /^MYMEMORY WARNING/i.test(out)) return null
  return out
}

function markDone(text: string, pt: string): void {
  mem.set(text, pt)
  failedAt.delete(text)
  pending.delete(text)
  persistSoon()
}

async function flush(): Promise<void> {
  flushTimer = null
  if (queue.size === 0) return
  const batch: string[] = []
  for (const t of queue) {
    batch.push(t)
    queue.delete(t)
    if (batch.length >= 20) break
  }
  for (const t of batch) pending.add(t)
  if (queue.size > 0 && flushTimer == null) flushTimer = window.setTimeout(() => void flush(), 30)

  let done = new Map<string, string>()
  try {
    done = await googleBatch(batch)
  } catch {
    done = new Map()
  }
  const missing: string[] = []
  for (const t of batch) {
    const pt = done.get(t)
    if (pt) markDone(t, pt)
    else if (done.has(t) === false) missing.push(t)
  }
  // Reserva: MyMemory para quem faltou (poucos textos por vez).
  for (let i = 0; i < missing.length; i += 3) {
    const group = missing.slice(i, i + 3)
    await Promise.all(
      group.map(async (t) => {
        try {
          const pt = await myMemory(t)
          if (pt) markDone(t, pt)
          else {
            failedAt.set(t, Date.now())
            pending.delete(t)
          }
        } catch {
          failedAt.set(t, Date.now())
          pending.delete(t)
        }
      }),
    )
  }
  if (queue.size > 0 && flushTimer == null) flushTimer = window.setTimeout(() => void flush(), 20)
  emit()
}

/**
 * Traduz um texto e devolve { text, ready }. Enquanto um texto em inglês ainda
 * está sendo traduzido, ready=false e text='' — o componente mostra um marcador
 * em vez de piscar o inglês. Se falhar, ready volta a true com o original.
 */
export function useTranslated(source: string | null | undefined, enabled = true): { text: string; ready: boolean } {
  const text = source ?? ''
  const snap = useSyncExternalStore(subscribe, () => version, () => version)
  const [, force] = useState(0)

  // Reavalia quando o relógio de falha expirar (permite tentar de novo mais tarde).
  useEffect(() => {
    if (!text || !enabled) return
    if (mem.has(text) || !looksEnglish(text)) return
    const f = failedAt.get(text)
    if (f != null) {
      const wait = Math.max(0, 60_000 - (Date.now() - f))
      const id = window.setTimeout(() => force((n) => n + 1), wait + 50)
      return () => window.clearTimeout(id)
    }
  }, [text, enabled, snap])

  useEffect(() => {
    if (enabled && text) requestTranslation(text)
  }, [text, enabled])

  return useMemo(() => {
    if (!text) return { text: '', ready: true }
    const hit = cachedTranslation(text)
    if (hit != null) return { text: hit, ready: true }
    if (!enabled || !looksEnglish(text)) return { text, ready: true }
    const f = failedAt.get(text)
    if (f != null && Date.now() - f >= 60_000) {
      // Expirado: pede de novo; mantém o original enquanto tenta.
      requestTranslation(text)
    }
    if (f != null) return { text, ready: true }
    return { text: '', ready: false }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [text, enabled, snap])
}

/** Coloca na fila os nomes de uma lista de títulos (aquecimento dos catálogos). */
export function prefetchNames(items: { name?: string | null }[]): void {
  for (const it of items) {
    if (it.name) requestTranslation(it.name)
  }
}

/** Traduz um texto específico fora de componente (ex.: antes de montar clipes). */
export async function translateNow(text: string): Promise<string> {
  if (!text) return ''
  const hit = cachedTranslation(text)
  if (hit != null) return hit
  if (!looksEnglish(text)) return text
  try {
    const res = await googleBatch([text])
    const pt = res.get(text)
    if (pt) {
      markDone(text, pt)
      emit()
      return pt
    }
  } catch {
    /* tenta MyMemory */
  }
  try {
    const pt = await myMemory(text)
    if (pt) {
      markDone(text, pt)
      emit()
      return pt
    }
  } catch {
    /* fica o original */
  }
  return text
}

/** Limpa o cache de traduções (Ajustes → Dados). */
export function clearTranslationCache(): void {
  mem.clear()
  failedAt.clear()
  queue.clear()
  pending.clear()
  try {
    localStorage.removeItem(TR_CACHE_KEY)
  } catch {
    /* ignore */
  }
  emit()
}
