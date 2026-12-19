import type { DownloadRecord, Meta, StreamItem, Video } from './types'
import { dlDelete, dlGet, dlGetAll, dlPut, loadSettings } from './storage'
import { proxied } from './http'

/**
 * Downloads para assistir offline: o arquivo é baixado pelo navegador (fetch em
 * streaming, com progresso) e guardado como Blob no IndexedDB. Se o servidor de
 * vídeo bloquear o download direto por CORS, o proxy configurado em Ajustes entra
 * em ação automaticamente.
 */

export const downloadKey = (metaId: string, videoId: string | null | undefined): string => `${metaId}::${videoId ?? 'movie'}`

export interface DownloadHandle {
  promise: Promise<DownloadRecord>
  cancel: () => void
}

export interface DownloadCallbacks {
  onProgress?: (loaded: number, total: number) => void
}

async function fetchMediaWithFallback(url: string, headers: Record<string, string>, signal: AbortSignal): Promise<Response> {
  const cleanHeaders: Record<string, string> = {}
  for (const [k, v] of Object.entries(headers || {})) {
    const lk = k.toLowerCase()
    if (lk === 'range' || lk === 'origin' || lk === 'referer' || lk === 'host') continue
    cleanHeaders[k] = v
  }
  let directErr: unknown = null
  try {
    const res = await fetch(url, { signal, headers: cleanHeaders, mode: 'cors', credentials: 'omit', redirect: 'follow' })
    if (res.ok) return res
    directErr = new Error(`O servidor respondeu HTTP ${res.status}.`)
    // 4xx/5xx não é CORS: não adianta repetir via proxy.
    throw Object.assign(new Error('http'), { httpStatus: res.status, detail: directErr })
  } catch (e) {
    const he = e as { httpStatus?: number; detail?: unknown; name?: string }
    if (he?.httpStatus) throw he.detail
    if (signal.aborted) throw new DOMException('Cancelado', 'AbortError')
    directErr = e
  }
  // Falha de rede/CORS: tenta o proxy configurado pelo usuário.
  const proxy = loadSettings().proxyUrl.trim()
  if (proxy) {
    try {
      const res = await fetch(proxied(url, proxy), { signal, mode: 'cors', credentials: 'omit', redirect: 'follow' })
      if (res.ok) return res
    } catch (e) {
      if (signal.aborted) throw new DOMException('Cancelado', 'AbortError')
    }
  }
  throw new Error(
    'O servidor de vídeo não liberou o download direto no navegador (bloqueio de CORS). ' +
      'Dica: configure um proxy em Ajustes → Avançado ou tente outra fonte MP4.',
  )
}

/** Baixa uma fonte e guarda no IndexedDB. Devolve um handle para acompanhar/cancelar. */
export function downloadStream(meta: Meta, video: Video | null, stream: StreamItem, cb: DownloadCallbacks = {}): DownloadHandle {
  const ctrl = new AbortController()
  const id = downloadKey(meta.id, video?.id)
  const run = async (): Promise<DownloadRecord> => {
    const res = await fetchMediaWithFallback(stream.url, stream.headers, ctrl.signal)
    const total = parseInt(res.headers.get('content-length') || '0', 10) || 0
    const type = res.headers.get('content-type') || 'video/mp4'
    let blob: Blob
    if (res.body && typeof res.body.getReader === 'function') {
      const reader = res.body.getReader()
      const chunks: BlobPart[] = []
      let loaded = 0
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        if (value) {
          chunks.push(value as BlobPart)
          loaded += value.byteLength
          cb.onProgress?.(loaded, total)
        }
      }
      if (!loaded) throw new Error('O servidor devolveu um arquivo vazio.')
      blob = new Blob(chunks, { type })
    } else {
      const buf = await res.arrayBuffer()
      cb.onProgress?.(buf.byteLength, buf.byteLength)
      blob = new Blob([buf], { type })
    }
    const rec: DownloadRecord = {
      id,
      metaId: meta.id,
      type: meta.type,
      name: meta.name,
      title: video?.title ?? meta.name,
      poster: meta.poster ?? null,
      background: meta.background ?? null,
      genres: meta.genres ?? [],
      season: video?.season ?? 0,
      episode: video?.episode ?? 0,
      epTitle: video?.title ?? '',
      size: blob.size,
      createdAt: Date.now(),
      blob,
      meta: {
        ...meta,
        videos: video ? [video] : [],
      },
      video: video ?? null,
    }
    const ok = await dlPut(rec)
    if (!ok) throw new Error('Não consegui guardar o arquivo no armazenamento do navegador (pode faltar espaço).')
    return rec
  }
  return { promise: run(), cancel: () => ctrl.abort() }
}

export async function listDownloads(): Promise<DownloadRecord[]> {
  return dlGetAll()
}

export async function getDownload(id: string): Promise<DownloadRecord | null> {
  return dlGet(id)
}

export async function removeDownload(id: string): Promise<void> {
  await dlDelete(id)
}

/** URL temporária para tocar o Blob guardado. Libere com revokeObjectURL quando sair do player. */
export function blobUrl(rec: DownloadRecord): string {
  return URL.createObjectURL(rec.blob)
}

export async function storageEstimate(): Promise<{ usage: number; quota: number } | null> {
  try {
    if (navigator.storage?.estimate) {
      const e = await navigator.storage.estimate()
      return { usage: e.usage ?? 0, quota: e.quota ?? 0 }
    }
  } catch {
    /* sem API */
  }
  return null
}

/** Pede ao navegador para não apagar os downloads quando faltar espaço. */
export async function persistStorage(): Promise<boolean> {
  try {
    if (navigator.storage?.persist) return await navigator.storage.persist()
  } catch {
    /* sem API */
  }
  return false
}
