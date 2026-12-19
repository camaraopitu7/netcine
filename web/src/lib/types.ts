export interface CatalogDef {
  type: string
  id: string
  name: string
  searchable: boolean
  requiredExtras: string[]
  genres: string[]
}

export interface ResourceDef {
  name: string
  types: string[] | null
  idPrefixes: string[] | null
}

export interface Addon {
  transportUrl: string
  baseUrl: string
  id: string
  name: string
  description: string
  version: string
  logo: string | null
  background?: string | null
  types: string[]
  catalogs: CatalogDef[]
  resources: ResourceDef[]
  idPrefixes: string[] | null
  configurable: boolean
  configRequired: boolean
  loadError?: string | null
  builtin?: boolean
  /** Prioridade das fileiras na tela inicial (menor vem primeiro). */
  homePriority?: number
  /** Idioma principal dos catálogos/metadados (pt = já vem em português). */
  pt?: boolean
}

export interface Video {
  id: string
  title: string
  season: number
  episode: number
  released?: string | null
  thumbnail?: string | null
  overview?: string | null
  seasonName?: string | null
  runtime?: string | null
}

export interface Meta {
  id: string
  type: string
  name: string
  poster?: string | null
  background?: string | null
  logo?: string | null
  description?: string | null
  releaseInfo?: string | null
  rating?: string | null
  runtime?: string | null
  genres: string[]
  videos: Video[]
  cast: string[]
  director?: string | null
  ageRating?: string | null
  posterShape?: string | null
}

export interface TrailerClip {
  id: string
  title: string
  sourceTitle?: string | null
  duration?: string | null
  durationSeconds: number
  season?: number | null
  poster?: string | null
  source: string
  directUrl?: string | null
  language?: string | null
  owner?: string | null
  verified: boolean
  views: number
  spam: boolean
}

export interface StreamItem {
  addon: string
  name: string
  title: string
  description: string
  url: string
  quality: string
  dubbed: boolean
  headers: Record<string, string>
  notWebReady: boolean
  audioDescription: boolean
  resolution?: string | null
  audioLanguages?: string[]
  /** Nota calculada para ordenar as fontes. */
  score?: number
}

export interface SubtitleItem {
  lang: string
  url: string
  id?: string
}

export interface HomeRow {
  key: string
  title: string
  addon: string
  type: string
  items: Meta[]
}

export interface SavedTitle {
  id: string
  type: string
  name: string
  poster?: string | null
  background?: string | null
  genres: string[]
}

export interface WatchEntry {
  key: string
  id: string
  type: string
  name: string
  poster?: string | null
  background?: string | null
  genres: string[]
  season: number
  episode: number
  epTitle: string
  pos: number
  dur: number
  t: number
  done: boolean
}

export interface UserData {
  name: string
  avatar?: string | null
  color?: string
  ts: number
  list: SavedTitle[]
  history: Record<string, WatchEntry>
  searches: string[]
  ad: boolean
  ratings: Record<string, number>
  trailers: SavedTitle[]
  ratedTitles: SavedTitle[]
}

export interface DirEntry {
  name: string
  description: string
  logo?: string | null
  url: string
  types: string[]
  resources: string[]
  configurable: boolean
  configRequired: boolean
}

export interface ClipFeedItem {
  meta: Meta
  clip: TrailerClip
  dubbed: boolean
}

export interface Settings {
  proxyUrl: string
  autoplayClips: boolean
  autoplayNext: boolean
  prefer1080: boolean
  reduceMotion: boolean
  notifications: boolean
}

export interface DownloadRecord {
  id: string
  metaId: string
  type: string
  name: string
  title: string
  poster?: string | null
  background?: string | null
  genres: string[]
  season: number
  episode: number
  epTitle: string
  size: number
  createdAt: number
  blob: Blob
  /** Snapshot dos metadados para abrir a tela de detalhes offline. */
  meta?: Meta
  video?: Video | null
}

export interface DownloadProgress {
  id: string
  title: string
  subtitle?: string
  poster?: string | null
  status: 'preparing' | 'downloading' | 'done' | 'failed'
  loaded: number
  total: number
  error?: string
  metaId?: string
}
