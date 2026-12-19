import { useEffect, useMemo, useRef, useState } from 'react'
import type { TrailerClip } from '../lib/types'
import { dmEmbedUrl, dmVideoId } from '../lib/clips'
import { ptText } from '../lib/translate'
import { Icon } from './Icon'
import { Tr } from './Tr'

interface ClipModalProps {
  clip: TrailerClip
  heading?: string
  onClose: () => void
  onPrev?: () => void
  onNext?: () => void
  position?: string
}

/** Player de clipes/trailers: Dailymotion incorporado, começa mudo e tem botão para ativar o som. */
export function ClipModal({ clip, heading, onClose, onPrev, onNext, position }: ClipModalProps) {
  const [unmuted, setUnmuted] = useState(false)
  const iframeRef = useRef<HTMLIFrameElement>(null)
  // O iframe nunca é remontado ao ativar/silenciar: o som é controlado por postMessage.
  const src = useMemo(() => dmEmbedUrl(clip, { autoplay: true, mute: true }), [clip.id])
  const dmId = dmVideoId(clip.id)
  const displayTitle = clip.sourceTitle ?? clip.title

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
      else if (e.key === 'ArrowRight' && onNext) {
        e.preventDefault()
        onNext()
      } else if (e.key === 'ArrowLeft' && onPrev) {
        e.preventDefault()
        onPrev()
      }
    }
    window.addEventListener('keydown', onKey)
    const prevOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      window.removeEventListener('keydown', onKey)
      document.body.style.overflow = prevOverflow
    }
  }, [onClose, onNext, onPrev])

  // Ao trocar de clipe o player recomeça mudo (autoplay confiável).
  useEffect(() => setUnmuted(false), [clip.id])

  const postSound = (on: boolean) => {
    const win = iframeRef.current?.contentWindow
    if (!win) return
    try {
      if (on) {
        win.postMessage(JSON.stringify({ command: 'unmute' }), '*')
        win.postMessage(JSON.stringify({ command: 'volume', parameters: ['1'] }), '*')
      } else {
        win.postMessage(JSON.stringify({ command: 'mute' }), '*')
        win.postMessage(JSON.stringify({ command: 'volume', parameters: ['0'] }), '*')
      }
    } catch {
      /* se o player bloquear, o botão “Abrir no Dailymotion” continua disponível */
    }
  }

  const toggleSound = () => {
    const next = !unmuted
    setUnmuted(next)
    postSound(next)
  }

  return (
    <div className="modal-backdrop" role="dialog" aria-modal="true" aria-label={`Clipe: ${ptText(displayTitle)}`} onClick={onClose}>
      <div className="clip-modal" onClick={(e) => e.stopPropagation()}>
        <div className="clip-modal-head">
          <div>
            <span className="kicker">
              {heading ? <Tr text={heading} /> : 'Clipe'}
              {position ? ` · ${position}` : ''}
            </span>
            <h3><Tr text={displayTitle} /></h3>
            <p>
              {[clip.owner, clip.duration, clip.verified ? 'canal verificado' : null].filter(Boolean).join(' · ')}
            </p>
          </div>
          <button className="round-btn" onClick={onClose} aria-label="Fechar clipe">
            <Icon name="close" size={20} />
          </button>
        </div>
        <div className="clip-frame-wrap">
          <iframe
            key={dmId}
            ref={iframeRef}
            src={src}
            title={ptText(displayTitle)}
            allow="autoplay; fullscreen; picture-in-picture; encrypted-media"
            allowFullScreen
            referrerPolicy="strict-origin-when-cross-origin"
            onLoad={() => {
              if (unmuted) postSound(true)
            }}
          />
        </div>
        <div className="clip-modal-foot">
          <button className={`btn ${unmuted ? 'btn-ghost' : 'btn-primary'}`} onClick={toggleSound} aria-pressed={unmuted}>
            <Icon name={unmuted ? 'volume' : 'mute'} size={18} />
            {unmuted ? 'Silenciar' : 'Ativar som'}
          </button>
          {onPrev && (
            <button className="btn btn-ghost" onClick={onPrev} title="Clipe anterior (←)">
              <Icon name="chevronLeft" size={18} /> Anterior
            </button>
          )}
          {onNext && (
            <button className="btn btn-secondary" onClick={onNext} title="Próximo clipe (→)">
              Próximo <Icon name="chevronRight" size={18} />
            </button>
          )}
          <a className="btn btn-secondary" href={`https://www.dailymotion.com/video/${encodeURIComponent(dmId)}`} target="_blank" rel="noreferrer noopener">
            <Icon name="external" size={17} /> Abrir no Dailymotion
          </a>
          <span className="clip-modal-note">O clipe começa sem som para tocar sozinho; toque em “Ativar som” para ouvir sem recarregar o vídeo.</span>
        </div>
      </div>
    </div>
  )
}

/** Cartão de clipe/trailer (miniatura + título + duração). */
export function ClipCard({ clip, onPlay, heading, compact }: { clip: TrailerClip; onPlay: () => void; heading?: string; compact?: boolean }) {
  const title = clip.sourceTitle ?? clip.title
  return (
    <button className={`clip-card ${compact ? 'compact' : ''}`} onClick={onPlay} title={ptText(heading ?? title)}>
      <span className="clip-thumb">
        {clip.poster ? <img src={clip.poster} alt="" loading="lazy" referrerPolicy="no-referrer" /> : <span className="clip-thumb-empty" />}
        <span className="clip-play"><Icon name="play" size={20} /></span>
        {clip.duration && <span className="clip-duration">{clip.duration}</span>}
        {heading && <span className="clip-tag"><Tr text={heading} /></span>}
      </span>
      <span className="clip-info">
        <strong>{heading ? <Tr text={heading} /> : <Tr text={clip.title} />}</strong>
        <em><Tr text={title} /></em>
        <small>{[clip.owner, clip.verified ? '✓' : null].filter(Boolean).join(' ')}</small>
      </span>
    </button>
  )
}
