import { useEffect, useMemo, useState } from 'react'
import type { Addon, DirEntry } from '../lib/types'
import { fetchDirectory } from '../lib/addons'
import { useApp } from '../state/store'
import { Icon, Spinner } from '../components/Icon'
import { SectionTitle, EmptyState, toast } from '../components/Misc'
import { Tr } from '../components/Tr'

function isTorrentOnly(a: Pick<Addon, 'name' | 'resources' | 'baseUrl'>): boolean {
  const text = `${a.name} ${a.baseUrl}`.toLowerCase()
  if (/torrentio|comet|mediafusion|brazuca|torrent/.test(text)) return true
  const resources = new Set(a.resources.map((r) => r.name.toLowerCase()))
  return resources.has('stream') && !resources.has('catalog') && !resources.has('meta') && !resources.has('subtitles')
}

function supports(a: Addon, name: string): boolean {
  return a.resources.some((r) => r.name.toLowerCase() === name)
}

function hostOf(url: string): string {
  try {
    return new URL(url).host.replace(/^www\./, '')
  } catch {
    return url
  }
}

export function AddonsPage() {
  const addons = useApp((s) => s.addons)
  const addonsReady = useApp((s) => s.addonsReady)
  const loadAddonsNow = useApp((s) => s.loadAddonsNow)
  const installAddonUrl = useApp((s) => s.installAddonUrl)
  const uninstallAddon = useApp((s) => s.uninstallAddon)

  const [url, setUrl] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [filter, setFilter] = useState('')
  const [dir, setDir] = useState<DirEntry[]>([])
  const [dirLoading, setDirLoading] = useState(false)
  const [dirError, setDirError] = useState('')
  const [dirOpen, setDirOpen] = useState(false)
  const [installingUrl, setInstallingUrl] = useState<string | null>(null)
  const [removingUrl, setRemovingUrl] = useState<string | null>(null)

  useEffect(() => {
    void loadAddonsNow()
  }, [loadAddonsNow])

  const installedSet = useMemo(() => new Set(addons.map((a) => a.transportUrl)), [addons])

  const shown = useMemo(() => {
    const q = filter.trim().toLowerCase()
    if (!q) return addons
    return addons.filter((a) => `${a.name} ${a.description} ${a.baseUrl}`.toLowerCase().includes(q))
  }, [addons, filter])

  const dirShown = useMemo(() => {
    const q = filter.trim().toLowerCase()
    return dir
      .filter((d) => !installedSet.has(d.url))
      .filter((d) => !q || `${d.name} ${d.description} ${d.url}`.toLowerCase().includes(q))
      .slice(0, 80)
  }, [dir, filter, installedSet])

  const openDirectory = async () => {
    setDirOpen(true)
    if (dir.length || dirLoading) return
    setDirLoading(true)
    setDirError('')
    try {
      const list = await fetchDirectory()
      setDir(list)
      if (!list.length) setDirError('O diretório não respondeu agora. Você ainda pode instalar colando o link do manifest.json.')
    } catch {
      setDirError('O diretório não respondeu agora. Cole o link do manifest.json para instalar.')
    } finally {
      setDirLoading(false)
    }
  }

  const install = async (raw: string) => {
    const target = raw.trim()
    if (!target) {
      setError('Cole o link do add-on (manifest.json, stremio:// ou a página do add-on).')
      return
    }
    setBusy(true)
    setInstallingUrl(target)
    setError('')
    try {
      const addon = await installAddonUrl(target)
      toast(`Add-on “${addon.name}” instalado`)
      setUrl('')
      if (addon.catalogs.length) toast('Os catálogos novos aparecem na tela inicial')
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Não consegui instalar este add-on.')
    } finally {
      setBusy(false)
      setInstallingUrl(null)
    }
  }

  const remove = async (a: Addon) => {
    if (!window.confirm(`Remover o add-on “${a.name}”? Os catálogos dele somem da tela inicial.`)) return
    setRemovingUrl(a.transportUrl)
    try {
      await uninstallAddon(a.transportUrl)
      toast(`Add-on “${a.name}” removido`)
    } finally {
      setRemovingUrl(null)
    }
  }

  const healthy = addons.filter((a) => !a.loadError).length

  return (
    <div className="page addons-page">
      <div className="page-head">
        <div>
          <span className="kicker">Extensões</span>
          <h1>Add-ons</h1>
          <p>Os mesmos add-ons do Stremio trazem catálogos, detalhes, fontes e legendas. No navegador, só links diretos de vídeo tocam.</p>
        </div>
        <div className="page-head-stats">
          <div><strong>{addons.length}</strong><span>instalados</span></div>
          <div><strong>{healthy}</strong><span>respondendo</span></div>
        </div>
      </div>

      <div className="install-box">
        <form
          className="install-form"
          onSubmit={(e) => {
            e.preventDefault()
            void install(url)
          }}
        >
          <div className="install-input-wrap">
            <Icon name="addons" size={20} />
            <input
              className="input"
              value={url}
              onChange={(e) => { setUrl(e.target.value); setError('') }}
              placeholder="Cole aqui o link do add-on (manifest.json ou stremio://)"
              aria-label="Link do add-on"
              autoComplete="off"
              spellCheck={false}
            />
          </div>
          <button className="btn btn-primary" type="submit" disabled={busy || !url.trim()}>
            {busy && installingUrl === url.trim() ? <Spinner size={17} /> : <Icon name="plus" size={18} />}
            Instalar
          </button>
        </form>
        {error && <p className="form-error" role="alert">{error}</p>}
        <div className="install-hint">
          <span><Icon name="info" size={15} /> Aceita manifest.json, stremio:// e a página do add-on.</span>
          <button className="link-btn" onClick={() => void openDirectory()}>
            <Icon name="grid" size={15} /> Explorar diretório de add-ons
          </button>
        </div>
      </div>

      <div className="addons-toolbar">
        <div className="addon-search">
          <Icon name="search" size={18} />
          <input value={filter} onChange={(e) => setFilter(e.target.value)} placeholder="Filtrar add-ons…" aria-label="Filtrar add-ons" />
          {filter && <button onClick={() => setFilter('')} aria-label="Limpar filtro"><Icon name="close" size={16} /></button>}
        </div>
        <button className="btn btn-ghost" onClick={() => void loadAddonsNow(true)}>
          <Icon name="refresh" size={17} /> Recarregar manifests
        </button>
      </div>

      {dirOpen && (
        <section className="directory-section" aria-label="Diretório de add-ons">
          <SectionTitle
            icon="grid"
            right={
              <div className="section-actions">
                {dirLoading && <span className="section-hint"><Spinner size={14} /> carregando diretório…</span>}
                <button className="link-btn" onClick={() => setDirOpen(false)}>Fechar</button>
              </div>
            }
          >
            Diretório de add-ons
          </SectionTitle>
          {dirError && <p className="muted small">{dirError}</p>}
          {dirLoading && !dir.length ? (
            <div className="addon-list">
              {Array.from({ length: 5 }).map((_, i) => (
                <div key={i} className="addon-row skeleton" aria-hidden="true">
                  <div className="addon-logo shimmer" />
                  <div className="addon-main"><span className="shimmer line w40" /><span className="shimmer line w80" /></div>
                </div>
              ))}
            </div>
          ) : (
            <div className="addon-list directory-list">
              {dirShown.map((d) => (
                <div key={d.url} className="addon-row">
                  <div className="addon-logo">
                    {d.logo ? <img src={d.logo} alt="" loading="lazy" referrerPolicy="no-referrer" /> : <Icon name="addons" size={26} />}
                  </div>
                  <div className="addon-main">
                    <div className="addon-title">
                      <strong>{d.name}</strong>
                      <span className="addon-host">{hostOf(d.url)}</span>
                    </div>
                    <p>{d.description || 'Sem descrição informada.'}</p>
                    <div className="addon-tags">
                      {d.resources.slice(0, 5).map((r) => <em key={r} className="tag tag-plain">{r}</em>)}
                      {d.configRequired && <em className="tag tag-warn">precisa configurar</em>}
                    </div>
                  </div>
                  <div className="addon-actions">
                    <button className="btn btn-small btn-primary" disabled={installingUrl != null} onClick={() => void install(d.url)}>
                      {installingUrl === d.url ? <Spinner size={15} /> : <Icon name="plus" size={15} />} Instalar
                    </button>
                  </div>
                </div>
              ))}
              {!dirLoading && dirShown.length === 0 && !dirError && <p className="muted small">Nenhum add-on novo encontrado com esse filtro.</p>}
            </div>
          )}
        </section>
      )}

      <section aria-label="Add-ons instalados">
        <SectionTitle icon="addons" right={<span className="section-hint">{shown.length} de {addons.length}</span>}>Instalados</SectionTitle>
        {!addonsReady && !addons.length ? (
          <div className="addon-list">
            {Array.from({ length: 6 }).map((_, i) => (
              <div key={i} className="addon-row skeleton" aria-hidden="true">
                <div className="addon-logo shimmer" />
                <div className="addon-main"><span className="shimmer line w40" /><span className="shimmer line w80" /><span className="shimmer line w60" /></div>
              </div>
            ))}
          </div>
        ) : shown.length === 0 ? (
          <EmptyState icon="addons" title="Nenhum add-on aqui" text="Instale um add-on pelo link ou abra o diretório para escolher catálogos e fontes." />
        ) : (
          <div className="addon-list">
            {shown.map((a) => {
              const torrent = isTorrentOnly(a)
              return (
                <div key={a.transportUrl} className={`addon-row ${a.loadError ? 'has-error' : ''}`}>
                  <div className="addon-logo">
                    {a.logo ? <img src={a.logo} alt="" loading="lazy" referrerPolicy="no-referrer" /> : <Icon name="addons" size={26} />}
                  </div>
                  <div className="addon-main">
                    <div className="addon-title">
                      <strong>{a.name}</strong>
                      <span className="addon-version">{a.version ? `v${a.version.replace(/^v/i, '')}` : 'sem versão'}</span>
                      {a.loadError ? <span className="status status-error">sem resposta</span> : <span className="status status-ok">respondendo</span>}
                    </div>
                    <p>{a.loadError ? 'Não consegui carregar este add-on agora. Ele pode estar fora do ar ou bloquear o navegador.' : <Tr text={a.description || 'Sem descrição informada.'} />}</p>
                    <div className="addon-tags">
                      {a.catalogs.length > 0 && <em className="tag tag-ok">{a.catalogs.length} catálogo{a.catalogs.length === 1 ? '' : 's'}</em>}
                      {supports(a, 'meta') && <em className="tag tag-plain">detalhes</em>}
                      {supports(a, 'stream') && <em className="tag tag-plain">fontes</em>}
                      {supports(a, 'subtitles') && <em className="tag tag-plain">legendas</em>}
                      {torrent && <em className="tag tag-warn">torrent: não toca no navegador</em>}
                      {a.configRequired && <em className="tag tag-warn">precisa configurar</em>}
                      <em className="tag tag-plain">{hostOf(a.baseUrl)}</em>
                    </div>
                  </div>
                  <div className="addon-actions">
                    <button className="btn btn-small btn-ghost danger" disabled={removingUrl != null} onClick={() => void remove(a)}>
                      {removingUrl === a.transportUrl ? <Spinner size={15} /> : <Icon name="trash" size={15} />} Remover
                    </button>
                  </div>
                </div>
              )
            })}
          </div>
        )}
      </section>

      <p className="page-foot-note">
        Add-ons de torrent (Torrentio, Comet, MediaFusion, Brazuca) não conseguem tocar vídeo no navegador: eles dependem de um cliente de torrent.
        O FenixFlix e add-ons com links diretos MP4/HLS funcionam melhor. Legendas dependem de o servidor liberar CORS.
      </p>
    </div>
  )
}
