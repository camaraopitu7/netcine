import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { Meta, TrailerClip, Video } from '../lib/types'
import type { Route } from '../lib/router'
import { detailsUrl, goBack, navigate, playerUrl } from '../lib/router'
import { useApp, useUser } from '../state/store'
import { fallbackMeta, loadMeta, searchAll } from '../lib/repository'
import { buildTrailerList, isDubbed, quickTrailerList } from '../lib/clips'
import { loadCollection } from '../lib/collections'
import { similarRecs } from '../lib/recs'
import { dateBr, fmtTime, genrePt, runtimeShort, typeLabel } from '../lib/util'
import { BackdropImage, LogoImage, Poster } from '../components/Poster'
import { Icon } from '../components/Icon'
import { Tr } from '../components/Tr'
import { Row } from '../components/Row'
import { ClipCard, ClipModal } from '../components/ClipModal'
import { SectionTitle, toast } from '../components/Misc'

function mergeVideos(a: Video[], b: Video[]): Video[] {
  const map = new Map<string, Video>()
  for (const v of [...a, ...b]) {
    const k = `${v.season}:${v.episode}:${v.id}`
    const cur = map.get(k)
    if (!cur) map.set(k, { ...v })
    else {
      cur.overview = cur.overview?.trim() ? cur.overview : v.overview
      cur.thumbnail = cur.thumbnail ?? v.thumbnail
      cur.runtime = cur.runtime ?? v.runtime
      cur.released = cur.released ?? v.released
      cur.title = cur.title && cur.title !== 'Episódio' ? cur.title : v.title
    }
  }
  return [...map.values()].sort((x, y) => x.season - y.season || x.episode - y.episode)
}

function completeMeta(a: Meta, b: Meta): Meta {
  return {
    ...a,
    poster: a.poster ?? b.poster,
    background: a.background ?? b.background,
    logo: a.logo ?? b.logo,
    description: (a.description?.trim().length ?? 0) >= (b.description?.trim().length ?? 0) ? (a.description ?? b.description) : (b.description ?? a.description),
    releaseInfo: a.releaseInfo ?? b.releaseInfo,
    rating: a.rating ?? b.rating,
    runtime: a.runtime ?? b.runtime,
    genres: a.genres.length ? a.genres : b.genres,
    cast: a.cast.length ? a.cast : b.cast,
    director: a.director ?? b.director,
    ageRating: a.ageRating ?? b.ageRating,
    videos: a.videos.length ? mergeVideos(a.videos, b.videos) : b.videos,
  }
}

