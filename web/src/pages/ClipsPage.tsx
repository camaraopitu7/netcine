import { useEffect, useMemo, useRef, useState } from 'react'
import type { ClipFeedItem, Meta, TrailerClip } from '../lib/types'
import type { Route } from '../lib/router'
import { detailsUrl, navigate } from '../lib/router'
import { useApp, useUser } from '../state/store'
import { buildClipFeed, clipSignature, clipTitleKey, readClipFeedCache, type ClipFeedProgress } from '../lib/clips'
import { Tr } from '../components/Tr'
import { ptText } from '../lib/translate'
import { norm } from '../lib/util'
import { BackdropImage } from '../components/Poster'
import { ClipCard, ClipModal } from '../components/ClipModal'
import { Icon, Spinner } from '../components/Icon'
import { EmptyState } from '../components/Misc'

/**
 * Clipes e trailers: destaques famosos/lançamentos primeiro, trailers dublados
 * em pt-BR na frente e depois títulos escolhidos pelo gosto e pelo que a pessoa
 * está assistindo agora.
 */
export function ClipsPage({ route }: { route: Route }) {
  const homeRows = useApp((s) => s.homeRows)
  const homeReady = useApp((s) => s.homeReady)
  const loadHome = useApp((s) => s.loadHome)
  const addonsReady = useApp((s) => s.addonsReady)
  const loadAddonsNow = useApp((s) => s.loadAddonsNow)
  const user = useUser()

  const initialCache = useMemo(() => (typeof window === 'undefined' ? null : readClipFeedCache()), [])
  const [items, setItems] = useState<ClipFeedItem[]>(initialCache?.items ?? [])
  const [done, setDone] = useState(!!initialCache?.items.length)
  const [activeId, setActiveId] = useState<string | null>(null)
  const [filter, setFilter] = useState<'todos' | 'dublados'>('todos')
  const [runId, setRunId] = useState(0)
  const started = useRef(false)
  const skipFreshCache = useRef(!!initialCache?.fresh)
  const ctrlRef = useRef<AbortController | null>(null)
  const poolRef = useRef<Meta[]>([])

  const pool = useMemo(() => {
    const seen = new Set<string>()
    const out: Meta[] = []
    for (const r of homeRows) {
      for (const m of r.items) {
        if (seen.has(m.id)) continue
        seen.add(m.id)
        out.push(m)
      }
    }
    return out
  }, [homeRows])

  useEffect(() => {
    if (!addonsReady) void loadAddonsNow()
    void loadHome()
  }, [addonsReady, loadAddonsNow, loadHome])

  // Guarda o maior catálogo já visto, para o feed não recomeçar a cada fileira que chega.
  if (pool.length > poolRef.current.length) poolRef.current = pool

  useEffect(() => {
    if (!homeReady && poolRef.current.length === 0 && runId === 0) return
    if (started.current && runId === 0) return
    if (skipFreshCache.current && runId === 0) {
      // Cache recente: a aba abre instantânea; o botão Atualizar força uma nova busca.
      started.current = true
      setDone(true)
      return
    }
    started.current = true
    ctrlRef.current?.abort()
    const ctrl = new AbortController()
    ctrlRef.current = ctrl
    if (runId > 0) setItems([])
    setDone(false)
    void buildClipFeed(
      () => poolRef.current,
      user ?? { name: '', ts: 0, list: [], history: {}, searches: [], ad: false, ratings: {}, trailers: [], ratedTitles: [] },
      (p: ClipFeedProgress) => {
        if (ctrl.signal.aborted) return
        setItems(p.items)
        setDone(p.done)
      },
      ctrl.signal,
    ).finally(() => {
      if (!ctrl.signal.aborted) setDone(true)
    })
    return () => ctrl.abort()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [homeReady, runId])

  const shown = useMemo(() => {
    const list = filter === 'dublados' ? items.filter((x) => x.dubbed) : items
    const seen = new Set<string>()
    const titles = new Set<string>()
    return list.filter((x) => {
      const sig = clipSignature(x.clip)
      // O mesmo trailer não se repete; obras diferentes com o mesmo nome em inglês (os dois Avatar) continuam valendo.
      const titleKey = norm(x.meta.name) + '|' + clipTitleKey(x.clip)
      if (seen.has(x.clip.id) || seen.has(sig) || titles.has(titleKey)) return false
      seen.add(x.clip.id)
      seen.add(sig)
      titles.add(titleKey)
      return true
    })
  }, [items, filter])

  const spotlight = shown[0] ?? null
  const rest = shown.slice(1)
  const dubbedCount = items.filter((x) => x.dubbed).length
  const activeIndex = activeId ? shown.findIndex((x) => x.clip.id === activeId) : -1
  const active = activeIndex >= 0 ? shown[activeIndex] : null

  const openClip = (it: ClipFeedItem) => {
    setActiveId(it.clip.id)
    const { addTrailerSeen } = useApp.getState()
    addTrailerSeen(it.meta)
  }

  const stepClip = (dir: -1 | 1) => {
    if (shown.length < 2 || activeIndex < 0) return
    const next = shown[(activeIndex + dir + shown.length) % shown.length]
    openClip(next)
  }

  const refresh = () => {
    ctrlRef.current?.abort()
    skipFreshCache.current = false
    started.current = false
    setRunId((n) => n + 1)
  }

  return (
    <div className="page clips-page">
      <div className="page-head clips-head">
        <div>
          <span className="kicker">Sessão de trailers</span>
          <h1>Clipes e trailers</h1>
          <p>Destaques de famosos e lançamentos, com os trailers dublados em pt-BR sempre na frente.</p>
        </div>
        <div className="clips-head-actions">
          <div className="segmented" role="tablist" aria-label="Filtrar clipes">
            <button role="tab" aria-selected={filter === 'todos'} className={filter === 'todos' ? 'active' : ''} onClick={() => setFilter('todos')}>
              Todos {items.length ? <em>{items.length}</em> : null}
            </button>
            <button role="tab" aria-selected={filter === 'dublados'} className={filter === 'dublados' ? 'active' : ''} onClick={() => setFilter('dublados')}>
              Dublados {dubbedCount ? <em>{dubbedCount}</em> : null}
            </button>
          </div>
          <button className="btn btn-ghost" onClick={refresh} disabled={!done && items.length === 0} title="Atualizar clipes">
            {done ? <Icon name="refresh" size={17} /> : <Spinner size={16} />} Atualizar
          </button>
        </div>
      </div>

      {!shown.length && !done ? (
        <div className="clips-loading">
          <div className="clip-hero skeleton" aria-hidden="true">
            <div className="shimmer clip-hero-art" />
            <div className="clip-hero-copy">
              <div className="shimmer line w30" />
              <div className="shimmer line w70 tall" />
              <div className="shimmer line w50" />
            </div>
          </div>
          <p className="loading-note"><Spinner size={16} /> Procurando trailers dublados no Dailymotion…</p>
          <div className="clip-grid">
            {Array.from({ length: 8 }).map((_, i) => (
              <div key={i} className="clip-card skeleton" aria-hidden="true">
                <div className="clip-thumb shimmer" />
                <div className="clip-info"><span className="shimmer line w80" /><span className="shimmer line w60" /></div>
              </div>
            ))}
          </div>
        </div>
      ) : shown.length === 0 ? (
        <EmptyState
          icon="clips"
          title={filter === 'dublados' ? 'Nenhum trailer dublado encontrado agora' : 'Não consegui carregar os clipes agora'}
          text={filter === 'dublados' ? 'Tente “Todos” para ver trailers em outros idiomas ou atualize a lista.' : 'A busca no Dailymotion pode estar lenta. Tente atualizar em instantes.'}
          action={
            <div className="empty-actions">
              <button className="btn btn-primary" onClick={filter === 'dublados' ? () => setFilter('todos') : refresh}>
                {filter === 'dublados' ? 'Ver todos os clipes' : 'Tentar de novo'}
              </button>
            </div>
          }
        />
      ) : (
        <>
          {spotlight ? (
            <section className="clip-hero" aria-label={`Destaque: ${ptText(spotlight.meta.name)}`}>
              <div className="clip-hero-art">
                <BackdropImage meta={spotlight.meta} className="clip-hero-bg" />
                <div className="clip-hero-shade" />
              </div>
              <div className="clip-hero-copy">
                <span className="kicker">
                  {spotlight.dubbed ? 'Trailer dublado em pt-BR' : 'Trailer em destaque'}
                  {spotlight.clip.duration ? ` · ${spotlight.clip.duration}` : ''}
                </span>
                <h2><Tr text={spotlight.meta.name} /></h2>
                <p className="clip-hero-source"><Tr text={spotlight.clip.sourceTitle ?? spotlight.clip.title} /></p>
                <div className="clip-hero-meta">
                  {spotlight.clip.verified && <span><Icon name="check" size={14} /> canal verificado</span>}
                  {spotlight.clip.owner && <span>{spotlight.clip.owner}</span>}
                  {spotlight.meta.releaseInfo && <span>{spotlight.meta.releaseInfo.slice(0, 4)}</span>}
                </div>
                <div className="clip-hero-actions">
                  <button className="btn btn-play" onClick={() => openClip(spotlight)}>
                    <Icon name="play" size={20} /> Assistir trailer
                  </button>
                  {!spotlight.meta.id.startsWith('clip:') && (
                    <button className="btn btn-secondary" onClick={() => navigate(detailsUrl(spotlight.meta.type, spotlight.meta.id))}>
                      <Icon name="info" size={18} /> Ver detalhes
                    </button>
                  )}
                </div>
              </div>
              <div className="clip-hero-count">
                <Icon name="clips" size={17} /> {shown.length} clipe{shown.length === 1 ? '' : 's'}
              </div>
            </section>
          ) : null}

          <section className="clips-grid-section" aria-label="Mais clipes e trailers">
            <div className="row-head">
              <div className="row-title">
                <Icon name="fire" size={19} />
                <h2>{filter === 'dublados' ? 'Trailers dublados' : 'Mais clipes e trailers'}</h2>
              </div>
              {!done && <span className="section-hint"><Spinner size={14} /> carregando mais…</span>}
            </div>
            <div className="clip-grid">
              {rest.map((it) => (
                <ClipCard
                  key={it.clip.id}
                  clip={it.clip}
                  heading={it.meta.name}
                  onPlay={() => openClip(it)}
                />
              ))}
            </div>
            {!done && (
              <div className="clip-more-skeletons" aria-hidden="true">
                {Array.from({ length: 4 }).map((_, i) => (
                  <div key={i} className="clip-card skeleton">
                    <div className="clip-thumb shimmer" />
                    <div className="clip-info"><span className="shimmer line w80" /><span className="shimmer line w60" /></div>
                  </div>
                ))}
              </div>
            )}
          </section>

          <p className="page-foot-note">
            Os clipes são incorporados do Dailymotion. O player começa sem som para conseguir iniciar sozinho; use “Ativar som” no canto do vídeo.
            {!route.params.get('x') ? '' : ''}
          </p>
        </>
      )}

      {active ? (
        <ClipModal
          key={active.clip.id}
          clip={active.clip}
          heading={active.meta.name}
          onClose={() => setActiveId(null)}
          onPrev={shown.length > 1 ? () => stepClip(-1) : undefined}
          onNext={shown.length > 1 ? () => stepClip(1) : undefined}
          position={shown.length > 1 ? `${activeIndex + 1} de ${shown.length}` : undefined}
        />
      ) : null}
    </div>
  )
}

// Mantém o tipo importado em uso mesmo quando o feed está vazio (documentação do contrato).
export type ClipsPageItem = { meta: Meta; clip: TrailerClip }
