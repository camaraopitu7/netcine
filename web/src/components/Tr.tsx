import type { ReactNode } from 'react'
import { useTranslated } from '../lib/translate'

/**
 * Texto em português automático. Enquanto a tradução de um texto em inglês
 * ainda não chegou, mostra um marcador discreto — nunca o inglês piscando.
 */
export function Tr({ text, className, fallback }: { text: string | null | undefined; pending?: boolean; className?: string; fallback?: ReactNode }) {
  const { text: out, ready } = useTranslated(text)
  if (!text || !text.trim()) return <>{fallback ?? null}</>
  if (!ready) {
    return (
      <span className={`tr-pending ${className ?? ''}`} aria-label="Traduzindo…">
        <span className="shimmer-line" />
      </span>
    )
  }
  return <>{out}</>
}

export function useTr(text: string | null | undefined): string {
  const { text: out, ready } = useTranslated(text)
  if (!text) return ''
  return ready ? out : text
}
