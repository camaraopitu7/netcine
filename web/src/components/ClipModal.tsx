import { useEffect, useMemo, useState } from 'react'
import type { TrailerClip } from '../lib/types'
import { dmEmbedUrl, dmVideoId } from '../lib/clips'
import { Icon } from './Icon'

interface ClipModalProps {
  clip: TrailerClip
  heading?: string
  onClose: () => void
}

/** Player de clipes/trailers: Dailymotion incorporado, começa mudo e tem botão para ativar o som. */
export function ClipModal({ clip, heading, onClose }: ClipModalProps) {
  const [unmuted, setUnmuted] = useState(false)
  const src = useMemo(() => dmEmbedUrl(clip, { autoplay: true, mute: !unmuted }), [clip.id, unmuted])
  const dmId = dmVideoId(clip.id)

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    const prevOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      window.removeEventListener('keydown', onKey)
      document.body.style.overflow = prevOverflow
    }
  }, [onClose])

  // Se o clipe mudar, volta ao modo mudo (autoplay confiável).
  useEffect(() => setUnmuted(false), [clip.id])

  return (
    <div className="modal-backdrop" role="dialog" aria-modal="true" aria-label={`Clipe: ${clip.sourceTitle ?? clip.title}`} onClick={onClose}>
      <div className="clip-modal" onClick={(e) => e.stopPropagation()}>
        <div className="clip-modal-head">
          <div>
            <span className="kicker">{heading ?? 'Clipe'}</span>
            <h3>{clip.sourceTitle ?? clip.title}</h3>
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
            key={`${dmId}:${unmuted ? 'som' : 'mudo'}`}
            src={src}
            title={clip.sourceTitle ?? clip.title}
            allow="autoplay; fullscreen; picture-in-picture; encrypted-media"
            allowFullScreen
            referrerPolicy="strict-origin-when-cross-origin"
          />
        </div>
        <div className="clip-modal-foot">
          <button className={`btn ${unmuted ? 'btn-ghost' : 'btn-primary'}`} onClick={() => setUnmuted((v) => !v)}>
            <Icon name={unmuted ? 'volume' : 'mute'} size={18} />
            {unmuted ? 'Recarregar mudo' : 'Ativar som'}
          </button>
          <a className="btn btn-secondary" href={`https://www.dailymotion.com/video/${encodeURIComponent(dmId)}`} target="_blank" rel="noreferrer noopener">
            <Icon name="external" size={17} /> Abrir no Dailymotion
          </a>
          <span className="clip-modal-note">O clipe começa sem som para tocar sozinho; toque em “Ativar som” para ouvir.</span>
        </div>
      </div>
    </div>
  )
}

/** Cartão de clipe/trailer (miniatura + título + duração). */
export function ClipCard({ clip, onPlay, heading, compact }: { clip: TrailerClip; onPlay: () => void; heading?: string; compact?: boolean }) {
  return (
    <button className={`clip-card ${compact ? 'compact' : ''}`} onClick={onPlay} title={clip.sourceTitle ?? clip.title}>
      <span className="clip-thumb">
        {clip.poster ? <img src={clip.poster} alt="" loading="lazy" referrerPolicy="no-referrer" /> : <span className="clip-thumb-empty" />}
        <span className="clip-play"><Icon name="play" size={20} /></span>
        {clip.duration && <span className="clip-duration">{clip.duration}</span>}
        {heading && <span className="clip-tag">{heading}</span>}
      </span>
      <span className="clip-info">
        <strong>{heading ?? clip.title}</strong>
        <em>{(clip.sourceTitle ?? clip.title).slice(0, 90)}</em>
        <small>{[clip.owner, clip.verified ? '✓' : null].filter(Boolean).join(' ')}</small>
      </span>
    </button>
  )
}
