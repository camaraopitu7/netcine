import { useMemo, useState } from 'react'
import type { Meta, SavedTitle, WatchEntry } from '../lib/types'
import { detailsUrl, navigate, playerUrl } from '../lib/router'
import { useUser, useApp } from '../state/store'
import { entryToMeta, savedToMeta } from '../lib/recs'
import { Row } from '../components/Row'
import { Icon } from '../components/Icon'
import { EmptyState, SectionTitle, toast } from '../components/Misc'
import { Poster } from '../components/Poster'
import { Tr } from '../components/Tr'
import { ptText } from '../lib/translate'
import { fmtTime, genrePt } from '../lib/util'

type Tab = 'inicio' | 'lista' | 'historico' | 'notas' | 'trailers'

const TABS: { id: Tab; label: string; icon: 'play' | 'list' | 'clock' | 'star' | 'clips' }[] = [
  { id: 'inicio', label: 'Continuar', icon: 'play' },
  { id: 'lista', label: 'Minha lista', icon: 'list' },
  { id: 'historico', label: 'Histórico', icon: 'clock' },
  { id: 'notas', label: 'Avaliações', icon: 'star' },
  { id: 'trailers', label: 'Trailers vistos', icon: 'clips' },
]

function uniqMeta(list: Meta[]): Meta[] {
  return list.filter((m, i, arr) => arr.findIndex((x) => x.id === m.id) === i)
}

function savedUniq(list: SavedTitle[]): SavedTitle[] {
  return list.filter((m, i, arr) => arr.findIndex((x) => x.id === m.id) === i)
}

