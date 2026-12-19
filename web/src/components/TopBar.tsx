import { Icon, type IconName } from './Icon'
import { ProfileAvatar } from './Poster'
import { navigate, type Route } from '../lib/router'
import { useApp } from '../state/store'

const MARK = `${(import.meta as any).env?.BASE_URL || './'}icons/mark.png`

const NAV: { label: string; to: string; icon: IconName }[] = [
  { label: 'Início', to: '/', icon: 'home' },
  { label: 'Filmes', to: '/filmes', icon: 'film' },
  { label: 'Séries', to: '/series', icon: 'tv' },
  { label: 'Clipes', to: '/clipes', icon: 'clips' },
  { label: 'Minha Netcine', to: '/minha', icon: 'heart' },
]

const TOOLS: { label: string; to: string; icon: IconName }[] = [
  { label: 'Buscar', to: '/buscar', icon: 'search' },
  { label: 'Add-ons', to: '/addons', icon: 'addons' },
  { label: 'Downloads', to: '/downloads', icon: 'downloads' },
  { label: 'Ajustes', to: '/ajustes', icon: 'settings' },
]

function Logo({ compact }: { compact?: boolean }) {
  return (
    <button className="brand" onClick={() => navigate('/')} aria-label="Netcine — Início">
      <img src={MARK} alt="" className="brand-mark" />
      {!compact && <span className="brand-word">NETCINE</span>}
    </button>
  )
}

export function TopBar({ route }: { route: Route }) {
  const user = useApp((s) => s.profiles.find((p) => p.name === s.activeName) ?? null)
  const signOut = useApp((s) => s.signOut)
  const p = route.path
  const isActive = (to: string) => (to === '/' ? p === '/' : p === to)
  const onSearch = p === '/buscar'

  return (
    <>
      <header className="topbar">
        <button className="profile-btn" onClick={signOut} title="Trocar de perfil" aria-label="Trocar de perfil">
          <ProfileAvatar name={user?.name ?? '?'} color={user?.color} size={32} />
          <Icon name="chevronDown" size={14} />
        </button>

        <nav className="topnav" aria-label="Navegação principal">
          <button className={`nav-pill nav-icon ${onSearch ? 'active' : ''}`} onClick={() => navigate('/buscar')} aria-label="Buscar" title="Buscar">
            <Icon name="search" size={19} stroke={2.3} />
          </button>
          {NAV.map((n) => (
            <button key={n.to} className={`nav-pill ${isActive(n.to) ? 'active' : ''}`} onClick={() => navigate(n.to)}>
              {n.label}
            </button>
          ))}
        </nav>

        <div className="top-tools">
          {TOOLS.slice(1).map((t) => (
            <button key={t.to} className={`tool-btn ${isActive(t.to) ? 'active' : ''}`} onClick={() => navigate(t.to)} title={t.label} aria-label={t.label}>
              <Icon name={t.icon} size={19} />
            </button>
          ))}
          <Logo />
        </div>
      </header>

      {/* Celular: marca no topo, ações rápidas e barra inferior de navegação */}
      <header className="mobile-top">
        <Logo />
        <div className="mobile-actions">
          <button className={`tool-btn ${onSearch ? 'active' : ''}`} onClick={() => navigate('/buscar')} aria-label="Buscar">
            <Icon name="search" size={20} />
          </button>
          <button className={`tool-btn ${isActive('/addons') ? 'active' : ''}`} onClick={() => navigate('/addons')} aria-label="Add-ons">
            <Icon name="addons" size={20} />
          </button>
          <button className={`tool-btn ${isActive('/ajustes') ? 'active' : ''}`} onClick={() => navigate('/ajustes')} aria-label="Ajustes">
            <Icon name="settings" size={20} />
          </button>
          <button className="profile-btn" onClick={signOut} aria-label="Trocar de perfil" title="Trocar de perfil">
            <ProfileAvatar name={user?.name ?? '?'} color={user?.color} size={30} />
          </button>
        </div>
      </header>

      <nav className="bottom-nav" aria-label="Navegação">
        {[NAV[0], { label: 'Clipes', to: '/clipes', icon: 'clips' as IconName }, { label: 'Buscar', to: '/buscar', icon: 'search' as IconName }, { label: 'Minha', to: '/minha', icon: 'heart' as IconName }, { label: 'Downloads', to: '/downloads', icon: 'downloads' as IconName }].map((n) => (
          <button key={n.to} className={`bnav-item ${isActive(n.to) ? 'active' : ''}`} onClick={() => navigate(n.to)}>
            <Icon name={n.icon} size={21} />
            <span>{n.label}</span>
          </button>
        ))}
      </nav>
    </>
  )
}
