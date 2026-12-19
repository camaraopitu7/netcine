import type { DownloadRecord, Settings, UserData } from './types'

// ---------------------------------------------------------------- localStorage

export function lsGet<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key)
    if (raw == null) return fallback
    return JSON.parse(raw) as T
  } catch {
    return fallback
  }
}

export function lsSet(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value))
  } catch {
    // Espaço cheio ou modo privado: o app continua funcionando sem persistir.
  }
}

export function lsRemove(key: string): void {
  try {
    localStorage.removeItem(key)
  } catch {
    /* ignore */
  }
}

// ---------------------------------------------------------------- IndexedDB

const DB_NAME = 'netcine_web'
const DB_VERSION = 1
let dbPromise: Promise<IDBDatabase | null> | null = null
const memKv = new Map<string, unknown>()

function openDb(): Promise<IDBDatabase | null> {
  if (dbPromise) return dbPromise
  dbPromise = new Promise((resolve) => {
    try {
      if (typeof indexedDB === 'undefined') {
        resolve(null)
        return
      }
      const req = indexedDB.open(DB_NAME, DB_VERSION)
      req.onupgradeneeded = () => {
        const db = req.result
        if (!db.objectStoreNames.contains('kv')) db.createObjectStore('kv')
        if (!db.objectStoreNames.contains('downloads')) db.createObjectStore('downloads', { keyPath: 'id' })
      }
      req.onsuccess = () => resolve(req.result)
      req.onerror = () => resolve(null)
      req.onblocked = () => resolve(null)
    } catch {
      resolve(null)
    }
  })
  return dbPromise
}

function reqAsPromise<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result)
    req.onerror = () => reject(req.error)
  })
}

export async function kvGet<T>(key: string): Promise<T | null> {
  const db = await openDb()
  if (!db) return (memKv.get(key) as T) ?? null
  try {
    const tx = db.transaction('kv', 'readonly')
    const value = await reqAsPromise(tx.objectStore('kv').get(key))
    return (value as T) ?? null
  } catch {
    return null
  }
}

export async function kvSet(key: string, value: unknown): Promise<void> {
  const db = await openDb()
  if (!db) {
    memKv.set(key, value)
    return
  }
  try {
    const tx = db.transaction('kv', 'readwrite')
    tx.objectStore('kv').put(value, key)
    await new Promise<void>((resolve) => {
      tx.oncomplete = () => resolve()
      tx.onerror = () => resolve()
      tx.onabort = () => resolve()
    })
  } catch {
    memKv.set(key, value)
  }
}

export async function kvDelete(key: string): Promise<void> {
  const db = await openDb()
  if (!db) {
    memKv.delete(key)
    return
  }
  try {
    const tx = db.transaction('kv', 'readwrite')
    tx.objectStore('kv').delete(key)
    await new Promise<void>((resolve) => {
      tx.oncomplete = () => resolve()
      tx.onerror = () => resolve()
    })
  } catch {
    /* ignore */
  }
}

// ---------------------------------------------------------------- downloads (IndexedDB)

export async function dlGetAll(): Promise<DownloadRecord[]> {
  const db = await openDb()
  if (!db) return []
  try {
    const tx = db.transaction('downloads', 'readonly')
    const rows = await reqAsPromise(tx.objectStore('downloads').getAll())
    return ((rows as DownloadRecord[]) ?? []).sort((a, b) => b.createdAt - a.createdAt)
  } catch {
    return []
  }
}

export async function dlGet(id: string): Promise<DownloadRecord | null> {
  const db = await openDb()
  if (!db) return null
  try {
    const tx = db.transaction('downloads', 'readonly')
    const row = await reqAsPromise(tx.objectStore('downloads').get(id))
    return (row as DownloadRecord) ?? null
  } catch {
    return null
  }
}

export async function dlPut(rec: DownloadRecord): Promise<boolean> {
  const db = await openDb()
  if (!db) return false
  try {
    const tx = db.transaction('downloads', 'readwrite')
    tx.objectStore('downloads').put(rec)
    return await new Promise<boolean>((resolve) => {
      tx.oncomplete = () => resolve(true)
      tx.onerror = () => resolve(false)
      tx.onabort = () => resolve(false)
    })
  } catch {
    return false
  }
}

export async function dlDelete(id: string): Promise<void> {
  const db = await openDb()
  if (!db) return
  try {
    const tx = db.transaction('downloads', 'readwrite')
    tx.objectStore('downloads').delete(id)
    await new Promise<void>((resolve) => {
      tx.oncomplete = () => resolve()
      tx.onerror = () => resolve()
    })
  } catch {
    /* ignore */
  }
}

// ---------------------------------------------------------------- perfis e ajustes

export const PROFILES_KEY = 'netcine_profiles_v1'
export const SETTINGS_KEY = 'netcine_settings_v1'
export const TR_CACHE_KEY = 'netcine_tr_v2'
export const INSTALLED_KEY = 'netcine_installed_v1'
export const ADDONS_CACHE_KEY = 'netcine_addon_manifests_v1'

export interface ProfilesStore {
  profiles: UserData[]
  active: string | null
}

export const DEFAULT_SETTINGS: Settings = {
  proxyUrl: '',
  autoplayClips: true,
  autoplayNext: true,
  prefer1080: true,
  reduceMotion: false,
  notifications: true,
}

export function loadSettings(): Settings {
  return { ...DEFAULT_SETTINGS, ...lsGet<Partial<Settings>>(SETTINGS_KEY, {}) }
}

export function saveSettings(s: Settings): void {
  lsSet(SETTINGS_KEY, s)
}

export function makeProfile(name: string, color: string): UserData {
  return {
    name,
    color,
    ts: Date.now(),
    list: [],
    history: {},
    searches: [],
    ad: false,
    ratings: {},
    trailers: [],
    ratedTitles: [],
  }
}
