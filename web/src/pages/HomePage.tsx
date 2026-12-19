import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { Route } from '../lib/router'
import { detailsUrl, navigate, playerUrl, searchUrl } from '../lib/router'
import { useApp, useUser } from '../state/store'
import { prefetchNames, useTranslated } from '../lib/translate'
import { localizeMetaName } from '../lib/titles'
import { prefetchClipFeed } from '../lib/clips'
import { Row } from '../components/Row'
import { BackdropImage, LogoImage } from '../components/Poster'
import { Icon } from '../components/Icon'
import { SectionTitle, toast } from '../components/Misc'
import type { HomeRow, Meta } from '../lib/types'
import { typeLabel, typeLabelSingular } from '../lib/util'

function rowOf(m: Meta): number {
  return m.type === 'movie' ? 1 : 2
}

export function HomePage({ route }: { route: Route }) {
  const addons = useApp((s) => s.addons)
  const addonsReady = useApp((s) => s.addonsReady)
  const homeRows = useApp((s) => s.homeRows)
  const homeReady = useApp((s) => s.homeReady)
  const loadHome = useApp((s) => s.loadHome)
  const loadAddonsNow = useApp((s) => s.loadAddonsNow)
  const reduceMotion = useApp((s) => s.settings.reduceMotion)
  const user = useUser()
  const toggleList = useApp((s) => s.toggleList)

  const filter: 'all' | 'movie' | 'series' = route.path === '/filmes' ? 'movie' : route.path === '/series' ? 'series' : 'all'

  useEffect(() => {
    // Dispara a atualização dos add-ons (se ainda não houve) e das fileiras.
    if (!addonsReady) void loadAddonsNow()
    void loadHome()
  }, [addonsReady, loadAddonsNow, loadHome])

  const warmed = useRef(false)

  const rows = useMemo(() => {
    const list = filter === 'all' ? homeRows : homeRows.filter((r) => r.type === filter)
    // Remove fileiras repetidas (mesmo catálogo com títulos quase iguais) mantendo a ordem.
    const seen = new Set<string>()
    const out: HomeRow[] = []
    for (const r of list) {
      const sig = r.items.slice(0, 12).map((x) => x.id).sort().join(',')
      if (!sig || seen.has(sig)) continue
      seen.add(sig)
      out.push(r)
    }
    return out
  }, [homeRows, filter])

  // Aquece traduções visíveis e as buscas de trailers em segundo plano.
  useEffect(() => {
    if (!rows.length || warmed.current) return
    warmed.current = true
    const visible = rows.flatMap((r) => r.items.slice(0, 8)).map((m) => ({ ...m, name: localizeMetaName(m.name, m) }))
    prefetchNames(visible)
    window.setTimeout(() => { void prefetchClipFeed() }, 3000)
  }, [rows])

  // Hero: títulos com arte de fundo e sinopse, priorizando os catálogos em português.
  const heroPool = useMemo(() => {
    const preferred = rows.filter((r) => /fenixflix|cinemeta|trakt|tmdb/i.test(r.key) || r.items.some((m) => m.background && m.description))
    const pool: Meta[] = []
    const seen = new Set<string>()
    for (const r of [...preferred, ...rows]) {
      for (const m of r.items) {
        if (seen.has(m.id) || m.videos.length > 0 && false) continue
        if (!m.background && !m.description) continue
        seen.add(m.id)
        pool.push(m)
        if (pool.length >= 8) return pool
      }
    }
    return pool
  }, [rows])

  const [heroIdx, setHeroIdx] = useState(0)
  const [pauseHero, setPauseHero] = useState(false)
  const hero = heroPool[Math.min(heroIdx, Math.max(0, heroPool.length - 1))]

  useEffect(() => {
    if (heroIdx >= heroPool.length) setHeroIdx(0)
  }, [heroPool.length, heroIdx])

  useEffect(() => {
    if (pauseHero || reduceMotion || heroPool.length < 2) return
    const id = window.setInterval(() => setHeroIdx((i) => (i + 1) % heroPool.length), 11000)
    return () => window.clearInterval(id)
  }, [pauseHero, reduceMotion, heroPool.length])

  const open = useCallback((m: Meta) => {
    if (m.id.startsWith('clip:')) navigate(searchUrl(m.name))
    else navigate(detailsUrl(m.type, m.id))
  }, [])

  const progressFor = useCallback(
    (m: Meta) => {
      if (!user) return undefined
      const e = Object.values(user.history).filter((x) => x.id === m.id && !x.done && x.dur > 0).sort((a, b) => b.t - a.t)[0]
      return e ? e.pos / e.dur : undefined
    },
    [user],
  )

  const initialLoading = !homeReady && rows.length === 0 && addons.length > 0

  return (
    <div className="page home-page">
      {hero ? (
        <HeroBanner
          key={hero.id}
          meta={hero}
          total={heroPool.length}
          index={heroIdx}
          onDot={setHeroIdx}
          onHover={setPauseHero}
          inList={!!user?.list.some((x) => x.id === hero.id)}
          onToggleList={() => {
            const added = toggleList(hero)
            toast(added ? 'Adicionado à Minha lista' : 'Removido da Minha lista')
          }}
        />
      ) : (
        <div className="hero hero-placeholder">
          <div className="hero-copy">
            <h1>Filmes, séries e clipes em um só lugar</h1>
            <p>Carregando os catálogos dos seus add-ons…</p>
          </div>
        </div>
      )}

      <div className="home-rows">
        {rows.map((r) => (
          <HomeRowView key={r.key} row={r} onOpen={open} progressFor={progressFor} userInList={user?.list} />
        ))}
        {rows.length === 0 && addons.length > 0 && !homeReady && (
          <div className="rows-loading">
            {[0, 1, 2].map((i) => (
              <div key={i} className="row-ghost" aria-hidden="true">
                <div className="shimmer row-ghost-title" />
                <div className="row-ghost-cards">
                  {Array.from({ length: 7 }).map((_, j) => (
                    <div key={j} className="shimmer row-ghost-card" />
                  ))}
                </div>
              </div>
            ))}
          </div>
        )}
        {addonsReady && addons.length === 0 && (
          <div className="empty">
            <h3>Nenhum add-on instalado</h3>
            <p>Instale add-ons de catálogo para ver filmes e séries aqui.</p>
            <button className="btn btn-primary" onClick={() => navigate('/addons')}>Abrir Add-ons</button>
          </div>
        )}
        {initialLoading && rows.length === 0 && (
          <p className="loading-note"><Icon name="spinner" size={16} className="spin" /> Conectando aos add-ons…</p>
        )}
        {addonsReady && addons.length > 0 && rows.length === 0 && homeReady && (
          <div className="empty">
            <h3>Os catálogos não responderam agora</h3>
            <p>Verifique a conexão e tente atualizar. Você também pode buscar um título pelo nome.</p>
            <div className="empty-actions">
              <button className="btn btn-primary" onClick={() => void loadAddonsNow(true).then(() => loadHome(true))}>Tentar de novo</button>
              <button className="btn btn-ghost" onClick={() => navigate('/buscar')}>Buscar título</button>
            </div>
          </div>
        )}
      </div>
    </div>
  )
}

