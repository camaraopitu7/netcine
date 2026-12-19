import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { DownloadRecord, Meta, StreamItem, SubtitleItem, Video } from '../lib/types'
import type { Route } from '../lib/router'
import { detailsUrl, navigate, playerUrl } from '../lib/router'
import { useApp } from '../state/store'
import { useDownloads } from '../state/downloads'
import { fallbackMeta, loadMeta, loadStreams, loadSubtitles } from '../lib/repository'
import { cinemetaMeta } from '../lib/addons'
import { getDownload } from '../lib/downloads'
import { fetchText } from '../lib/http'
import { fmtTime, runtimeShort } from '../lib/util'
import { Icon, Spinner } from '../components/Icon'
import { toast } from '../components/Misc'
import { Tr } from '../components/Tr'
import { localizeMetaName } from '../lib/titles'

// ---------------------------------------------------------------- legendas

function langLabel(lang: string): string {
  const l = lang.toLowerCase()
  if (l.startsWith('pt') || l.startsWith('por') || l.startsWith('pob')) return 'Português'
  if (l.startsWith('es') || l.startsWith('spa')) return 'Espanhol'
  if (l.startsWith('en') || l.startsWith('eng')) return 'Inglês'
  if (l.startsWith('fr') || l.startsWith('fra')) return 'Francês'
  return lang.toUpperCase()
}

function langCode(lang: string): string {
  const l = lang.toLowerCase()
  if (l.startsWith('pt') || l.startsWith('por') || l.startsWith('pob')) return 'pt-BR'
  if (l.startsWith('es') || l.startsWith('spa')) return 'es'
  if (l.startsWith('en') || l.startsWith('eng')) return 'en'
  return l.slice(0, 2) || 'und'
}

/** Converte SRT/legendas comuns em WebVTT para o <track> do navegador. */
export function srtToVtt(raw: string): string {
  let t = raw.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n')
  if (/^WEBVTT/.test(t)) return t
  t = t.replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, '$1.$2')
  // Remove a numeração das linhas de tempo, que o WebVTT não usa.
  t = t.replace(/^\d+\s*\n(?=\d{2}:\d{2}:\d{2}\.\d{3}\s*-->)/gm, '')
  t = t.replace(/^(\d{2}:\d{2}:\d{2}\.\d{3}\s*-->)/gm, '$1')
  // Garante horas no início dos tempos (00:01:02.000).
  t = t.replace(/^(\d{2}:\d{2}\.\d{3})(\s*-->)/gm, '00:$1$2').replace(/(--> )(\d{2}:\d{2}\.\d{3})/g, '$100:$2')
  return `WEBVTT\n\n${t.trim()}\n`
}

