import { useEffect, useMemo, useState } from 'react'
import { useDownloads } from '../state/downloads'
import { playerUrl } from '../lib/router'
import { persistStorage, storageEstimate } from '../lib/downloads'
import { fmtBytes, fmtTime } from '../lib/util'
import { Icon, Spinner } from '../components/Icon'
import { EmptyState, SectionTitle, toast } from '../components/Misc'
import { Poster } from '../components/Poster'
import { Tr } from '../components/Tr'
import { localizeMetaName } from '../lib/titles'
import { ptText } from '../lib/translate'
import type { Meta } from '../lib/types'

function recMeta(rec: { metaId: string; type: string; name: string; poster?: string | null; background?: string | null; genres: string[] }): Meta {
  return {
    id: rec.metaId,
    type: rec.type,
    name: localizeMetaName(rec.name, { id: rec.metaId, genres: rec.genres }),
    poster: rec.poster ?? null,
    background: rec.background ?? null,
    genres: rec.genres ?? [],
    videos: [],
    cast: [],
  }
}

export function DownloadsPage() {
  const tasks = useDownloads((s) => s.tasks)
  const order = useDownloads((s) => s.order)
  const completed = useDownloads((s) => s.completed)
  const ready = useDownloads((s) => s.ready)
  const load = useDownloads((s) => s.load)
  const cancel = useDownloads((s) => s.cancel)
  const remove = useDownloads((s) => s.remove)
  const dismiss = useDownloads((s) => s.dismiss)

  const [usage, setUsage] = useState<{ usage: number; quota: number } | null>(null)
  const [protecting, setProtecting] = useState(false)

  useEffect(() => {
    void load()
    void storageEstimate().then(setUsage)
  }, [load])

  useEffect(() => {
    void storageEstimate().then(setUsage)
  }, [completed.length])

  const active = useMemo(
    () => order.map((id) => tasks[id]).filter((t) => t && t.status !== 'done'),
    [order, tasks],
  )
  const totalBytes = completed.reduce((acc, r) => acc + r.size, 0)

  const protect = async () => {
    setProtecting(true)
    try {
      const ok = await persistStorage()
      toast(ok ? 'O navegador vai tentar manter os downloads' : 'O navegador não liberou a proteção agora')
    } finally {
      setProtecting(false)
    }
  }

  return (
    <div className="page downloads-page">
      <div className="page-head">
        <div>
          <span className="kicker">Offline</span>
          <h1>Downloads</h1>
          <p>Vídeos guardados no próprio navegador para assistir sem internet. O espaço usado é seu, não de uma nuvem.</p>
        </div>
        <div className="page-head-stats">
          <div><strong>{completed.length}</strong><span>disponíveis</span></div>
          <div><strong>{fmtBytes(totalBytes)}</strong><span>usados</span></div>
        </div>
      </div>

      <div className="storage-bar-card">
        <div className="storage-bar-head">
          <span><Icon name="downloads" size={17} /> Armazenamento</span>
          <strong>{usage ? `${fmtBytes(usage.usage)}${usage.quota ? ` de ${fmtBytes(usage.quota)}` : ''}` : 'calculando…'}</strong>
        </div>
        <div className="storage-bar">
          <i style={{ width: usage && usage.quota ? `${Math.min(100, (usage.usage / usage.quota) * 100)}%` : '0%' }} />
        </div>
        <div className="storage-bar-foot">
          <span>{completed.length} download{completed.length === 1 ? '' : 's'} neste aparelho</span>
          <button className="link-btn" onClick={() => void protect()} disabled={protecting}>
            {protecting ? <Spinner size={14} /> : <Icon name="check" size={14} />} Proteger downloads
          </button>
        </div>
      </div>

      {active.length > 0 && (
        <section className="downloads-section" aria-label="Downloads em andamento">
          <SectionTitle icon="downloads">Em andamento</SectionTitle>
          <div className="download-list">
            {active.map((t) => {
              const pct = t.total > 0 ? Math.min(100, Math.round((t.loaded / t.total) * 100)) : 0
              const failed = t.status === 'failed'
              const cancelled = t.status === 'cancelled'
              return (
                <div key={t.id} className={`download-row ${t.status}`}>
                  <span className="download-thumb">
                    {t.poster ? <img src={t.poster} alt="" loading="lazy" referrerPolicy="no-referrer" /> : <span className="download-thumb-empty"><Icon name="film" size={22} /></span>}
                  </span>
                  <div className="download-main">
                    <strong><Tr text={t.title} /></strong>
                    <em>{t.subtitle}</em>
                    {failed || cancelled ? (
                      <span className="download-error">{t.error ?? (cancelled ? 'Download cancelado.' : 'Não consegui baixar.')}</span>
                    ) : (
                      <>
                        <div className="download-progress"><i style={{ width: `${pct}%` }} /></div>
                        <span className="download-status">
                          {t.total > 0 ? `${fmtBytes(t.loaded)} de ${fmtBytes(t.total)} · ${pct}%` : `${fmtBytes(t.loaded)} baixados…`}
                        </span>
                      </>
                    )}
                  </div>
                  <div className="download-actions">
                    {t.status === 'downloading' ? (
                      <button className="btn btn-small btn-ghost" onClick={() => cancel(t.id)}>Cancelar</button>
                    ) : (
                      <button className="btn btn-small btn-ghost" onClick={() => dismiss(t.id)}>Dispensar</button>
                    )}
                  </div>
                </div>
              )
            })}
          </div>
        </section>
      )}

      <section className="downloads-section" aria-label="Disponíveis offline">
        <SectionTitle icon="check" right={<span className="section-hint">Toque para assistir sem internet</span>}>Disponíveis offline</SectionTitle>
        {!ready ? (
          <div className="download-list">
            {Array.from({ length: 3 }).map((_, i) => (
              <div key={i} className="download-row skeleton" aria-hidden="true">
                <div className="download-thumb shimmer" />
                <div className="download-main"><span className="shimmer line w50" /><span className="shimmer line w30" /></div>
              </div>
            ))}
          </div>
        ) : completed.length === 0 ? (
          <EmptyState
            icon="downloads"
            title="Nenhum vídeo guardado ainda"
            text="Abra um título, escolha uma fonte no player e toque no botão de baixar. Se o servidor bloquear o navegador, configure um proxy em Ajustes → Avançado."
          />
        ) : (
          <div className="download-grid">
            {completed.map((rec) => {
              const m = recMeta(rec)
              return (
                <div key={rec.id} className="download-card">
                  <button className="download-card-open" onClick={() => { window.location.hash = playerUrl(rec.type, rec.metaId, rec.video?.id ?? null, { down: rec.id }) }} title={`Assistir ${ptText(rec.name)} offline`}>
                    <span className="download-card-art">
                      <Poster meta={m} />
                      <span className="download-card-play"><Icon name="play" size={22} /></span>
                    </span>
                    <span className="download-card-info">
                      <strong><Tr text={rec.name} /></strong>
                      <em>
                        {rec.season > 0 ? (
                          <>
                            T{rec.season} E{rec.episode}
                            {rec.epTitle ? <> · <Tr text={rec.epTitle} /></> : null}
                          </>
                        ) : rec.type === 'movie' ? 'Filme' : 'Título'}
                      </em>
                      <small>{fmtBytes(rec.size)} · {new Date(rec.createdAt).toLocaleDateString('pt-BR')}</small>
                    </span>
                  </button>
                  <button
                    className="download-card-del"
                    aria-label={`Excluir download de ${ptText(rec.name)}`}
                    onClick={() => {
                      if (!window.confirm(`Excluir o download de “${ptText(rec.name)}” do aparelho?`)) return
                      void remove(rec.id).then(() => toast('Download excluído'))
                    }}
                  >
                    <Icon name="trash" size={16} />
                  </button>
                </div>
              )
            })}
          </div>
        )}
      </section>

      <p className="page-foot-note">
        O download depende de o servidor de vídeo liberar a leitura direta no navegador. Links do FenixFlix podem expirar ou bloquear CORS;
        nesse caso, o arquivo não é salvo. Você também pode baixar pelo menu do próprio navegador em “Salvar vídeo como”.
      </p>
    </div>
  )
}
