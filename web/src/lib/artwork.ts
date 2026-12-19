import type { Meta } from './types'
import { imdbId } from './util'

/**
 * Capas nítidas e leves: normaliza a arte que os add-ons mandam para o tamanho
 * certo de cada uso (sem baixar originais gigantes) e oferece capas oficiais de
 * reserva do IMDb/MetaHub quando a primeira falha.
 */

const TMDB = /^(?:https?:)?\/\/image\.tmdb\.org\/t\/p\/[^/]+\/(.+)$/
const METAHUB = /^(?:https?:)?\/\/(?:images|live)\.metahub\.space\/(poster|background|logo)\/(?:small|medium|large)\/([^/]+)\/img.*$/
const JUSTWATCH = /^(?:https?:)?\/\/images\.justwatch\.com\/(poster\/[^/]+)\/s\d+(\/.*)?$/

function normalize(raw: string | null | undefined, kind: 'poster' | 'background' | 'logo'): string | null {
  let u = raw?.trim()
  if (!u) return null
  if (u.startsWith('//')) u = `https:${u}`
  else if (/^http:\/\//i.test(u)) u = `https://${u.slice(7)}`

  let m = TMDB.exec(u)
  if (m) {
    const size = kind === 'background' ? 'w1280' : 'w500'
    return `https://image.tmdb.org/t/p/${size}/${m[1]}`
  }
  m = METAHUB.exec(u)
  if (m) {
    const path = m[1]
    const id = m[2]
    if (path === 'background') return `https://live.metahub.space/background/large/${id}/img`
    if (path === 'logo') return `https://images.metahub.space/logo/medium/${id}/img`
    return `https://images.metahub.space/poster/medium/${id}/img`
  }
  m = JUSTWATCH.exec(u)
  if (m) {
    const tail = m[2] || '/img'
    const size = kind === 'background' ? 's718' : 's592'
    return `https://images.justwatch.com/${m[1]}/${size}${tail}`
  }
  return u
}

export function artworkPoster(url: string | null | undefined): string | null {
  return normalize(url, 'poster')
}

export function artworkBackground(url: string | null | undefined): string | null {
  return normalize(url, 'background')
}

export function artworkLogo(url: string | null | undefined): string | null {
  return normalize(url, 'logo')
}

export function posterFallbacks(id: string | null | undefined): string[] {
  const tt = imdbId(id)
  if (!tt) return []
  return [
    `https://images.metahub.space/poster/medium/${tt}/img`,
    `https://live.metahub.space/poster/medium/${tt}/img`,
    `https://images.metahub.space/poster/large/${tt}/img`,
  ]
}

export function backgroundFallbacks(id: string | null | undefined): string[] {
  const tt = imdbId(id)
  if (!tt) return []
  return [
    `https://live.metahub.space/background/medium/${tt}/img`,
    `https://images.metahub.space/background/medium/${tt}/img`,
    `https://live.metahub.space/poster/medium/${tt}/img`,
    `https://images.metahub.space/poster/medium/${tt}/img`,
  ]
}

export function logoFallbacks(id: string | null | undefined): string[] {
  const tt = imdbId(id)
  if (!tt) return []
  return [
    `https://images.metahub.space/logo/medium/${tt}/img`,
    `https://live.metahub.space/logo/medium/${tt}/img`,
  ]
}

function chain(primary: (string | null | undefined)[], fallback: string[]): string[] {
  const out: string[] = []
  for (const u of [...primary, ...fallback]) {
    if (u && !out.includes(u)) out.push(u)
  }
  return out
}

export function posterChain(m: Pick<Meta, 'id' | 'poster' | 'background'> & { fallbackUrl?: string | null }): string[] {
  return chain(
    [artworkPoster(m.poster), artworkPoster(m.background), m.fallbackUrl ? artworkPoster(m.fallbackUrl) : null],
    posterFallbacks(m.id),
  )
}

export function backgroundChain(m: Pick<Meta, 'id' | 'poster' | 'background'> & { fallbackUrl?: string | null }): string[] {
  return chain(
    [artworkBackground(m.background), artworkBackground(m.poster), m.fallbackUrl ? artworkBackground(m.fallbackUrl) : null],
    backgroundFallbacks(m.id),
  )
}

export function logoChain(m: Pick<Meta, 'id' | 'logo'>): string[] {
  return chain([artworkLogo(m.logo)], logoFallbacks(m.id))
}

export function initials(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean)
  if (parts.length === 0) return '?'
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase()
  return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase()
}