function isHlsUrl(url: string): boolean {
  return /\.m3u8($|[?#])/i.test(url) || /m3u8/i.test(url)
}

function sortedEpisodes(m: Meta): Video[] {
  return m.videos.filter((v) => v.season > 0 && v.episode > 0).sort((a, b) => a.season - b.season || a.episode - b.episode)
}

function nextEpisodeOf(m: Meta, cur: Video | null): Video | null {
  if (!cur || m.type !== 'series') return null
  const list = sortedEpisodes(m)
  const idx = list.findIndex((v) => v.id === cur.id)
  if (idx < 0) return null
  return list[idx + 1] ?? null
}

function streamText(s: StreamItem): string {
  return `${s.name} ${s.title} ${s.description}`.toLowerCase()
}

function streamTagList(s: StreamItem): { label: string; tone: 'dub' | 'leg' | 'plain' | 'warn' }[] {
  const raw = streamText(s)
  const tags: { label: string; tone: 'dub' | 'leg' | 'plain' | 'warn' }[] = []
  if (s.dubbed || raw.includes('dublado') || raw.includes('🇧🇷')) tags.push({ label: 'Dublado', tone: 'dub' })
  else if (raw.includes('legendado')) tags.push({ label: 'Legendado', tone: 'leg' })
  if (s.audioDescription) tags.push({ label: 'Audiodescrição', tone: 'leg' })
  if (s.quality) tags.push({ label: s.quality, tone: 'plain' })
  if (s.notWebReady || /hdcam|camrip|telesync/.test(raw) || /\bcam\b/.test(raw)) tags.push({ label: 'Baixa qualidade', tone: 'warn' })
  if (/\.mkv($|[?#])/i.test(s.url)) tags.push({ label: 'MKV (pode não tocar)', tone: 'warn' })
  return tags
}

function streamDisplayName(s: StreamItem): string {
  const name = (s.name || s.addon || 'Fonte').trim()
  return name.replace(/^FenixFlix\s*/i, 'FenixFlix ') || 'Fonte'
}

// ---------------------------------------------------------------- player

export function PlayerPage({ route }: { route: Route }) {
  const type = route.parts[1] || 'movie'
  const id = route.parts[2] || ''
  const vParam = route.params.get('v')
  const downId = route.params.get('down')

  const autoplayNext = useApp((s) => s.settings.autoplayNext)
  const activeName = useApp((s) => s.activeName)
  const addonsReady = useApp((s) => s.addonsReady)

  const [meta, setMeta] = useState<Meta | null>(null)
  const [episode, setEpisode] = useState<Video | null>(null)
  const [downloadRec, setDownloadRec] = useState<DownloadRecord | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState<string | null>(null)

  const [streams, setStreams] = useState<StreamItem[]>([])
  const [streamsDone, setStreamsDone] = useState(false)
  const [streamErrors, setStreamErrors] = useState<string[]>([])
  const [selectedUrl, setSelectedUrl] = useState<string | null>(null)
  const [failedUrls, setFailedUrls] = useState<Set<string>>(new Set())
  const [streamsReload, setStreamsReload] = useState(0)
  const [triedPlay, setTriedPlay] = useState(false)

  const [playing, setPlaying] = useState(false)
  const [currentTime, setCurrentTime] = useState(0)
  const [duration, setDuration] = useState(0)
  const [volume, setVolume] = useState(1)
  const [muted, setMuted] = useState(false)
  const [menu, setMenu] = useState<'sources' | 'subs' | 'eps' | null>(null)
  const [controlsVisible, setControlsVisible] = useState(true)
  const [fullscreen, setFullscreen] = useState(false)

  const [subs, setSubs] = useState<SubtitleItem[]>([])
  const [subsLoading, setSubsLoading] = useState(false)
  const [subsLoadedFor, setSubsLoadedFor] = useState<string | null>(null)
  const [subtitle, setSubtitle] = useState<{ label: string; url: string } | null>(null)
  const [subLoading, setSubLoading] = useState(false)

  const [endedNext, setEndedNext] = useState<Video | null>(null)
  const [countdown, setCountdown] = useState<number | null>(null)
  const [eventOver, setEventOver] = useState(false) // chegou ao fim (mesmo sem próximo episódio)

  const containerRef = useRef<HTMLDivElement>(null)
  const playerRef = useRef<HTMLVideoElement>(null)
  const hlsRef = useRef<{ destroy: () => void } | null>(null)
  const hideTimer = useRef<number | undefined>(undefined)
  const lastSaved = useRef(0)
  const seekedFor = useRef<string>('')
  const pendingSeek = useRef<number | null>(null)
  const resumeMs = useRef(0)
  const subtitleUrls = useRef<string[]>([])

  const metaRef = useRef<Meta | null>(null)
  const epRef = useRef<Video | null>(null)
  const selectedUrlRef = useRef<string | null>(null)
  metaRef.current = meta
  epRef.current = episode
  selectedUrlRef.current = selectedUrl

  const historyKey = meta ? (episode ? episode.id : meta.id) : ''
  const streamTargetId = meta ? (episode ? episode.id : meta.id) : ''
  const selectedStream = useMemo(() => streams.find((s) => s.url === selectedUrl) ?? null, [streams, selectedUrl])
  const dl = useDownloads()

  // ------------------------------------------------------------ inicialização

  useEffect(() => {
    let alive = true
    ;(async () => {
      try {
        if (downId) {
          const rec = await getDownload(downId).catch(() => null)
          if (!alive) return
          if (!rec) {
            setLoadError('Este download não está mais guardado no aparelho.')
            setLoading(false)
            return
          }
          setDownloadRec(rec)
          setMeta(rec.meta ?? { id: rec.metaId, type: rec.type, name: rec.name, poster: rec.poster ?? null, background: rec.background ?? null, genres: rec.genres ?? [], videos: rec.video ? [rec.video] : [], cast: [] })
          setEpisode(rec.video ?? null)
          setLoading(false)
          return
        }
        // Garante os add-ons carregados antes de pedir fontes.
        if (!useApp.getState().addonsReady) await useApp.getState().loadAddonsNow()
        const addonsList = useApp.getState().addons
        let m = await loadMeta(addonsList, type, id).catch(() => null)
        if (!alive) return
        if (!m) m = await cinemetaMeta(type, id).catch(() => null)
        if (!alive) return
        if (!m) {
          setLoadError('Não consegui carregar os detalhes deste título agora. Verifique a conexão e tente de novo.')
          setLoading(false)
          return
        }
        if (m.type === 'series' && m.videos.length === 0) {
          const fb = await fallbackMeta(addonsList, type, id, m.name, m).catch(() => null)
          if (!alive) return
          if (fb?.videos.length) m = { ...m, videos: fb.videos }
        }
        if (m.type === 'series') {
          const eps = m.videos.filter((v) => v.season > 0 && v.episode > 0)
          const all = eps.length ? eps : m.videos
          let v: Video | null = null
          if (vParam) v = all.find((x) => x.id === vParam) ?? m.videos.find((x) => x.id === vParam) ?? null
          if (!v) {
            const st = useApp.getState()
            const u = st.profiles.find((p) => p.name === st.activeName)
            const latest = u
              ? Object.values(u.history)
                  .filter((e) => e.id === m!.id && !e.done && e.dur > 0 && e.pos >= 15_000)
                  .sort((a, b) => b.t - a.t)[0]
              : null
            if (latest) v = all.find((x) => x.id === latest.key) ?? null
            if (!v) v = all.find((x) => x.season === 1 && x.episode === 1) ?? all[0] ?? null
          }
          if (!v) {
            setLoadError('Não encontrei os episódios desta série nos add-ons.')
            setLoading(false)
            return
          }
          setEpisode(v)
        }
        setMeta(m)
        setLoading(false)
      } catch {
        if (alive) {
          setLoadError('Algo deu errado ao abrir o player. Tente novamente.')
          setLoading(false)
        }
      }
    })()
    return () => {
      alive = false
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  // Posição salva para retomar (lida uma vez, quando já sabemos título/episódio).
  useEffect(() => {
    if (!historyKey || !activeName) return
    const st = useApp.getState()
    const u = st.profiles.find((p) => p.name === st.activeName)
    const e = u?.history[historyKey]
    resumeMs.current = e && !e.done && e.dur > 0 && e.pos >= 15_000 && e.pos < e.dur * 0.95 ? e.pos : 0
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [historyKey, activeName])

  // ------------------------------------------------------------ fontes (streams)

  useEffect(() => {
    if (loading) return
    if (downloadRec) {
      const url = URL.createObjectURL(downloadRec.blob)
      setSelectedUrl(url)
      return () => URL.revokeObjectURL(url)
    }
    if (!meta) return
    const ctrl = new AbortController()
    let active = true
    setStreams([])
    setStreamsDone(false)
    setStreamErrors([])
    setFailedUrls(new Set())
    setSelectedUrl(null)
    setStreamsReload(0)
    const target = episode ? episode.id : meta.id
    void loadStreams(
      useApp.getState().addons,
      meta.type,
      target,
      (res) => {
        if (!active) return
        setStreams(res.items)
        setStreamErrors(res.errors)
        setStreamsDone(res.final)
      },
      ctrl.signal,
    )
    return () => {
      active = false
      ctrl.abort()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [meta?.id, episode?.id, downloadRec, loading, streamsReload])

  // Escolhe automaticamente a melhor fonte disponível (ou a próxima que ainda não falhou).
  useEffect(() => {
    if (downloadRec) return
    if (!streams.length) return
    if (selectedUrl && streams.some((s) => s.url === selectedUrl)) return
    const next = streams.find((s) => !failedUrls.has(s.url))
    if (next) setSelectedUrl(next.url)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [streams, failedUrls, downloadRec])

  const destroyHls = useCallback(() => {
    try {
      hlsRef.current?.destroy()
    } catch {
      /* ignore */
    }
    hlsRef.current = null
  }, [])

  const failStream = useCallback((url: string) => {
    setFailedUrls((prev) => {
      if (prev.has(url)) return prev
      const next = new Set(prev)
      next.add(url)
      return next
    })
    setSelectedUrl((cur) => (cur === url ? null : cur))
  }, [])

  // ------------------------------------------------------------ anexa a fonte ao <video> (MP4 direto ou HLS via hls.js)

  useEffect(() => {
    const v = playerRef.current
    if (!v || !selectedUrl) return
    let destroyed = false
    destroyHls()
    const url = selectedUrl
    if (isHlsUrl(url) && !url.startsWith('blob:')) {
      void (async () => {
        try {
          const mod = await import('hls.js')
          const Hls = mod.default
          if (destroyed) return
          if (Hls.isSupported()) {
            const hls = new Hls({ enableWorker: true, maxBufferLength: 30 })
            hlsRef.current = hls
            hls.loadSource(url)
            hls.attachMedia(v)
            hls.on(Hls.Events.ERROR, (_evt: unknown, data: { fatal?: boolean }) => {
              if (data?.fatal) failStream(url)
            })
          } else if (v.canPlayType('application/vnd.apple.mpegurl')) {
            v.src = url
            v.load()
          } else {
            failStream(url)
          }
        } catch {
          if (!destroyed) failStream(url)
        }
      })()
    } else {
      v.src = url
      v.load()
    }
    return () => {
      destroyed = true
      destroyHls()
      try {
        v.pause()
        v.removeAttribute('src')
        v.load()
      } catch {
        /* ignore */
      }
    }
  }, [selectedUrl, failStream, destroyHls])

  // ------------------------------------------------------------ progresso

  const persistProgress = useCallback((force = false) => {
    const v = playerRef.current
    const m = metaRef.current
    if (!v || !m) return
    const dur = v.duration
    if (!isFinite(dur) || dur <= 0) return
    const now = Date.now()
    if (!force && now - lastSaved.current < 4500) return
    lastSaved.current = now
    useApp.getState().saveProgress({ meta: m, video: epRef.current, posMs: v.currentTime * 1000, durMs: dur * 1000 })
  }, [])

  useEffect(() => {
    const onUnload = () => persistProgress(true)
    window.addEventListener('beforeunload', onUnload)
    window.addEventListener('pagehide', onUnload)
    return () => {
      window.removeEventListener('beforeunload', onUnload)
      window.removeEventListener('pagehide', onUnload)
      persistProgress(true)
    }
  }, [persistProgress])

  // ------------------------------------------------------------ volume, tela cheia, controles

  useEffect(() => {
    const v = playerRef.current
    if (!v) return
    v.volume = volume
    v.muted = muted
  }, [volume, muted])

  useEffect(() => {
    const onChange = () => setFullscreen(!!document.fullscreenElement)
    document.addEventListener('fullscreenchange', onChange)
    return () => document.removeEventListener('fullscreenchange', onChange)
  }, [])

  const toggleFullscreen = useCallback(() => {
    const el = containerRef.current
    const v = playerRef.current
    if (document.fullscreenElement) {
      void document.exitFullscreen?.().catch(() => {})
      return
    }
    if (el?.requestFullscreen) {
      void el.requestFullscreen().catch(() => {
        ;(v as any)?.webkitEnterFullscreen?.()
      })
    } else {
      ;(v as any)?.webkitEnterFullscreen?.()
    }
  }, [])

  const togglePlay = useCallback(() => {
    const v = playerRef.current
    if (!v || !selectedUrlRef.current) return
    if (v.paused || v.ended) {
      if (v.ended) {
        v.currentTime = 0
        setEventOver(false)
      }
      void v.play().catch(() => {})
    } else {
      v.pause()
    }
  }, [])

  const seekBy = useCallback((delta: number) => {
    const v = playerRef.current
    if (!v || !isFinite(v.duration)) return
    v.currentTime = Math.min(v.duration - 0.5, Math.max(0, v.currentTime + delta))
  }, [])

  const bumpControls = useCallback(() => {
    setControlsVisible(true)
    window.clearTimeout(hideTimer.current)
    const v = playerRef.current
    if (v && !v.paused && !menu) {
      hideTimer.current = window.setTimeout(() => setControlsVisible(false), 3500)
    }
  }, [menu])

  useEffect(() => {
    window.clearTimeout(hideTimer.current)
    if (playing && !menu) {
      hideTimer.current = window.setTimeout(() => setControlsVisible(false), 3500)
    } else {
      setControlsVisible(true)
    }
    return () => window.clearTimeout(hideTimer.current)
  }, [playing, menu])

  // ------------------------------------------------------------ atalhos de teclado

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null
      if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT' || t.isContentEditable)) {
        if (e.key === 'Escape') (t as HTMLElement).blur()
        return
      }
      if (e.key === 'Escape') {
        if (menu) setMenu(null)
        else if (eventOver || endedNext) {
          setEndedNext(null)
          setEventOver(false)
          setCountdown(null)
        } else if (document.fullscreenElement) void document.exitFullscreen?.().catch(() => {})
        else navigate(detailsUrl(type, id))
        return
      }
      if (!metaRef.current || !selectedUrlRef.current) return
      const v = playerRef.current
      if (!v) return
      switch (e.key) {
        case ' ':
        case 'k':
        case 'K':
          e.preventDefault()
          togglePlay()
          break
        case 'ArrowRight':
        case 'l':
        case 'L':
          e.preventDefault()
          seekBy(10)
          bumpControls()
          break
        case 'ArrowLeft':
        case 'j':
        case 'J':
          e.preventDefault()
          seekBy(-10)
          bumpControls()
          break
        case 'ArrowUp':
          e.preventDefault()
          setVolume((x) => Math.min(1, Math.round((x + 0.1) * 100) / 100))
          setMuted(false)
          break
        case 'ArrowDown':
          e.preventDefault()
          setVolume((x) => Math.max(0, Math.round((x - 0.1) * 100) / 100))
          break
        case 'm':
        case 'M':
          setMuted((x) => !x)
          break
        case 'f':
        case 'F':
          toggleFullscreen()
          break
        default:
          return
      }
      bumpControls()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [menu, eventOver, endedNext, type, id, togglePlay, seekBy, toggleFullscreen, bumpControls])

  // ------------------------------------------------------------ próximo episódio / contagem

  useEffect(() => {
    if (countdown == null || !endedNext || !meta) return
    if (countdown <= 0) {
      navigate(playerUrl(meta.type, meta.id, endedNext.id))
      return
    }
    const t = window.setTimeout(() => setCountdown((c) => (c == null ? null : c - 1)), 1000)
    return () => window.clearTimeout(t)
  }, [countdown, endedNext, meta])

  // ------------------------------------------------------------ eventos do <video>

  const onLoadedMetadata = () => {
    const v = playerRef.current
    if (!v) return
    setDuration(isFinite(v.duration) ? v.duration : 0)
    if (seekedFor.current !== historyKey) {
      seekedFor.current = historyKey
      const target = resumeMs.current
      if (target > 5000 && target < (v.duration * 1000) * 0.95) {
        try {
          v.currentTime = target / 1000
        } catch {
          /* ignore */
        }
        setCurrentTime(target / 1000)
        toast(`Retomando de ${fmtTime(target / 1000)}`)
      }
    } else if (pendingSeek.current != null) {
      // Troca de fonte: continua do mesmo ponto.
      try {
        v.currentTime = Math.min(v.duration - 1, pendingSeek.current / 1000)
      } catch {
        /* ignore */
      }
      pendingSeek.current = null
    }
    v.volume = volume
    v.muted = muted
    void v
      .play()
      .then(() => setPlaying(true))
      .catch(() => setPlaying(false))
  }

  const onEnded = () => {
    setPlaying(false)
    const v = playerRef.current
    const m = metaRef.current
    if (v && m) {
      const dur = isFinite(v.duration) && v.duration > 0 ? v.duration : v.currentTime
      useApp.getState().saveProgress({ meta: m, video: epRef.current, posMs: dur * 1000, durMs: dur * 1000 })
    }
    const nxt = nextEpisodeOf(m ?? ({ videos: [] } as unknown as Meta), epRef.current)
    setEndedNext(nxt)
    setEventOver(true)
    if (nxt && autoplayNext) setCountdown(5)
    else setCountdown(null)
  }

  const chooseSource = (s: StreamItem) => {
    setFailedUrls((prev) => {
      if (!prev.has(s.url)) return prev
      const next = new Set(prev)
      next.delete(s.url)
      return next
    })
    const v = playerRef.current
    pendingSeek.current = v && isFinite(v.currentTime) && v.currentTime > 0 ? v.currentTime * 1000 : null
    setMenu(null)
    if (s.url === selectedUrl) return
    setSelectedUrl(s.url)
  }

  const reloadStreams = () => {
    setStreamsReload((n) => n + 1)
  }

  // ------------------------------------------------------------ legendas

  const openMenu = (m: 'sources' | 'subs' | 'eps') => {
    setMenu((cur) => (cur === m ? null : m))
    if (m === 'subs' && meta && !downloadRec) {
      const target = episode ? episode.id : meta.id
      if (subsLoadedFor !== target) {
        setSubsLoading(true)
        setSubsLoadedFor(target)
        void loadSubtitles(useApp.getState().addons, meta.type, target)
          .then((list) => setSubs(list))
          .catch(() => setSubs([]))
          .finally(() => setSubsLoading(false))
      }
    }
  }

  const removeTracks = () => {
    const v = playerRef.current
    if (v) v.querySelectorAll('track').forEach((t) => t.remove())
    for (const u of subtitleUrls.current) URL.revokeObjectURL(u)
    subtitleUrls.current = []
  }

  const chooseSubtitle = async (sub: SubtitleItem | null) => {
    const v = playerRef.current
    if (!v) return
    removeTracks()
    setSubtitle(null)
    if (!sub) {
      setMenu(null)
      return
    }
    setSubLoading(true)
    try {
      const raw = await fetchText(sub.url, { timeoutMs: 9000, retries: 1 })
      if (!raw || raw.length < 10) throw new Error('vazio')
      const blob = new Blob([srtToVtt(raw)], { type: 'text/vtt;charset=utf-8' })
      const url = URL.createObjectURL(blob)
      subtitleUrls.current.push(url)
      const track = document.createElement('track')
      track.kind = 'subtitles'
      track.label = langLabel(sub.lang)
      track.srclang = langCode(sub.lang)
      track.src = url
      track.default = true
      v.appendChild(track)
      if (track.track) track.track.mode = 'showing'
      setSubtitle({ label: langLabel(sub.lang), url })
      toast(`Legenda em ${langLabel(sub.lang)} ativada`)
      setMenu(null)
    } catch {
      toast('Não consegui carregar essa legenda (o servidor pode bloquear o navegador).')
    } finally {
      setSubLoading(false)
    }
  }

  useEffect(
    () => () => {
      removeTracks()
      // eslint-disable-next-line react-hooks/exhaustive-deps
    },
    [],
  )

  // ------------------------------------------------------------ derivados de exibição

  const title = meta ? localizeMetaName(meta.name, meta) : ''
  const epPrefix = episode ? `T${episode.season} E${episode.episode}` : ''
  const epTitle = episode && episode.title && episode.title !== 'Episódio' ? episode.title : ''
  const allFailed = !!selectedUrl === false && !downloadRec && streamsDone && streams.length > 0 && streams.every((s) => failedUrls.has(s.url))
  const noSources = !downloadRec && streamsDone && streams.length === 0
  const showBigPlay = !playing && !!selectedUrl && !endedNext && !allFailed && !streamsDone === false ? true : !playing && !!selectedUrl && !endedNext && !allFailed
  const episodes = useMemo(() => (meta ? sortedEpisodes(meta) : []), [meta])
  const controlsShown = controlsVisible || !playing || !!menu || eventOver
  const pct = duration > 0 ? (currentTime / duration) * 100 : 0

  const backToDetails = () => {
    if (meta) navigate(detailsUrl(meta.type, meta.id))
    else window.history.back()
  }

  return (
    <div className={`player-page ${controlsShown ? '' : 'hide-cursor'} ${fullscreen ? 'is-fullscreen' : ''}`} ref={containerRef}>
      <div
        className="player-stage"
        onMouseMove={bumpControls}
        onTouchStart={bumpControls}
        onPointerDown={bumpControls}
      >
        {meta && (
          <video
            ref={playerRef}
            className="player-video"
            playsInline
            preload="metadata"
            poster={meta.background ?? meta.poster ?? undefined}
            onClick={() => {
              if (endedNext || eventOver) return
              if (!playing) togglePlay()
              else bumpControls()
            }}
            onLoadedMetadata={onLoadedMetadata}
            onDurationChange={() => {
              const v = playerRef.current
              if (v && isFinite(v.duration)) setDuration(v.duration)
            }}
            onTimeUpdate={() => {
              const v = playerRef.current
              if (!v) return
              setCurrentTime(v.currentTime)
              persistProgress(false)
            }}
            onPlay={() => {
              setPlaying(true)
              setTriedPlay(true)
            }}
            onPause={() => {
              setPlaying(false)
              persistProgress(true)
            }}
            onWaiting={() => setTriedPlay(true)}
            onCanPlay={() => setTriedPlay(false)}
            onEnded={onEnded}
            onError={() => {
              const v = playerRef.current
              const url = selectedUrlRef.current
              if (!v || !url || !v.currentSrc) return
              // Falha de rede/CORS/codec: tenta a próxima fonte automaticamente.
              failStream(url)
            }}
          />
        )}

        {/* Carregando título / fontes */}
        {loading && (
          <div className="player-center">
            <Spinner size={36} />
            <p>Preparando o player…</p>
          </div>
        )}

        {!loading && loadError && (
          <div className="player-center">
            <span className="player-msg-icon"><Icon name="wifiOff" size={34} /></span>
            <h2>Não deu para abrir o vídeo</h2>
            <p>{loadError}</p>
            <div className="player-center-actions">
              <button className="btn btn-primary" onClick={() => navigate(detailsUrl(type, id))}>Voltar aos detalhes</button>
            </div>
          </div>
        )}

        {!loading && meta && !loadError && !downloadRec && !streamsDone && streams.length === 0 && (
          <div className="player-center">
            <Spinner size={36} />
            <p>Buscando fontes nos add-ons…</p>
            <small>Dubladas em pt-BR têm prioridade. As URLs do FenixFlix são geradas na hora.</small>
          </div>
        )}

        {!loading && meta && !loadError && noSources && (
          <div className="player-center">
            <span className="player-msg-icon"><Icon name="wifiOff" size={34} /></span>
            <h2>Nenhuma fonte tocável encontrada</h2>
            <p>
              Os add-ons responderam, mas nenhum mandou um link direto de vídeo para este {meta.type === 'series' ? 'episódio' : 'título'}.
              Add-ons de torrent (Torrentio, Comet, MediaFusion) não tocam no navegador; o FenixFlix costuma ter links diretos em português.
            </p>
            {streamErrors.length > 0 && (
              <details className="player-details">
                <summary>O que cada add-on respondeu</summary>
                <ul>
                  {streamErrors.map((e, i) => (
                    <li key={i}>{e}</li>
                  ))}
                </ul>
              </details>
            )}
            <div className="player-center-actions">
              <button className="btn btn-primary" onClick={reloadStreams}><Icon name="refresh" size={18} /> Tentar de novo</button>
              <button className="btn btn-ghost" onClick={() => navigate('/addons')}><Icon name="addons" size={18} /> Ver add-ons</button>
              <button className="btn btn-ghost" onClick={backToDetails}>Voltar</button>
            </div>
          </div>
        )}

        {!loading && meta && allFailed && (
          <div className="player-center">
            <span className="player-msg-icon"><Icon name="wifiOff" size={34} /></span>
            <h2>As fontes não tocaram no navegador</h2>
            <p>
              {streams.length === 1 ? 'A única fonte encontrada falhou' : `As ${streams.length} fontes encontradas falharam`} — o link pode ter expirado, estar em outro formato (MKV) ou o servidor bloqueou o navegador.
            </p>
            <div className="player-center-actions">
              <button className="btn btn-primary" onClick={reloadStreams}><Icon name="refresh" size={18} /> Buscar fontes de novo</button>
              <button className="btn btn-ghost" onClick={backToDetails}>Voltar aos detalhes</button>
            </div>
          </div>
        )}

        {showBigPlay && !loading && (
          <button className="player-bigplay" onClick={togglePlay} aria-label="Reproduzir">
            <span>{triedPlay && !playing ? <Spinner size={40} /> : <Icon name="play" size={44} />}</span>
          </button>
        )}

        {/* Fim do vídeo: próximo episódio / voltar */}
        {meta && eventOver && selectedUrl && (
          <div className="player-ended">
            <div className="ended-card">
              <span className="kicker">Você terminou {episode ? `T${episode.season} E${episode.episode}` : 'este título'}</span>
              {endedNext ? (
                <>
                  <h3>Próximo: T{endedNext.season} E{endedNext.episode}</h3>
                  <p><Tr text={endedNext.title} fallback="Próximo episódio" /></p>
                  {countdown != null && <small>Começando automaticamente em {countdown}s…</small>}
                  <div className="player-center-actions">
                    <button className="btn btn-primary" onClick={() => navigate(playerUrl(meta.type, meta.id, endedNext.id))}>
                      <Icon name="play" size={18} /> Assistir agora
                    </button>
                    <button className="btn btn-ghost" onClick={() => { setCountdown(null); setEndedNext(null) }}>
                      {countdown != null ? 'Cancelar' : 'Fechar'}
                    </button>
                    <button className="btn btn-ghost" onClick={backToDetails}>Detalhes</button>
                  </div>
                </>
              ) : (
                <>
                  <h3>Título concluído</h3>
                  <p>Ele já entrou nas suas recomendações. Que tal avaliar ou escolher o próximo?</p>
                  <div className="player-center-actions">
                    <button className="btn btn-primary" onClick={backToDetails}>Voltar aos detalhes</button>
                    <button className="btn btn-ghost" onClick={() => navigate('/')}>Ver recomendações</button>
                  </div>
                </>
              )}
            </div>
          </div>
        )}

        {/* Camada de controles */}
        {meta && !loadError && (
          <div className={`player-ui ${controlsShown ? 'show' : ''}`}>
            <div className="player-top">
              <button className="player-round" onClick={backToDetails} aria-label="Voltar">
                <Icon name="back" size={22} />
              </button>
              <div className="player-title">
                <strong><Tr text={title} /></strong>
                {episode && (
                  <span>
                    {epPrefix}
                    {epTitle ? <> · <Tr text={epTitle} /></> : null}
                  </span>
                )}
              </div>
              <div className="player-top-right">
                {downloadRec && <span className="player-chip"><Icon name="downloads" size={14} /> Offline</span>}
                {!downloadRec && (
                  <>
                    {subtitle && <span className="player-chip"><Icon name="subtitles" size={14} /> {subtitle.label}</span>}
                    {selectedStream && streamTagList(selectedStream).filter((t) => t.tone === 'dub' || t.tone === 'leg').map((t) => <span key={t.label} className={`player-chip ${t.tone}`}>{t.label}</span>)}
                    {!streamsDone && <span className="player-chip"><Spinner size={13} /> fontes</span>}
                  </>
                )}
              </div>
            </div>

            <div className="player-bottom">
              {selectedUrl && (
                <div className="seek-row">
                  <span className="seek-time">{fmtTime(currentTime)}</span>
                  <div className="seek-wrap">
                    <input
                      className="seek-range"
                      type="range"
                      min={0}
                      max={Math.max(0.1, duration || 0.1)}
                      step={0.1}
                      value={Math.min(currentTime, duration || currentTime || 0.1)}
                      onChange={(e) => {
                        const v = playerRef.current
                        const val = parseFloat(e.target.value)
                        if (v && isFinite(v.duration)) v.currentTime = val
                        setCurrentTime(val)
                      }}
                      aria-label="Posição do vídeo"
                      style={{ ['--pct' as any]: `${pct}%` }}
                    />
                  </div>
                  <span className="seek-time">{fmtTime(duration || 0)}</span>
                </div>
              )}
              <div className="ctrl-row">
                <div className="ctrl-left">
                  <button className="player-round primary" onClick={togglePlay} aria-label={playing ? 'Pausar' : 'Reproduzir'} disabled={!selectedUrl}>
                    <Icon name={playing ? 'pause' : 'play'} size={22} />
                  </button>
                  <div className="ctrl-volume">
                    <button className="player-round" onClick={() => setMuted((m) => !m)} aria-label={muted || volume === 0 ? 'Ativar som' : 'Silenciar'}>
                      <Icon name={muted || volume === 0 ? 'mute' : 'volume'} size={20} />
                    </button>
                    <input
                      className="vol-range"
                      type="range"
                      min={0}
                      max={1}
                      step={0.05}
                      value={muted ? 0 : volume}
                      onChange={(e) => {
                        const val = parseFloat(e.target.value)
                        setVolume(val)
                        setMuted(val === 0)
                      }}
                      aria-label="Volume"
                    />
                  </div>
                  <span className="ctrl-time">{fmtTime(currentTime)} / {fmtTime(duration || 0)}</span>
                </div>
                <div className="ctrl-right">
                  {!downloadRec && (
                    <button className={`player-pill ${menu === 'sources' ? 'active' : ''}`} onClick={() => openMenu('sources')}>
                      {streamsDone ? <Icon name="list" size={18} /> : <Spinner size={16} />}
                      <span>Fontes{streams.length ? ` (${streams.length})` : ''}</span>
                    </button>
                  )}
                  {meta.type === 'series' && episodes.length > 0 && (
                    <button className={`player-pill ${menu === 'eps' ? 'active' : ''}`} onClick={() => openMenu('eps')}>
                      <Icon name="tv" size={18} /> <span>Episódios</span>
                    </button>
                  )}
                  {!downloadRec && (
                    <button className={`player-pill ${menu === 'subs' ? 'active' : ''}`} onClick={() => openMenu('subs')}>
                      <Icon name="subtitles" size={18} /> <span className="hide-xs">Legendas</span>
                    </button>
                  )}
                  <button className="player-round" onClick={toggleFullscreen} aria-label="Tela cheia">
                    <Icon name="fullscreen" size={20} />
                  </button>
                </div>
              </div>
            </div>
          </div>
        )}

        {/* Painéis: fontes, episódios, legendas */}
        {menu && meta && (
          <div className="player-sheet-backdrop" onClick={() => setMenu(null)}>
            <div className="player-sheet" role="dialog" aria-modal="true" aria-label={menu === 'sources' ? 'Fontes de vídeo' : menu === 'subs' ? 'Legendas' : 'Episódios'} onClick={(e) => e.stopPropagation()}>
              <div className="sheet-head">
                <div>
                  <h3>{menu === 'sources' ? 'Fontes de vídeo' : menu === 'subs' ? 'Legendas' : 'Episódios'}</h3>
                  <p>
                    {menu === 'sources'
                      ? 'Dubladas em pt-BR e melhor resolução primeiro. As URLs são buscadas na hora.'
                      : menu === 'subs'
                        ? 'Legendas dos add-ons (OpenSubtitles etc.). Em português primeiro.'
                        : 'Escolha um episódio para assistir'}
                  </p>
                </div>
                <button className="round-btn" onClick={() => setMenu(null)} aria-label="Fechar painel">
                  <Icon name="close" size={20} />
                </button>
              </div>

              {menu === 'sources' && (
                <div className="sheet-list">
                  {streams.map((s, i) => {
                    const tags = streamTagList(s)
                    const active = s.url === selectedUrl
                    const failed = failedUrls.has(s.url)
                    const busy = dl.tasks[`${meta.id}::${episode?.id ?? 'movie'}`]?.status === 'downloading' && dl.tasks[`${meta.id}::${episode?.id ?? 'movie'}`]?.subtitle.includes(s.name)
                    return (
                      <div key={s.url} className={`source-row ${active ? 'active' : ''} ${failed ? 'failed' : ''}`}>
                        <button className="source-pick" onClick={() => chooseSource(s)}>
                          <span className="source-rank">{active ? <Icon name="play" size={16} /> : i + 1}</span>
                          <span className="source-info">
                            <strong>{streamDisplayName(s)}</strong>
                            <span className="source-tags">
                              {tags.map((t, k) => <em key={k} className={`tag tag-${t.tone}`}>{t.label}</em>)}
                              <em className="tag tag-plain">{s.addon}</em>
                              {failed && <em className="tag tag-warn">falhou</em>}
                            </span>
                          </span>
                        </button>
                        <button className="source-dl" onClick={() => { dl.start(meta, episode, s); toast('Download iniciado — acompanhe pelo botão Downloads') }} disabled={busy} title="Baixar para assistir offline" aria-label={`Baixar fonte ${streamDisplayName(s)}`}>
                          {busy ? <Spinner size={18} /> : <Icon name="download" size={19} />}
                        </button>
                      </div>
                    )
                  })}
                  {!streamsDone && (
                    <p className="sheet-note"><Spinner size={15} /> Ainda aguardando {streams.length ? 'outros add-ons' : 'os add-ons'}…</p>
                  )}
                  {streamErrors.length > 0 && (
                    <details className="player-details light">
                      <summary>Respostas dos add-ons ({streamErrors.length})</summary>
                      <ul>{streamErrors.map((e, i) => <li key={i}>{e}</li>)}</ul>
                    </details>
                  )}
                  <p className="sheet-note">Dica: o botão de baixar guarda o vídeo no navegador para assistir offline. Se o servidor bloquear, configure um proxy em Ajustes → Avançado.</p>
                </div>
              )}

              {menu === 'subs' && (
                <div className="sheet-list">
                  <button className={`source-row select ${!subtitle ? 'active' : ''}`} onClick={() => void chooseSubtitle(null)}>
                    <span className="source-info"><strong>Legendas desligadas</strong></span>
                  </button>
                  {subsLoading && <p className="sheet-note"><Spinner size={15} /> Procurando legendas nos add-ons…</p>}
                  {!subsLoading && subs.length === 0 && <p className="sheet-note">Nenhuma legenda encontrada para este {episode ? 'episódio' : 'título'} — ou o add-on de legendas não tem CORS liberado no navegador.</p>}
                  {subs.map((s) => (
                    <button key={s.url} className={`source-row select ${subtitle?.url === s.url ? 'active' : ''}`} disabled={subLoading} onClick={() => void chooseSubtitle(s)}>
                      <span className="source-info">
                        <strong><Icon name="subtitles" size={17} /> {langLabel(s.lang)}</strong>
                        <span className="source-tags"><em className="tag tag-plain">{s.lang}</em></span>
                      </span>
                    </button>
                  ))}
                  {subLoading && <p className="sheet-note"><Spinner size={15} /> Baixando legenda…</p>}
                </div>
              )}

              {menu === 'eps' && (
                <div className="sheet-list">
                  {episodes.map((v) => {
                    const cur = episode?.id === v.id
                    const st = useApp.getState()
                    const u = st.profiles.find((p) => p.name === st.activeName)
                    const e = u?.history[v.id]
                    const prog = e && e.dur > 0 ? Math.min(100, Math.round((e.pos / e.dur) * 100)) : 0
                    return (
                      <button key={v.id} className={`source-row select ep ${cur ? 'active' : ''}`} onClick={() => { setMenu(null); navigate(playerUrl(meta.type, meta.id, v.id)) }}>
                        <span className="ep-sheet-thumb">
                          {v.thumbnail ? <img src={v.thumbnail} alt="" loading="lazy" referrerPolicy="no-referrer" /> : null}
                          {cur && <span className="ep-sheet-now"><Icon name="play" size={16} /></span>}
                          {prog > 0 && !e?.done && <span className="card-progress"><i style={{ width: `${prog}%` }} /></span>}
                        </span>
                        <span className="source-info">
                          <strong>T{v.season} E{v.episode} · <Tr text={v.title} /></strong>
                          <span className="source-tags">
                            {v.runtime && <em className="tag tag-plain">{runtimeShort(v.runtime)}</em>}
                            {e?.done && <em className="tag tag-dub">assistido</em>}
                            {cur && <em className="tag tag-leg">tocando agora</em>}
                          </span>
                        </span>
                      </button>
                    )
                  })}
                </div>
              )}
            </div>
          </div>
        )}
      </div>
    </div>
  )
}
