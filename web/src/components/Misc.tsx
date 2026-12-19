import { useEffect, useState } from 'react'
import { Icon, type IconName } from './Icon'

// ---------------------------------------------------------------- Toast

export function toast(message: string): void {
  window.dispatchEvent(new CustomEvent('netcine-toast', { detail: message }))
}

export function Toaster() {
  const [msg, setMsg] = useState<string | null>(null)
  useEffect(() => {
    let timer: number | undefined
    const onToast = (e: Event) => {
      const detail = (e as CustomEvent<string>).detail
      setMsg(detail)
      window.clearTimeout(timer)
      timer = window.setTimeout(() => setMsg(null), 3200)
    }
    window.addEventListener('netcine-toast', onToast)
    return () => {
      window.removeEventListener('netcine-toast', onToast)
      window.clearTimeout(timer)
    }
  }, [])
  if (!msg) return null
  return (
    <div className="toast" role="status" aria-live="polite">
      {msg}
    </div>
  )
}

// ---------------------------------------------------------------- Toggle

export function Toggle({ checked, onChange, label, hint }: { checked: boolean; onChange: (v: boolean) => void; label: string; hint?: string }) {
  return (
    <label className="toggle-row">
      <span className="toggle-text">
        <strong>{label}</strong>
        {hint && <small>{hint}</small>}
      </span>
      <button type="button" role="switch" aria-checked={checked} aria-label={label} className={`toggle ${checked ? 'on' : ''}`} onClick={() => onChange(!checked)}>
        <span />
      </button>
    </label>
  )
}

// ---------------------------------------------------------------- estados vazios / títulos

export function SectionTitle({ icon, children, right }: { icon?: IconName; children: React.ReactNode; right?: React.ReactNode }) {
  return (
    <div className="section-title">
      <h2>
        {icon && <Icon name={icon} size={22} />}
        {children}
      </h2>
      {right}
    </div>
  )
}

export function EmptyState({ icon, title, text, action }: { icon: IconName; title: string; text?: string; action?: React.ReactNode }) {
  return (
    <div className="empty">
      <span className="empty-icon">
        <Icon name={icon} size={34} />
      </span>
      <h3>{title}</h3>
      {text && <p>{text}</p>}
      {action}
    </div>
  )
}

export function PageLoader({ label = 'Carregando…' }: { label?: string }) {
  return (
    <div className="page-loader" role="status">
      <Icon name="spinner" size={30} className="spin" />
      <span>{label}</span>
    </div>
  )
}
