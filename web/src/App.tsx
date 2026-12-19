import { useEffect } from 'react'
import type { Route } from './lib/router'
import { navigate, useRoute } from './lib/router'
import { useApp } from './state/store'
import { TopBar } from './components/TopBar'
import { ProfileGate } from './components/ProfileGate'
import { Toaster } from './components/Misc'
import { HomePage } from './pages/HomePage'
import { DetailsPage } from './pages/DetailsPage'
import { PlayerPage } from './pages/PlayerPage'
import { ClipsPage } from './pages/ClipsPage'
import { SearchPage } from './pages/SearchPage'
import { MyListPage } from './pages/MyListPage'
import { AddonsPage } from './pages/AddonsPage'
import { SettingsPage } from './pages/SettingsPage'
import { DownloadsPage } from './pages/DownloadsPage'
import { EmptyState } from './components/Misc'
import { Icon } from './components/Icon'

const TITLES: Record<string, string> = {
  '/': 'Netcine — filmes, séries e clipes',
  '/filmes': 'Filmes · Netcine',
  '/series': 'Séries · Netcine',
  '/clipes': 'Clipes e trailers · Netcine',
  '/buscar': 'Buscar · Netcine',
  '/minha': 'Minha Netcine',
  '/addons': 'Add-ons · Netcine',
  '/ajustes': 'Ajustes · Netcine',
  '/downloads': 'Downloads · Netcine',
}

function renderRoute(route: Route) {
  const p = route.path
  const top = route.parts[0] ?? ''
  if (p === '/' || p === '/filmes' || p === '/series') return <HomePage route={route} />
  if (p === '/clipes') return <ClipsPage route={route} />
  if (p === '/buscar') return <SearchPage route={route} />
  if (p === '/minha') return <MyListPage />
  if (p === '/addons') return <AddonsPage />
  if (p === '/ajustes') return <SettingsPage />
  if (p === '/downloads') return <DownloadsPage />
  if (top === 't' && route.parts.length >= 3) return <DetailsPage route={route} />
  if (top === 'assistir' && route.parts.length >= 3) return <PlayerPage route={route} />
  return (
    <div className="page">
      <EmptyState
        icon="info"
        title="Essa tela não existe"
        text="O endereço pode estar incompleto. Volte para a tela inicial e continue navegando."
        action={<button className="btn btn-primary" onClick={() => navigate('/')}>Ir para o início</button>}
      />
    </div>
  )
}

/** Move o foco com as setas, como na versão de TV, sem atrapalhar campos e o player. */
function useSpatialNavigation(enabled: boolean) {
  useEffect(() => {
    if (!enabled) return
    const isTyping = (el: Element | null): boolean => {
      if (!el) return false
      const t = el as HTMLElement
      return t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT' || t.isContentEditable
    }
    const focusables = (): HTMLElement[] => {
      const nodes = Array.from(document.querySelectorAll<HTMLElement>('button, a[href], input, select, textarea, [tabindex]:not([tabindex="-1"])'))
      return nodes.filter((el) => {
        if (el.hasAttribute('disabled') || el.getAttribute('aria-hidden') === 'true') return false
        if (el.closest('[aria-hidden="true"]')) return false
        const r = el.getBoundingClientRect()
        const style = window.getComputedStyle(el)
        return r.width > 2 && r.height > 2 && style.visibility !== 'hidden' && style.display !== 'none'
      })
    }
    const center = (el: Element): { x: number; y: number } => {
      const r = el.getBoundingClientRect()
      return { x: r.left + r.width / 2, y: r.top + r.height / 2 }
    }
    const onKey = (e: KeyboardEvent) => {
      if (document.querySelector('.player-page')) return
      const target = document.activeElement
      if (isTyping(target)) return
      if (e.key === 'Escape') {
        if (document.querySelector('.modal-backdrop')) return
        if (window.location.hash && window.location.hash !== '#/') {
          e.preventDefault()
          if (window.history.length > 1) window.history.back()
          else navigate('/')
        }
        return
      }
      const dirs: Record<string, { dx: number; dy: number }> = {
        ArrowLeft: { dx: -1, dy: 0 },
        ArrowRight: { dx: 1, dy: 0 },
        ArrowUp: { dx: 0, dy: -1 },
        ArrowDown: { dx: 0, dy: 1 },
      }
      const d = dirs[e.key]
      if (!d) return
      const all = focusables()
      if (!all.length) return
      // Em campos de digitação e menus abertos, as setas continuam nativas.
      if (target && target.closest('[role="dialog"], .player-sheet, .gate-form')) return
      e.preventDefault()
      if (!target || target === document.body || !all.includes(target as HTMLElement)) {
        all[0]?.focus()
        return
      }
      const from = center(target)
      let best: HTMLElement | null = null
      let bestScore = Infinity
      for (const el of all) {
        if (el === target) continue
        if (target instanceof HTMLElement && target.contains(el)) continue
        const to = center(el)
        const vx = to.x - from.x
        const vy = to.y - from.y
        const primary = d.dx !== 0 ? vx * d.dx : vy * d.dy
        if (primary <= 4) continue
        const secondary = d.dx !== 0 ? Math.abs(vy) : Math.abs(vx)
        // Prefere o que está na mesma linha/coluna; aceita diagonais próximas.
        const score = primary + secondary * (secondary > 80 ? 2.8 : 1.25)
        if (score < bestScore) {
          bestScore = score
          best = el
        }
      }
      if (best) best.focus({ preventScroll: false })
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [enabled])
}

export default function App() {
  const route = useRoute()
  const activeName = useApp((s) => s.activeName)
  const isPlayer = route.parts[0] === 'assistir' && route.parts.length >= 3
  useSpatialNavigation(!!activeName && !isPlayer)

  useEffect(() => {
    const title = TITLES[route.path] ?? (route.path.startsWith('/t/') ? 'Detalhes · Netcine' : route.path.startsWith('/assistir/') ? 'Assistindo · Netcine' : 'Netcine')
    document.title = title
    if (!isPlayer) window.scrollTo({ top: 0, behavior: 'auto' })
  }, [route.path, isPlayer])

  if (!activeName) {
    return (
      <>
        <ProfileGate />
        <Toaster />
      </>
    )
  }

  return (
    <div className={`app ${isPlayer ? 'app-player' : ''}`}>
      {!isPlayer && <TopBar route={route} />}
      <main className={isPlayer ? 'main-player' : 'main'} id="conteudo">
        {renderRoute(route)}
      </main>
      {!isPlayer && (
        <footer className="site-foot">
          <span className="foot-brand"><img src={`${(import.meta as any).env?.BASE_URL || './'}icons/mark.png`} alt="" /> NETCINE</span>
          <span>Feito para TV, celular e computador · catálogos via add-ons do Stremio</span>
          <button className="link-btn" onClick={() => navigate('/ajustes')}><Icon name="settings" size={14} /> Ajustes</button>
        </footer>
      )}
      <Toaster />
    </div>
  )
}
