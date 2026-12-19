import { useEffect, useMemo, useState } from 'react'
import type { Meta } from '../lib/types'
import { backgroundChain, initials, logoChain, posterChain } from '../lib/artwork'

interface SmartImageProps {
  sources: string[]
  alt: string
  className?: string
  eager?: boolean
  sizes?: string
  onExhausted?: () => void
}

/** Imagem que percorre uma corrente de capas de reserva até uma carregar. */
export function SmartImage({ sources, alt, className, eager, sizes, onExhausted }: SmartImageProps) {
  const key = sources.join('|')
  const [idx, setIdx] = useState(0)
  const [loaded, setLoaded] = useState(false)
  useEffect(() => {
    setIdx(0)
    setLoaded(false)
  }, [key])
  useEffect(() => {
    if (sources.length === 0 || idx >= sources.length) onExhausted?.()
  }, [idx, sources.length])
  const src = sources[idx]
  if (!src) return null
  return (
    <img
      className={`${className ?? ''} ${loaded ? 'img-loaded' : 'img-loading'}`}
      src={src}
      alt={alt}
      loading={eager ? 'eager' : 'lazy'}
      decoding="async"
      draggable={false}
      referrerPolicy="no-referrer"
      sizes={sizes}
      onLoad={() => setLoaded(true)}
      onError={() => {
        setLoaded(false)
        setIdx((i) => i + 1)
      }}
    />
  )
}

export function Poster({ meta, className, eager }: { meta: Pick<Meta, 'id' | 'name' | 'poster' | 'background' | 'type'> & { fallbackUrl?: string | null }; className?: string; eager?: boolean }) {
  const sources = useMemo(() => posterChain(meta), [meta.id, meta.poster, meta.background])
  const [failed, setFailed] = useState(false)
  useEffect(() => setFailed(false), [meta.id])
  return (
    <div className={`poster ${className ?? ''}`}>
      {sources.length > 0 && !failed ? (
        <SmartImage sources={sources} alt={meta.name} eager={eager} sizes="(max-width: 700px) 34vw, 220px" onExhausted={() => setFailed(true)} />
      ) : null}
      {failed && (
        <div className="poster-fallback" aria-label={meta.name}>
          <span>{initials(meta.name)}</span>
        </div>
      )}
    </div>
  )
}

export function BackdropImage({ meta, className }: { meta: Pick<Meta, 'id' | 'name' | 'poster' | 'background'> & { fallbackUrl?: string | null }; className?: string }) {
  const sources = useMemo(() => backgroundChain(meta), [meta.id, meta.poster, meta.background])
  return <SmartImage sources={sources} alt="" className={className} eager sizes="100vw" />
}

export function LogoImage({ meta, className }: { meta: Pick<Meta, 'id' | 'name' | 'logo'>; className?: string }) {
  const sources = useMemo(() => logoChain(meta), [meta.id, meta.logo])
  const [failed, setFailed] = useState(false)
  useEffect(() => setFailed(false), [meta.id])
  if (!sources.length || failed) return null
  return <SmartImage sources={sources} alt={meta.name} className={className} eager onExhausted={() => setFailed(true)} />
}

export function ProfileAvatar({ name, color, size = 34 }: { name: string; color?: string; size?: number }) {
  return (
    <span
      className="avatar"
      style={{ width: size, height: size, background: color || '#E50914', fontSize: Math.round(size * 0.42) }}
      aria-hidden="true"
    >
      {initials(name || '?')}
    </span>
  )
}
