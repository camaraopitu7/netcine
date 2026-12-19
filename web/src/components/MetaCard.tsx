import type { KeyboardEvent } from 'react'
import type { Meta } from '../lib/types'
import { Poster } from './Poster'
import { runtimeShort, genrePt } from '../lib/util'
import { useTranslated } from '../lib/translate'
import { localizeMetaName } from '../lib/titles'

interface MetaCardProps {
  meta: Meta
  onOpen: (m: Meta) => void
  progress?: number
  wide?: boolean
  eager?: boolean
  badge?: string
  onKeyNav?: (e: KeyboardEvent<HTMLButtonElement>, dir: -1 | 1) => void
}

export function MetaCard({ meta, onOpen, progress, wide, eager, badge, onKeyNav }: MetaCardProps) {
  const { text: name, ready } = useTranslated(localizeMetaName(meta.name, meta))
  const runtime = runtimeShort(meta.runtime)
  const pct = progress && progress > 0 ? Math.min(100, Math.round(progress * 100)) : 0
  const title = ready && name ? name : ''
  return (
    <button
      className={`meta-card ${wide ? 'wide' : ''}`}
      data-card
      onClick={() => onOpen(meta)}
      onKeyDown={(e) => {
        if (e.key === 'ArrowRight') {
          e.preventDefault()
          e.stopPropagation()
          onKeyNav?.(e, 1)
        } else if (e.key === 'ArrowLeft') {
          e.preventDefault()
          e.stopPropagation()
          onKeyNav?.(e, -1)
        }
      }}
      title={title || undefined}
      aria-label={title || undefined}
    >
      <div className="meta-card-art">
        <Poster meta={meta} eager={eager} />
        {badge && <span className="badge badge-top">{badge}</span>}
        {meta.rating && <span className="badge badge-rating">★ {meta.rating}</span>}
        {meta.ageRating && <span className="badge badge-age">{meta.ageRating}</span>}
        {pct > 0 && (
          <span className="card-progress" aria-hidden="true">
            <i style={{ width: `${pct}%` }} />
          </span>
        )}
        <span className="meta-card-hover">
          <span className="meta-card-play">▶</span>
          <span className="meta-card-info">
            <strong>{title || <span className="shimmer-line" aria-hidden="true" />}</strong>
            <em>{[meta.releaseInfo?.slice(0, 4), runtime, meta.genres[0] ? genrePt(meta.genres[0]) : null].filter(Boolean).join(' · ')}</em>
          </span>
        </span>
      </div>
      <span className="meta-card-title">{title || <span className="shimmer-line" aria-hidden="true" />}</span>
    </button>
  )
}
