import type { ReactNode } from 'react'
import { useTranslated } from '../lib/translate'

/**
 * Texto traduzido automaticamente para pt-BR. Por padrão mostra o original
 * enquanto a tradução não chega (títulos); com pending mostra um marcador
 * discreto em vez de piscar o inglês (sinopses).
 */
export function Tr({ text, pending, className, fallback }: { text: string | null | undefined; pending?: boolean; className?: string; fallback?: ReactNode }) {
  const { text: out, ready } = useTranslated(text)
  if (!text || !text.trim()) return <>{fallback ?? null}</>
  if (!ready) return pending ? <span className={`tr-pending ${className ?? ''}`} aria-label="Traduzindo…"><span className="shimmer-line" /></span> : <>{text}</>
  return <>{out}</>
}

export function useTr(text: string | null | undefined): string {
  const { text: out, ready } = useTranslated(text)
  if (!text) return ''
  return ready ? out : text
}