/** Minha Netcine: continue assistindo, lista, histórico, avaliações e trailers vistos. */
export function MyListPage() {
  const user = useUser()
  const toggleList = useApp((s) => s.toggleList)
  const setRating = useApp((s) => s.setRating)
  const [tab, setTab] = useState<Tab>('inicio')

  const entries = useMemo(() => Object.values(user?.history ?? {}).sort((a, b) => b.t - a.t), [user])
  const watching = useMemo(
    () => entries.filter((e) => !e.done && e.dur > 0 && e.pos >= 15_000 && e.pos < e.dur * 0.97).slice(0, 20),
    [entries],
  )
  const history = useMemo(() => entries.filter((e, i, arr) => arr.findIndex((x) => x.id === e.id) === i).slice(0, 30), [entries])
  const list = useMemo(() => savedUniq(user?.list ?? []), [user])
  const trailers = useMemo(() => savedUniq(user?.trailers ?? []), [user])
  const rated = useMemo(() => {
    const out: { item: SavedTitle; rating: number }[] = []
    const seen = new Set<string>()
    for (const [id, rating] of Object.entries(user?.ratings ?? {})) {
      if (!rating || seen.has(id)) continue
      seen.add(id)
      const item = user?.ratedTitles.find((x) => x.id === id) ?? user?.list.find((x) => x.id === id) ?? (user?.history[id] ? { ...user.history[id], name: user.history[id].name } : null)
      if (item) out.push({ item: item as SavedTitle, rating })
    }
    return out
  }, [user])

  if (!user) return null

  const progressFor = (m: Meta) => {
    const e = entries.find((x) => x.id === m.id && !x.done && x.dur > 0)
    return e ? e.pos / e.dur : undefined
  }

  const openEntry = (e: WatchEntry) => {
    if (e.dur > 0 && !e.done) navigate(playerUrl(e.type, e.id, e.key !== e.id ? e.key : null))
    else navigate(detailsUrl(e.type, e.id))
  }

  const empty = {
    inicio: {
      icon: 'play' as const,
      title: 'Nada em andamento por aqui',
      text: 'Quando você começar a assistir a um filme ou episódio, ele aparece aqui para continuar de onde parou.',
    },
    lista: {
      icon: 'list' as const,
      title: 'Sua lista está vazia',
      text: 'Toque em “Minha lista” nos detalhes de qualquer título para guardar para depois.',
    },
    historico: {
      icon: 'clock' as const,
      title: 'Nenhum título no histórico',
      text: 'Tudo o que você assistir fica registrado aqui, com o progresso de cada episódio.',
    },
    notas: {
      icon: 'star' as const,
      title: 'Você ainda não avaliou nada',
      text: 'Use “Amei”, “Gostei” ou “Não gostei” nos detalhes. As recomendações ficam melhores com o tempo.',
    },
    trailers: {
      icon: 'clips' as const,
      title: 'Nenhum trailer visto',
      text: 'Abra os clipes de um título nos detalhes e ele aparece aqui para rever quando quiser.',
    },
  }[tab]

  return (
    <div className="page my-page">
      <div className="page-head my-head">
        <div>
          <span className="kicker">Seu espaço</span>
          <h1>Minha Netcine</h1>
          <p>
            Tudo fica salvo no perfil <strong>{user.name}</strong>, neste aparelho.
          </p>
        </div>
        <div className="my-stats">
          <div><strong>{watching.length}</strong><span>em andamento</span></div>
          <div><strong>{list.length}</strong><span>na lista</span></div>
          <div><strong>{Object.keys(user.ratings).length}</strong><span>avaliações</span></div>
        </div>
      </div>

      <div className="segmented my-tabs" role="tablist" aria-label="Seções da Minha Netcine">
        {TABS.map((t) => (
          <button key={t.id} role="tab" aria-selected={tab === t.id} className={tab === t.id ? 'active' : ''} onClick={() => setTab(t.id)}>
            <Icon name={t.icon} size={16} /> {t.label}
          </button>
        ))}
      </div>

      {tab === 'inicio' && (
        <section aria-label="Continuar assistindo">
          {watching.length ? (
            <div className="continue-grid">
              {watching.map((e) => {
                const pct = e.dur > 0 ? Math.min(100, Math.round((e.pos / e.dur) * 100)) : 0
                const m = entryToMeta(e)
                return (
                  <button key={e.key} className="continue-card" onClick={() => openEntry(e)} title={`Continuar ${ptText(e.name)}`}>
                    <span className="continue-art">
                      <Poster meta={m} />
                      <span className="continue-play"><Icon name="play" size={22} /></span>
                      <span className="card-progress"><i style={{ width: `${pct}%` }} /></span>
                    </span>
                    <span className="continue-info">
                      <strong><Tr text={e.name} /></strong>
                      <em>
                        {e.season > 0 ? (
                          <>
                            T{e.season} E{e.episode}
                            {e.epTitle ? <> · <Tr text={e.epTitle} /></> : null}
                          </>
                        ) : e.type === 'movie' ? 'Filme' : 'Título'}
                      </em>
                      <small>{fmtTime(e.pos / 1000)} de {fmtTime(e.dur / 1000)} · {pct}%</small>
                    </span>
                  </button>
                )
              })}
            </div>
          ) : (
            <EmptyState icon={empty.icon} title={empty.title} text={empty.text} action={<button className="btn btn-primary" onClick={() => navigate('/')}>Explorar catálogo</button>} />
          )}

          {list.length > 0 && (
            <Row
              title="Da sua lista"
              subtitle="Guardados para depois"
              items={list.slice(0, 20).map(savedToMeta)}
              onOpen={(m) => navigate(detailsUrl(m.type, m.id))}
              progressFor={progressFor}
            />
          )}
          {history.length > 0 && (
            <Row
              title="Assistidos recentemente"
              subtitle="Retome ou reveja"
              items={uniqMeta(history.map(entryToMeta)).slice(0, 20)}
              onOpen={(m) => navigate(detailsUrl(m.type, m.id))}
              progressFor={progressFor}
            />
          )}
        </section>
      )}

      {tab === 'lista' && (
        <section aria-label="Minha lista">
          {list.length ? (
            <>
              <SectionTitle icon="list" right={<span className="section-hint">{list.length} título{list.length === 1 ? '' : 's'}</span>}>Minha lista</SectionTitle>
              <div className="meta-grid">
                {list.map((s) => {
                  const m = savedToMeta(s)
                  return (
                    <div key={s.id} className="list-cell">
                      <button className="list-cell-open" onClick={() => navigate(detailsUrl(s.type, s.id))}>
                        <Poster meta={m} />
                      </button>
                      <div className="list-cell-info">
                        <strong><Tr text={s.name} /></strong>
                        <em>{[s.type === 'movie' ? 'Filme' : 'Série', s.genres?.[0] ? genrePt(s.genres[0]) : null].filter(Boolean).join(' · ')}</em>
                        <div className="list-cell-actions">
                          <button className="mini-btn" onClick={() => navigate(playerUrl(s.type, s.id))}><Icon name="play" size={14} /> Assistir</button>
                          <button
                            className="mini-btn danger"
                            onClick={() => {
                              toggleList(m)
                              toast('Removido da Minha lista')
                            }}
                          >
                            <Icon name="trash" size={14} /> Remover
                          </button>
                        </div>
                      </div>
                    </div>
                  )
                })}
              </div>
            </>
          ) : (
            <EmptyState icon={empty.icon} title={empty.title} text={empty.text} action={<button className="btn btn-primary" onClick={() => navigate('/')}>Ver catálogo</button>} />
          )}
        </section>
      )}

      {tab === 'historico' && (
        <section aria-label="Histórico">
          {history.length ? (
            <>
              <SectionTitle icon="clock" right={<span className="section-hint">{history.length} recente{history.length === 1 ? '' : 's'}</span>}>Histórico</SectionTitle>
              <div className="history-list">
                {history.map((e) => {
                  const pct = e.dur > 0 ? Math.min(100, Math.round((e.pos / e.dur) * 100)) : 0
                  return (
                    <button key={e.key} className="history-row" onClick={() => openEntry(e)}>
                      <span className="history-thumb">
                        <Poster meta={entryToMeta(e)} />
                        {pct > 0 && !e.done && <span className="card-progress"><i style={{ width: `${pct}%` }} /></span>}
                      </span>
                      <span className="history-info">
                        <strong><Tr text={e.name} /></strong>
                        <em>
                          {e.season > 0 ? (
                            <>
                              T{e.season} E{e.episode}
                              {e.epTitle ? <> · <Tr text={e.epTitle} /></> : null}
                            </>
                          ) : e.type === 'movie' ? 'Filme' : 'Série'}
                        </em>
                        <small>{e.done ? 'Assistido' : pct > 0 ? `${pct}% assistido · ${fmtTime(e.pos / 1000)} de ${fmtTime(e.dur / 1000)}` : 'Começado'}</small>
                      </span>
                      <span className="history-action"><Icon name={e.done ? 'check' : 'play'} size={18} /></span>
                    </button>
                  )
                })}
              </div>
            </>
          ) : (
            <EmptyState icon={empty.icon} title={empty.title} text={empty.text} />
          )}
        </section>
      )}

      {tab === 'notas' && (
        <section aria-label="Avaliações">
          {rated.length ? (
            <>
              <SectionTitle icon="star" right={<span className="section-hint">As notas ajudam nas recomendações</span>}>Suas avaliações</SectionTitle>
              <div className="rated-list">
                {rated.map(({ item, rating }) => {
                  const m = savedToMeta(item)
                  return (
                    <div key={item.id} className="rated-row">
                      <button className="rated-open" onClick={() => navigate(detailsUrl(item.type, item.id))}>
                        <span className="rated-thumb"><Poster meta={m} /></span>
                        <span className="rated-info">
                          <strong><Tr text={item.name} /></strong>
                          <em>{item.type === 'movie' ? 'Filme' : 'Série'}</em>
                        </span>
                      </button>
                      <div className="rated-actions">
                        <span className={`rate-badge ${rating === 2 ? 'love' : rating === 1 ? 'up' : 'down'}`}>
                          <Icon name={rating === 2 ? 'heart' : rating === 1 ? 'thumbUp' : 'thumbDown'} size={15} />
                          {rating === 2 ? 'Amei' : rating === 1 ? 'Gostei' : 'Não gostei'}
                        </span>
                        <button className="mini-btn" onClick={() => setRating(item.id, rating, m)}>Remover nota</button>
                      </div>
                    </div>
                  )
                })}
              </div>
            </>
          ) : (
            <EmptyState icon={empty.icon} title={empty.title} text={empty.text} action={<button className="btn btn-primary" onClick={() => navigate('/')}>Encontrar algo</button>} />
          )}
        </section>
      )}

      {tab === 'trailers' && (
        <section aria-label="Trailers vistos">
          {trailers.length ? (
            <>
              <SectionTitle icon="clips" right={<span className="section-hint">Abra os detalhes para rever</span>}>Trailers vistos</SectionTitle>
              <div className="meta-grid">
                {trailers.map((s) => (
                  <button key={s.id} className="trailer-cell" onClick={() => navigate(detailsUrl(s.type, s.id))}>
                    <Poster meta={savedToMeta(s)} />
                    <span className="trailer-cell-name"><Tr text={s.name} /></span>
                  </button>
                ))}
              </div>
            </>
          ) : (
            <EmptyState icon={empty.icon} title={empty.title} text={empty.text} action={<button className="btn btn-primary" onClick={() => navigate('/clipes')}>Ver clipes</button>} />
          )}
        </section>
      )}
    </div>
  )
}