function HomeRowView({ row, onOpen, progressFor, userInList }: { row: HomeRow; onOpen: (m: Meta) => void; progressFor: (m: Meta) => number | undefined; userInList?: { id: string }[] }) {
  const { text, ready } = useTranslated(row.title)
  return <Row title={ready ? (text || row.title) : row.title} titlePending={!ready} items={row.items} onOpen={onOpen} progressFor={progressFor} />
}

function HeroBanner({
  meta,
  index,
  total,
  onDot,
  onHover,
  inList,
  onToggleList,
}: {
  meta: Meta
  index: number
  total: number
  onDot: (i: number) => void
  onHover: (v: boolean) => void
  inList: boolean
  onToggleList: () => void
}) {
  const { text: overview, ready: overviewReady } = useTranslated(meta.description)
  const localizedName = localizeMetaName(meta.name, meta)
  const { text: name, ready: nameReady } = useTranslated(localizedName)
  const displayName = nameReady && name && name.length > 1 ? name : ''
  const year = meta.releaseInfo?.slice(0, 4)
  const metaLine = [meta.type === 'movie' ? 'Filme' : meta.type === 'series' ? 'Série' : typeLabelSingular(meta.type), year, meta.ageRating, meta.genres.slice(0, 3).join(' · ')].filter(Boolean).join('  ·  ')

  return (
    <section
      className="hero"
      aria-label={`Destaque: ${displayName || 'título em destaque'}`}
      onMouseEnter={() => onHover(true)}
      onMouseLeave={() => onHover(false)}
      onFocus={() => onHover(true)}
      onBlur={() => onHover(false)}
    >
      <div className="hero-art" key={meta.id}>
        <BackdropImage meta={meta} className="hero-bg" />
        <div className="hero-shade" />
      </div>
      <div className="hero-copy">
        <span className="hero-kicker">{meta.videos.length ? 'Série em destaque' : 'Destaque de hoje'}</span>
        {meta.logo ? (
          <div className="hero-logo-wrap"><LogoImage meta={meta} className="hero-logo" /></div>
        ) : null}
        <h1 className={meta.logo ? 'hero-title with-logo' : 'hero-title'}>
          {nameReady && displayName ? displayName : <span className="shimmer-line" aria-label="Carregando título" />}
        </h1>
        <div className="hero-meta">
          {meta.rating && <span className="hero-rating">★ {meta.rating}</span>}
          <span>{metaLine}</span>
        </div>
        {overview ? (
          <p className={`hero-overview ${overviewReady ? '' : 'pending'}`}>{overviewReady ? overview : <span className="shimmer-line" />}</p>
        ) : null}
        <div className="hero-actions">
          <button className="btn btn-play" onClick={() => navigate(playerUrl(meta.type, meta.id))}>
            <Icon name="play" size={20} /> Assistir
          </button>
          <button className="btn btn-secondary" onClick={() => navigate(detailsUrl(meta.type, meta.id))}>
            <Icon name="info" size={19} /> Mais informações
          </button>
          <button className={`btn btn-ghost ${inList ? 'is-in' : ''}`} onClick={onToggleList} aria-pressed={inList}>
            <Icon name={inList ? 'check' : 'plus'} size={19} /> {inList ? 'Na minha lista' : 'Minha lista'}
          </button>
        </div>
      </div>
      {total > 1 && (
        <div className="hero-dots" role="tablist" aria-label="Escolher destaque">
          {Array.from({ length: total }).map((_, i) => (
            <button
              key={i}
              role="tab"
              aria-selected={i === index}
              aria-label={`Destaque ${i + 1} de ${total}`}
              className={`hero-dot ${i === index ? 'active' : ''}`}
              onClick={() => onDot(i)}
            />
          ))}
        </div>
      )}
    </section>
  )
}