export function DetailsPage({ route }: { route: Route }) {
  const type = route.parts[1] || 'movie'
  const id = route.parts[2] || ''
  const addons = useApp((s) => s.addons)
  const addonsReady = useApp((s) => s.addonsReady)
  const loadAddonsNow = useApp((s) => s.loadAddonsNow)
  const homeRows = useApp((s) => s.homeRows)
  const user = useUser()
  const toggleList = useApp((s) => s.toggleList)
  const setRating = useApp((s) => s.setRating)
  const addTrailerSeen = useApp((s) => s.addTrailerSeen)

  const [meta, setMeta] = useState<Meta | null>(null)
  const [loading, setLoading] = useState(true)
  const [notFound, setNotFound] = useState(false)
  const [clips, setClips] = useState<TrailerClip[]>([])
  const [trailersLoading, setTrailersLoading] = useState(true)
  const [collection, setCollection] = useState<Meta[]>([])
  const [activeClip, setActiveClip] = useState<TrailerClip | null>(null)
  const [season, setSeason] = useState<number | null>(null)
  const alive = useRef(true)

  useEffect(() => {
    if (!addonsReady) void loadAddonsNow()
  }, [addonsReady, loadAddonsNow])

  // Ao trocar de título: limpa tudo e sobe para o topo.
  useEffect(() => {
    alive.current = true
    setMeta(null)
    setLoading(true)
    setNotFound(false)
    setClips([])
    setTrailersLoading(true)
    setCollection([])
    setActiveClip(null)
    setSeason(null)
    window.scrollTo({ top: 0 })
    return () => {
      alive.current = false
    }
  }, [type, id])

  // 1) Metadados principais (e complemento por outra fonte quando faltar algo).
  useEffect(() => {
    if (!type || !id) return
    let cancelled = false
    const run = async () => {
      let m = await loadMeta(addons, type, id).catch(() => null)
      if (cancelled) return
      if (!m) {
        // Add-ons ainda carregando na primeira visita: tenta de novo direto pelo Cinemeta.
        if (!addonsReady) return
        setLoading(false)
        setNotFound(true)
        return
      }
      setMeta(m)
      setLoading(false)
      const needsMore = !m.description?.trim() || (m.type === 'series' && m.videos.length === 0)
      if (needsMore) {
        const fb = await fallbackMeta(addons, type, id, m.name, m).catch(() => null)
        if (!cancelled && fb) setMeta((prev) => (prev ? completeMeta(prev, fb) : prev))
      }
    }
    void run()
    return () => {
      cancelled = true
    }
  }, [type, id, addons, addonsReady])

  // 2) Trailers/clipes do título (rápido primeiro, lista completa depois).
  useEffect(() => {
    if (!meta) return
    let cancelled = false
    setTrailersLoading(true)
    setClips([])
    ;(async () => {
      const quick = await quickTrailerList(meta).catch(() => [] as TrailerClip[])
      if (cancelled) return
      if (quick.length) {
        setClips(quick)
        setTrailersLoading(false)
      }
      const full = await buildTrailerList(meta).catch(() => [] as TrailerClip[])
      if (cancelled) return
      if (full.length) setClips(full)
      setTrailersLoading(false)
    })()
    return () => {
      cancelled = true
    }
  }, [meta?.id])

  // 3) Coleção real (Wikidata) e parecidos.
  useEffect(() => {
    if (!meta) return
    let cancelled = false
    ;(async () => {
      const list = await loadCollection(meta, (q) => searchAll(addons, q)).catch(() => [] as Meta[])
      if (!cancelled) setCollection(list.filter((x) => x.id !== meta.id).slice(0, 14))
    })()
    return () => {
      cancelled = true
    }
  }, [meta?.id, addons])

  const similar = useMemo(() => {
    if (!meta) return []
    const pool: Meta[] = []
    const seen = new Set<string>()
    for (const r of homeRows) for (const m of r.items) if (!seen.has(m.id)) { seen.add(m.id); pool.push(m) }
    for (const m of collection) if (!seen.has(m.id)) { seen.add(m.id); pool.push(m) }
    return similarRecs(meta, pool, 14)
  }, [meta, homeRows, collection])

  // Episódios / temporadas
  const seasons = useMemo(() => {
    if (!meta) return [] as number[]
    return [...new Set(meta.videos.filter((v) => v.season > 0 && v.episode > 0).map((v) => v.season))].sort((a, b) => a - b)
  }, [meta])

  const resume = useMemo(() => {
    if (!meta || !user) return null
    const entries = Object.values(user.history).filter((e) => e.id === meta.id && !e.done && e.dur > 0 && e.pos >= 15_000).sort((a, b) => b.t - a.t)
    return entries[0] ?? null
  }, [meta, user])

  const selectedSeason = season ?? resume?.season ?? seasons[0] ?? 1
  const episodes = useMemo(() => {
    if (!meta) return [] as Video[]
    const list = meta.videos.filter((v) => v.season === selectedSeason && v.season > 0 && v.episode > 0)
    return list.sort((a, b) => a.episode - b.episode)
  }, [meta, selectedSeason])

  const inList = !!user?.list.some((x) => x.id === meta?.id)
  const rating = user?.ratings[meta?.id ?? ''] ?? 0

  const openClip = useCallback(
    (c: TrailerClip) => {
      setActiveClip(c)
      if (meta) addTrailerSeen(meta)
    },
    [meta, addTrailerSeen],
  )

  const handlePlay = () => {
    if (!meta) return
    // Em séries, o progresso fica guardado pelo id do episódio; em filmes, pelo id do título.
    const resumeVideoId = resume && resume.key !== meta.id ? resume.key : null
    navigate(playerUrl(meta.type, meta.id, resumeVideoId))
  }

  const handleEpisode = (v: Video) => navigate(playerUrl(meta!.type, meta!.id, v.id))

  if (loading && !meta) {
    return (
      <div className="page details-page">
        <div className="detail-hero loading">
          <div className="detail-hero-art shimmer" />
          <div className="detail-hero-copy">
            <div className="shimmer line w40" />
            <div className="shimmer line w70 tall" />
            <div className="shimmer line w30" />
            <div className="shimmer line w90" />
            <div className="shimmer line w80" />
          </div>
        </div>
      </div>
    )
  }

  if (!meta || notFound) {
    return (
      <div className="page details-page">
        <div className="empty" style={{ marginTop: 80 }}>
          <span className="empty-icon"><Icon name="info" size={34} /></span>
          <h3>{loading ? 'Procurando o título…' : 'Não consegui abrir este título'}</h3>
          <p>{loading ? 'Os add-ons ainda estão respondendo.' : 'Nenhum add-on devolveu os detalhes agora. Tente de novo em instantes ou busque pelo nome.'}</p>
          <div className="empty-actions">
            <button className="btn btn-primary" onClick={() => navigate('/buscar')}>Buscar</button>
            <button className="btn btn-ghost" onClick={() => goBack('/')}>Voltar</button>
          </div>
        </div>
      </div>
    )
  }

  const year = meta.releaseInfo?.slice(0, 4)
  const runtime = runtimeShort(meta.runtime)
  const heroMeta = [
    meta.type === 'movie' ? 'Filme' : meta.type === 'series' ? 'Série' : typeLabel(meta.type),
    year,
    meta.ageRating,
    runtime,
    meta.genres.slice(0, 3).map(genrePt).join(' · '),
  ].filter(Boolean)

  return (
    <div className="page details-page">
      <div className="detail-hero">
        <div className="detail-hero-art">
          <BackdropImage meta={meta} className="detail-bg" />
          <div className="detail-shade" />
        </div>
        <button className="detail-back" onClick={() => goBack('/')} aria-label="Voltar">
          <Icon name="back" size={20} /> Voltar
        </button>
        <div className="detail-hero-inner">
          <div className="detail-poster">
            <Poster meta={meta} eager />
          </div>
          <div className="detail-copy">
            {meta.logo && <div className="detail-logo-wrap"><LogoImage meta={meta} className="detail-logo" /></div>}
            <h1 className="detail-title"><Tr text={meta.name} /></h1>
            <div className="detail-meta">
              {meta.rating && <span className="rating-chip">★ {meta.rating}</span>}
              {heroMeta.map((x, i) => (
                <span key={i}>{x}</span>
              ))}
            </div>
            <p className="detail-overview">
              <Tr text={meta.description} pending fallback={<em className="muted">Sem sinopse disponível para este título.</em>} />
            </p>

            <div className="detail-actions">
              <button className="btn btn-play" onClick={handlePlay}>
                <Icon name="play" size={20} />
                {resume ? (meta.type === 'series' ? `Continuar T${resume.season} E${resume.episode}` : `Continuar de ${fmtTime(resume.pos / 1000)}`) : 'Assistir'}
              </button>
              {clips[0] ? (
                <button className="btn btn-secondary" onClick={() => openClip(clips[0])}>
                  <Icon name="clips" size={19} /> Trailer
                </button>
              ) : (
                <button className="btn btn-secondary" disabled={trailersLoading} onClick={() => openClip(clips[0])}>
                  <Icon name={trailersLoading ? 'spinner' : 'clips'} size={19} className={trailersLoading ? 'spin' : ''} /> {trailersLoading ? 'Procurando trailer…' : 'Trailer'}
                </button>
              )}
              <button className={`btn btn-ghost ${inList ? 'is-in' : ''}`} aria-pressed={inList} onClick={() => { const added = toggleList(meta); toast(added ? 'Adicionado à Minha lista' : 'Removido da Minha lista') }}>
                <Icon name={inList ? 'check' : 'plus'} size={19} /> {inList ? 'Na minha lista' : 'Minha lista'}
              </button>
            </div>

            <div className="rate-row" aria-label="Avaliar este título">
              <span className="rate-label">Você gostou?</span>
              <button className={`rate-btn ${rating === 2 ? 'on love' : ''}`} aria-pressed={rating === 2} onClick={() => setRating(meta.id, 2, meta)} title="Amei">
                <Icon name="heart" size={17} /> Amei
              </button>
              <button className={`rate-btn ${rating === 1 ? 'on up' : ''}`} aria-pressed={rating === 1} onClick={() => setRating(meta.id, 1, meta)} title="Gostei">
                <Icon name="thumbUp" size={17} /> Gostei
              </button>
              <button className={`rate-btn ${rating === -1 ? 'on down' : ''}`} aria-pressed={rating === -1} onClick={() => setRating(meta.id, -1, meta)} title="Não gostei">
                <Icon name="thumbDown" size={17} /> Não gostei
              </button>
            </div>
          </div>
        </div>
      </div>

      <div className="detail-body">
        {meta.type === 'series' && seasons.length > 0 && (
          <section className="episodes-section" aria-label="Episódios">
            <SectionTitle icon="tv">Episódios</SectionTitle>
            {seasons.length > 1 && (
              <div className="season-tabs" role="tablist" aria-label="Temporadas">
                {seasons.map((s) => (
                  <button key={s} role="tab" aria-selected={s === selectedSeason} className={`season-tab ${s === selectedSeason ? 'active' : ''}`} onClick={() => setSeason(s)}>
                    Temporada {s}
                  </button>
                ))}
              </div>
            )}
            <ol className="episode-list">
              {episodes.map((v) => {
                const e = user?.history[v.id]
                const pct = e && e.dur > 0 ? Math.min(100, Math.round((e.pos / e.dur) * 100)) : 0
                const active = resume?.key === v.id
                return (
                  <li key={v.id}>
                    <button className={`episode ${active ? 'current' : ''}`} onClick={() => handleEpisode(v)}>
                      <span className="episode-num">{String(v.episode).padStart(2, '0')}</span>
                      <span className="episode-thumb">
                        {v.thumbnail ? <img src={v.thumbnail} alt="" loading="lazy" referrerPolicy="no-referrer" /> : <span className="episode-thumb-empty" />}
                        <span className="episode-play"><Icon name="play" size={18} /></span>
                        {pct > 0 && <span className="card-progress"><i style={{ width: `${pct}%` }} /></span>}
                      </span>
                      <span className="episode-info">
                        <span className="episode-head">
                          <strong><Tr text={v.title} /></strong>
                          <em>{[v.runtime ? runtimeShort(v.runtime) : null, dateBr(v.released)].filter(Boolean).join(' · ')}</em>
                        </span>
                        {v.overview && (
                          <span className="episode-overview"><Tr text={v.overview} pending /></span>
                        )}
                        {e?.done && <span className="episode-done"><Icon name="check" size={13} /> Assistido</span>}
                      </span>
                    </button>
                  </li>
                )
              })}
            </ol>
            {episodes.length === 0 && <p className="muted">Os episódios desta temporada não vieram dos add-ons.</p>}
          </section>
        )}

        <section className="trailers-section" aria-label="Trailers e clipes">
          <SectionTitle icon="clips" right={<span className="section-hint">Trailers dublados em pt-BR aparecem primeiro</span>}>
            Trailers e clipes
          </SectionTitle>
          {clips.length > 0 ? (
            <div className="clip-strip">
              {clips.map((c) => (
                <ClipCard key={c.id} clip={c} heading={c.title} onPlay={() => openClip(c)} compact />
              ))}
            </div>
          ) : trailersLoading ? (
            <div className="clip-strip">
              {[0, 1, 2].map((i) => (
                <div key={i} className="clip-card skeleton" aria-hidden="true">
                  <div className="clip-thumb shimmer" />
                  <div className="clip-info"><span className="shimmer line w80" /><span className="shimmer line w60" /></div>
                </div>
              ))}
            </div>
          ) : (
            <p className="muted">Nenhum trailer em português ou de fonte confiável foi encontrado para este título agora.</p>
          )}
        </section>

        {(meta.cast.length > 0 || meta.director || meta.genres.length > 0) && (
          <section className="facts-section" aria-label="Informações">
            <div className="facts-grid">
              {meta.director && (
                <div className="fact">
                  <span>Direção</span>
                  <strong>{meta.director}</strong>
                </div>
              )}
              {meta.genres.length > 0 && (
                <div className="fact">
                  <span>Gêneros</span>
                  <div className="chips">{meta.genres.map((g) => <em key={g} className="chip">{genrePt(g)}</em>)}</div>
                </div>
              )}
              {meta.ageRating && (
                <div className="fact">
                  <span>Classificação</span>
                  <strong>{meta.ageRating}</strong>
                </div>
              )}
            </div>
            {meta.cast.length > 0 && (
              <div className="cast-block">
                <h3>Elenco</h3>
                <div className="chips">
                  {meta.cast.slice(0, 16).map((c) => <em key={c} className="chip chip-cast">{c}</em>)}
                </div>
              </div>
            )}
          </section>
        )}

        {collection.length > 0 && (
          <Row
            title={meta.type === 'series' ? 'Da mesma franquia' : 'Coleção'}
            subtitle="Franquias e obras relacionadas segundo o Wikidata"
            items={collection}
            onOpen={(m) => navigate(detailsUrl(m.type, m.id))}
          />
        )}
        {similar.length > 0 && (
          <Row
            title="Parecidos com este"
            subtitle={<>Pelo gênero e pelo estilo de <Tr text={meta.name} /></>}
            items={similar}
            onOpen={(m) => navigate(detailsUrl(m.type, m.id))}
          />
        )}
        {similar.length === 0 && collection.length === 0 && user && (
          <p className="muted small">Dica: conforme você assiste e avalia títulos, as recomendações “Parecidos com este” ficam mais precisas.</p>
        )}
      </div>

      {activeClip && (
        <ClipModal
          clip={activeClip}
          heading={meta.name}
          onClose={() => setActiveClip(null)}
        />
      )}
    </div>
  )
}
