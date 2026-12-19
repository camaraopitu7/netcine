import { create } from 'zustand'
import type { DownloadRecord, Meta, StreamItem, Video } from '../lib/types'
import { downloadKey, downloadStream, listDownloads, removeDownload } from '../lib/downloads'
import { toast } from '../components/Misc'

export interface DlTask {
  id: string
  title: string
  subtitle: string
  poster?: string | null
  status: 'downloading' | 'done' | 'failed' | 'cancelled'
  loaded: number
  total: number
  error?: string
  createdAt: number
}

interface DownloadsState {
  tasks: Record<string, DlTask>
  order: string[]
  completed: DownloadRecord[]
  ready: boolean
  load: () => Promise<void>
  start: (meta: Meta, video: Video | null, stream: StreamItem) => string
  cancel: (id: string) => void
  remove: (id: string) => Promise<void>
  dismiss: (id: string) => void
}

const cancels = new Map<string, () => void>()

export const useDownloads = create<DownloadsState>((set, get) => ({
  tasks: {},
  order: [],
  completed: [],
  ready: false,

  load: async () => {
    const rows = await listDownloads()
    set({ completed: rows, ready: true })
  },

  start: (meta, video, stream) => {
    const id = downloadKey(meta.id, video?.id)
    const sub = video ? `T${video.season} E${video.episode} · ${video.title}` : meta.type === 'movie' ? 'Filme' : 'Título'
    const task: DlTask = {
      id,
      title: meta.name,
      subtitle: `${sub} · ${stream.name || stream.quality || 'fonte selecionada'}`,
      poster: meta.poster ?? null,
      status: 'downloading',
      loaded: 0,
      total: 0,
      createdAt: Date.now(),
    }
    set((s) => ({
      tasks: { ...s.tasks, [id]: task },
      order: [id, ...s.order.filter((x) => x !== id)],
    }))
    const handle = downloadStream(meta, video, stream, {
      onProgress: (loaded, total) => {
        const cur = get().tasks[id]
        if (!cur || cur.status !== 'downloading') return
        set((s) => ({ tasks: { ...s.tasks, [id]: { ...cur, loaded, total: total || cur.total } } }))
      },
    })
    cancels.set(id, handle.cancel)
    handle.promise
      .then((rec) => {
        cancels.delete(id)
        set((s) => ({
          tasks: { ...s.tasks, [id]: { ...s.tasks[id], status: 'done', loaded: rec.size, total: rec.size } },
          completed: [rec, ...s.completed.filter((r) => r.id !== id)],
        }))
        toast(`“${meta.name}” disponível offline em Downloads`)
      })
      .catch((err: unknown) => {
        cancels.delete(id)
        const aborted = err instanceof DOMException && err.name === 'AbortError'
        const message = aborted ? 'Download cancelado.' : err instanceof Error ? err.message : 'Não consegui baixar este vídeo.'
        set((s) => ({
          tasks: { ...s.tasks, [id]: { ...s.tasks[id], status: aborted ? 'cancelled' : 'failed', error: message } },
        }))
        if (!aborted) toast('O download falhou — veja os detalhes em Downloads')
      })
    return id
  },

  cancel: (id) => {
    cancels.get(id)?.()
    cancels.delete(id)
  },

  remove: async (id) => {
    await removeDownload(id)
    set((s) => ({ completed: s.completed.filter((r) => r.id !== id) }))
  },

  dismiss: (id) => {
    if (get().tasks[id]?.status === 'downloading') return
    set((s) => {
      const tasks = { ...s.tasks }
      delete tasks[id]
      return { tasks, order: s.order.filter((x) => x !== id) }
    })
  },
}))
