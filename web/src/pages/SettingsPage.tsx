import { useEffect, useState } from 'react'
import { useApp, PROFILE_COLORS } from '../state/store'
import { clearTranslationCache } from '../lib/translate'
import { listDownloads, persistStorage, storageEstimate } from '../lib/downloads'
import { fmtBytes } from '../lib/util'
import { Icon } from '../components/Icon'
import { ProfileAvatar } from '../components/Poster'
import { SectionTitle, Toggle, toast } from '../components/Misc'
import { navigate } from '../lib/router'

const VERSION = '1.0.0'

export function SettingsPage() {
  const settings = useApp((s) => s.settings)
  const updateSettings = useApp((s) => s.updateSettings)
  const profiles = useApp((s) => s.profiles)
  const activeName = useApp((s) => s.activeName)
  const selectProfile = useApp((s) => s.selectProfile)
  const removeProfile = useApp((s) => s.removeProfile)
  const signOut = useApp((s) => s.signOut)
  const patchUser = useApp((s) => s.patchUser)
  const toggleAD = useApp((s) => s.toggleAD)
  const user = profiles.find((p) => p.name === activeName) ?? null

  const [proxy, setProxy] = useState(settings.proxyUrl)
  const [usage, setUsage] = useState<{ usage: number; quota: number } | null>(null)
  const [dlCount, setDlCount] = useState(0)
  const [dlBytes, setDlBytes] = useState(0)
  const [persisted, setPersisted] = useState<boolean | null>(null)

  useEffect(() => setProxy(settings.proxyUrl), [settings.proxyUrl])

  useEffect(() => {
    void (async () => {
      const est = await storageEstimate()
      setUsage(est)
      const rows = await listDownloads()
      setDlCount(rows.length)
      setDlBytes(rows.reduce((acc, r) => acc + r.size, 0))
      try {
        if (navigator.storage?.persisted) setPersisted(await navigator.storage.persisted())
      } catch {
        /* sem API */
      }
    })()
  }, [])

  if (!user) return null

  const saveProxy = () => {
    updateSettings({ proxyUrl: proxy.trim() })
    toast(proxy.trim() ? 'Proxy salvo para downloads e fontes com bloqueio' : 'Proxy removido')
  }

  const clearTr = () => {
    clearTranslationCache()
    toast('Cache de traduções limpo')
  }

  const clearShell = async () => {
    if (!window.confirm('Limpar os arquivos guardados do site? O app continua instalado; a próxima abertura baixa de novo.')) return
    try {
      if ('caches' in window) {
        const keys = await caches.keys()
        await Promise.all(keys.filter((k) => k.startsWith('netcine-')).map((k) => caches.delete(k)))
      }
      toast('Arquivos do site limpos')
    } catch {
      toast('Não consegui limpar os arquivos do site')
    }
  }

  const resetProfile = () => {
    if (!window.confirm(`Apagar lista, histórico, notas e buscas do perfil “${user.name}”? O perfil continua existindo.`)) return
    patchUser((u) => ({ ...u, list: [], history: {}, searches: [], ratings: {}, trailers: [], ratedTitles: [], ad: false }))
    toast('Dados do perfil apagados')
  }

  const wipeAll = async () => {
    if (!window.confirm('Apagar TUDO deste aparelho: perfis, add-ons instalados, cache e downloads? Esta ação não pode ser desfeita.')) return
    try {
      // O Netcine divide a origem (usuário.github.io) com outros sites: apaga só o que é dele.
      const appKeys: string[] = []
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i)
        if (k && k.startsWith('netcine_')) appKeys.push(k)
      }
      for (const k of appKeys) localStorage.removeItem(k)
      if ('caches' in window) {
        const keys = await caches.keys()
        await Promise.all(keys.filter((k) => k.startsWith('netcine-')).map((k) => caches.delete(k)))
      }
      await new Promise<void>((resolve) => {
        const req = indexedDB.deleteDatabase('netcine_web')
        req.onsuccess = () => resolve()
        req.onerror = () => resolve()
        req.onblocked = () => resolve()
      })
    } catch {
      /* segue para recarregar */
    }
    window.location.hash = ''
    window.location.reload()
  }

  return (
    <div className="page settings-page">
      <div className="page-head">
        <div>
          <span className="kicker">Preferências</span>
          <h1>Ajustes</h1>
          <p>O Netcine guarda tudo neste navegador. Nada de conta, nada de senha.</p>
        </div>
      </div>

      <section className="settings-section" aria-label="Reprodução">
        <SectionTitle icon="play">Reprodução</SectionTitle>
        <div className="settings-card">
          <Toggle checked={settings.autoplayNext} onChange={(v) => updateSettings({ autoplayNext: v })} label="Reproduzir o próximo episódio" hint="Mostra a contagem e começa o próximo episódio ao terminar." />
          <Toggle checked={settings.autoplayClips} onChange={(v) => updateSettings({ autoplayClips: v })} label="Clipes começam sozinhos" hint="Trailers abrem sem som para conseguir iniciar; há botão para ativar o som." />
          <Toggle checked={settings.prefer1080} onChange={(v) => updateSettings({ prefer1080: v })} label="Preferir 1080p quando disponível" hint="Fontes dubladas em pt-BR continuam tendo prioridade." />
          <Toggle checked={!settings.reduceMotion} onChange={(v) => updateSettings({ reduceMotion: !v })} label="Animações e movimento" hint="Desligue para uma navegação mais calma em aparelhos lentos." />
          <Toggle checked={settings.notifications} onChange={(v) => updateSettings({ notifications: v })} label="Avisos de novidades" hint="Avisos leves dentro do app sobre destaques e lançamentos." />
        </div>
      </section>

      <section className="settings-section" aria-label="Perfil">
        <SectionTitle icon="user" right={<button className="link-btn" onClick={signOut}>Trocar de perfil</button>}>Perfil ativo</SectionTitle>
        <div className="settings-card">
          <div className="profile-active-row">
            <ProfileAvatar name={user.name} color={user.color} size={52} />
            <div>
              <strong>{user.name}</strong>
              <span>Dados salvos neste aparelho · {Object.keys(user.history).length} título(s) no histórico</span>
            </div>
            <button className="btn btn-small btn-ghost danger" onClick={resetProfile}><Icon name="trash" size={15} /> Limpar dados do perfil</button>
          </div>
          <Toggle checked={user.ad} onChange={toggleAD} label="Preferir audiodescrição" hint="Quando a fonte tiver faixa audiodescrita, ela é sinalizada no player." />
          <div className="profiles-mini">
            <span className="profiles-mini-label">Perfis neste aparelho</span>
            <div className="profiles-mini-list">
              {profiles.map((p) => (
                <div key={p.name} className={`profile-mini ${p.name === activeName ? 'active' : ''}`}>
                  <button
                    className="profile-mini-pick"
                    onClick={() => {
                      selectProfile(p.name)
                      navigate('/')
                    }}
                    title={`Entrar como ${p.name}`}
                  >
                    <ProfileAvatar name={p.name} color={p.color} size={30} />
                    <span>{p.name}</span>
                  </button>
                  {profiles.length > 1 && (
                    <button
                      className="profile-mini-del"
                      onClick={() => {
                        if (window.confirm(`Excluir o perfil “${p.name}” e os dados dele?`)) removeProfile(p.name)
                      }}
                      aria-label={`Excluir perfil ${p.name}`}
                    >
                      <Icon name="close" size={14} />
                    </button>
                  )}
                </div>
              ))}
              {profiles.length < 5 && (
                <button className="profile-mini-add" onClick={signOut}>
                  <Icon name="plus" size={16} /> Adicionar
                </button>
              )}
            </div>
            <span className="profiles-mini-hint">Cores: {PROFILE_COLORS.length} disponíveis · limite de 5 perfis</span>
          </div>
        </div>
      </section>

      <section className="settings-section" aria-label="Avançado">
        <SectionTitle icon="settings">Avançado</SectionTitle>
        <div className="settings-card">
          <div className="settings-field">
            <label htmlFor="proxy-url">Proxy de mídia (opcional)</label>
            <div className="field-row">
              <input
                id="proxy-url"
                className="input"
                value={proxy}
                onChange={(e) => setProxy(e.target.value)}
                placeholder="https://seu-proxy.exemplo/?url={url}"
                spellCheck={false}
              />
              <button className="btn btn-primary" onClick={saveProxy}>Salvar</button>
            </div>
            <p className="field-hint">
              Usado quando um add-on ou servidor de vídeo bloqueia o navegador por CORS. Aceita <code>{'{url}'}</code> ou termina com <code>=</code>.
              Sem proxy, o app tenta os links diretos e alguns proxies públicos de reserva.
            </p>
          </div>
          <div className="settings-data-grid">
            <div>
              <span>Armazenamento do site</span>
              <strong>{usage ? `${fmtBytes(usage.usage)}${usage.quota ? ` de ${fmtBytes(usage.quota)}` : ''}` : 'não informado'}</strong>
            </div>
            <div>
              <span>Downloads offline</span>
              <strong>{dlCount} arquivo{dlCount === 1 ? '' : 's'} · {fmtBytes(dlBytes)}</strong>
            </div>
            <div>
              <span>Proteção do armazenamento</span>
              <strong>{persisted == null ? 'não informada' : persisted ? 'ativa' : 'não ativada'}</strong>
            </div>
          </div>
          <div className="settings-buttons">
            <button className="btn btn-ghost" onClick={() => void persistStorage().then((ok) => { setPersisted(ok); toast(ok ? 'O navegador vai tentar manter os downloads' : 'O navegador não liberou a proteção agora') })}>
              <Icon name="downloads" size={17} /> Proteger downloads
            </button>
            <button className="btn btn-ghost" onClick={clearTr}><Icon name="refresh" size={17} /> Limpar cache de traduções</button>
            <button className="btn btn-ghost" onClick={() => void clearShell()}><Icon name="trash" size={17} /> Limpar arquivos do site</button>
            <button className="btn btn-ghost danger" onClick={() => void wipeAll()}><Icon name="trash" size={17} /> Apagar tudo</button>
          </div>
        </div>
      </section>

      <section className="settings-section" aria-label="Sobre">
        <SectionTitle icon="info">Sobre</SectionTitle>
        <div className="settings-card about-card">
          <div className="about-brand">
            <img src={`${(import.meta as any).env?.BASE_URL || './'}icons/mark.png`} alt="" />
            <div>
              <strong>Netcine para navegador</strong>
              <span>Versão {VERSION} · PWA instalável</span>
            </div>
          </div>
          <p>
            Interface inspirada na versão de TV, adaptada para teclado, mouse e toque. O Netcine reúne filmes e séries de várias fontes;
            não hospeda vídeos. A reprodução depende dos links enviados por cada add-on e das regras do servidor.
          </p>
          <p className="small muted">
            Dica para TV: conecte um teclado/controle e use as setas para navegar, Enter para abrir e Esc/Voltar para retornar.
            Instale pelo menu do Chrome/Edge (“Instalar Netcine”) para abrir em janela própria.
          </p>
          <div className="about-links">
            <button className="link-btn" onClick={() => navigate('/addons')}>Gerenciar add-ons</button>
            <button className="link-btn" onClick={() => navigate('/downloads')}>Ver downloads</button>
            <button className="link-btn" onClick={() => navigate('/clipes')}>Ver clipes</button>
          </div>
        </div>
      </section>
    </div>
  )
}
