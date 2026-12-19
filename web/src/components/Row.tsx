import { useCallback, useRef } from 'react'
import type { KeyboardEvent, ReactNode } from 'react'
import type { Meta } from '../lib/types'
import { MetaCard } from './MetaCard'
import { Icon } from './Icon'

interface RowProps {
  title: string
  titlePending?: boolean
  subtitle?: ReactNode
  items: Meta[]
  onOpen: (m: Meta) => void
  progressFor?: (m: Meta) => number | undefined
  badge?: string
  loading?: boolean
  wide?: boolean
  icon?: 'fire' | 'clock' | 'play' | 'star'
}

export function Row({ title, titlePending, subtitle, items, onOpen, progressFor, badge, loading, wide, icon }: RowProps) {
  const scroller = useRef<HTMLDivElement>(null)

  const scrollByPage = (dir: -1 | 1) => {
    const el = scroller.current
    if (!el) return
    el.scrollBy({ left: dir * Math.max(320, el.clientWidth * 0.8), behavior: 'smooth' })
  }

  const keyNav = useCallback((e: KeyboardEvent<HTMLButtonElement>, dir: -1 | 1) => {
    const el = scroller.current
    if (!el) return
    const cards = Array.from(el.querySelectorAll<HTMLButtonElement>('[data-card]'))
    const idx = cards.indexOf(e.currentTarget)
    const next = cards[idx + dir]
    if (next) {
      next.focus()
      next.scrollIntoView({ behavior: 'smooth', inline: 'center', block: 'nearest' })
    }
  }, [])

  return (
    <section className="row" aria-label={titlePending ? 'Carregando' : title}>
      <div className="row-head">
        <div className="row-title">
          {icon && <Icon name={icon} size={18} />}
          <h2>{titlePending ? <span className="shimmer-line" aria-label="Carregando" /> : title}</h2>
          {subtitle && <span className="row-sub">{subtitle}</span>}
        </div>
        <div className="row-arrows">
          <button className="round-btn" onClick={() => scrollByPage(-1)} aria-label={`Voltar em ${title}`}>
            <Icon name="chevronLeft" size={18} />
          </button>
          <button className="round-btn" onClick={() => scrollByPage(1)} aria-label={`Avançar em ${title}`}>
            <Icon name="chevronRight" size={18} />
          </button>
        </div>
      </div>
      <div className="row-scroller" ref={scroller}>
        {items.map((m, i) => (
          <MetaCard
            key={`${m.type}:${m.id}`}
            meta={m}
            onOpen={onOpen}
            progress={progressFor?.(m)}
            eager={i < 5}
            wide={wide}
            badge={badge}
            onKeyNav={keyNav}
          />
        ))}
        {loading && items.length === 0 &&
          Array.from({ length: 7 }).map((_, i) => <div key={i} className="meta-card skeleton" aria-hidden="true"><div className="meta-card-art shimmer" /></div>)}
      </div>
    </section>
  )
}
