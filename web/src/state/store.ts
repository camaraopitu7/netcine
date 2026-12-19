import { create } from 'zustand'
import type { Addon, HomeRow, Meta, SavedTitle, Settings, UserData, Video } from '../lib/types'
import {
  DEFAULT_SETTINGS, PROFILES_KEY, loadSettings, lsGet, lsSet, makeProfile, saveSettings,
  type ProfilesStore,
} from '../lib/storage'
import { cachedAddons, cachedCatalogRows, homeCatalogs, installedUrls, loadAddons, loadHomeRows, removeAddon, saveInstalled } from '../lib/repository'
import { installAddon as installAddonApi } from '../lib/repository'
import { setMediaProxy } from '../lib/http'
import { artworkBackground, artworkPoster } from '../lib/artwork'

export const PROFILE_COLORS = ['#E50914', '#3B82F6', '#F59E0B', '#10B981', '#8B5CF6']

export function savedFromMeta(m: Pick<Meta, 'id' | 'type' | 'name' | 'poster' | 'background' | 'genres'>): SavedTitle {
  return {
    id: m.id,
    type: m.type,
    name: m.name,
    poster: artworkPoster(m.poster),
    background: artworkBackground(m.background),
    genres: m.genres ?? [],
  }
}

function readProfiles(): { profiles: UserData[]; active: string | null } {
  const raw = lsGet<ProfilesStore | null>(PROFILES_KEY, null)
  if (!raw || !Array.isArray(raw.profiles)) return { profiles: [], active: null }
  const profiles = raw.profiles
    .filter((p) => p && typeof p.name === 'string')
    .map((p) => ({
      ...p,
      ad: p.ad === true,
      list: Array.isArray(p.list) ? p.list : [],
      history: p.history && typeof p.history === 'object' ? p.history : {},
      searches: Array.isArray(p.searches) ? p.searches : [],
      ratings: p.ratings && typeof p.ratings === 'object' ? p.ratings : {},
      trailers: Array.isArray(p.trailers) ? p.trailers : [],
      ratedTitles: Array.isArray(p.ratedTitles) ? p.ratedTitles : [],
      ts: typeof p.ts === 'number' ? p.ts : Date.now(),
    }))
  const active = raw.active && profiles.some((p) => p.name === raw.active) ? raw.active : null
  return { profiles, active }
}

function persistProfiles(profiles: UserData[], active: string | null): void {
  lsSet(PROFILES_KEY, { profiles, active } satisfies ProfilesStore)
}

interface AppState {
  settings: Settings
  profiles: UserData[]
  activeName: string | null

  updateSettings: (patch: Partial<Settings>) => void
  refreshFromStorage: () => void

  selectProfile: (name: string) => void
  createProfile: (name: string, color?: string) => string
  removeProfile: (name: string) => void
  signOut: () => void
  patchUser: (fn: (u: UserData) => UserData) => void

  toggleList: (m: Meta) => boolean
  isInList: (id: string) => boolean
  addSearch: (q: string) => void
  addTrailerSeen: (m: Pick<Meta, 'id' | 'type' | 'name' | 'poster' | 'background' | 'genres'>) => void
  setRating: (id: string, value: number, m?: Pick<Meta, 'id' | 'type' | 'name' | 'poster' | 'background' | 'genres'>) => void
  toggleAD: () => void
  saveProgress: (args: { meta: Meta; video: Video | null; posMs: number; durMs: number }) => void
  progressOf: (key: string) => number

  addons: Addon[]
  addonsReady: boolean
  loadAddonsNow: (force?: boolean) => Promise<void>
  installAddonUrl: (url: string) => Promise<Addon>
  uninstallAddon: (url: string) => Promise<void>

  homeRows: HomeRow[]
  homeReady: boolean
  loadHome: (force?: boolean) => Promise<void>
}

let homeLoading: Promise<void> | null = null

export const useApp = create<AppState>((set, get) => {
  const initialProfiles = readProfiles()
  const initialSettings = loadSettings()
  setMediaProxy(initialSettings.proxyUrl)
  // Add-ons e fileiras já guardados abrem na hora (modo offline incluso).
  const initialAddons = cachedAddons()
  let initialRows: HomeRow[] = []

  const mutateUser = (fn: (u: UserData) => UserData) => {
    const { profiles, activeName } = get()
    if (!activeName) return
    const next = profiles.map((p) => (p.name === activeName ? fn(p) : p))
    persistProfiles(next, activeName)
    set({ profiles: next })
  }

  return {
    settings: initialSettings,
    profiles: initialProfiles.profiles,
    activeName: initialProfiles.active,

    updateSettings: (patch) => {
      const next = { ...get().settings, ...patch }
      saveSettings(next)
      if (patch.proxyUrl !== undefined) setMediaProxy(next.proxyUrl)
      set({ settings: next })
    },

    refreshFromStorage: () => {
      const p = readProfiles()
      const s = loadSettings()
      setMediaProxy(s.proxyUrl)
      set({ profiles: p.profiles, activeName: p.active, settings: s })
    },

    selectProfile: (name) => {
      const { profiles } = get()
      const hit = profiles.find((p) => p.name === name)
      if (!hit) return
      const updated = profiles.map((p) => (p.name === name ? { ...p, ts: Date.now() } : p))
      persistProfiles(updated, name)
      set({ profiles: updated, activeName: name })
    },

    createProfile: (name, color) => {
      const clean = name.trim().slice(0, 24)
      if (!clean) throw new Error('Digite um nome para o perfil.')
      const { profiles } = get()
      if (profiles.length >= 5) throw new Error('O limite é de 5 perfis por aparelho.')
      if (profiles.some((p) => p.name.toLowerCase() === clean.toLowerCase())) throw new Error('Já existe um perfil com esse nome.')
      const used = new Set(profiles.map((p) => p.color))
      const pick = color ?? PROFILE_COLORS.find((c) => !used.has(c)) ?? PROFILE_COLORS[profiles.length % PROFILE_COLORS.length]
      const next = [...profiles, makeProfile(clean, pick)]
      persistProfiles(next, clean)
      set({ profiles: next, activeName: clean })
      return clean
    },

    removeProfile: (name) => {
      const { profiles, activeName } = get()
      const next = profiles.filter((p) => p.name !== name)
      const active = activeName === name ? null : activeName
      persistProfiles(next, active)
      set({ profiles: next, activeName: active })
    },

    signOut: () => {
      persistProfiles(get().profiles, null)
      set({ activeName: null })
    },

    patchUser: (fn) => mutateUser(fn),

    toggleList: (m) => {
      const u = get().profiles.find((p) => p.name === get().activeName)
      const has = !!u?.list.some((x) => x.id === m.id)
      mutateUser((user) => {
        const list = has ? user.list.filter((x) => x.id !== m.id) : [savedFromMeta(m), ...user.list]
        return { ...user, list, ratedTitles: ensureRatedTitle(user.ratedTitles, user.ratings, m, !has) }
      })
      return !has
    },

    isInList: (id) => {
      const u = get().profiles.find((p) => p.name === get().activeName)
      return !!u?.list.some((x) => x.id === id)
    },

    addSearch: (q) => {
      const clean = q.trim()
      if (!clean) return
      mutateUser((user) => {
        const searches = [clean, ...user.searches.filter((s) => s.toLowerCase() !== clean.toLowerCase())].slice(0, 12)
        return { ...user, searches }
      })
    },

    addTrailerSeen: (m) => {
      mutateUser((user) => {
        const item = savedFromMeta(m)
        const trailers = [item, ...user.trailers.filter((x) => x.id !== m.id)].slice(0, 20)
        return { ...user, trailers }
      })
    },

    setRating: (id, value, m) => {
      mutateUser((user) => {
        const prev = user.ratings[id] ?? 0
        const nextVal = prev === value ? 0 : value
        const ratings = { ...user.ratings }
        if (nextVal === 0) delete ratings[id]
        else ratings[id] = nextVal
        let ratedTitles = user.ratedTitles
        if (m) ratedTitles = ensureRatedTitle(ratedTitles, ratings, m, nextVal !== 0)
        else if (nextVal === 0) ratedTitles = ratedTitles.filter((x) => x.id !== id)
        return { ...user, ratings, ratedTitles }
      })
    },

    toggleAD: () => {
      mutateUser((user) => ({ ...user, ad: !user.ad }))
    },

    saveProgress: ({ meta, video, posMs, durMs }) => {
      if (!Number.isFinite(durMs) || durMs <= 0) return
      const key = video ? video.id : meta.id
      const now = Date.now()
      mutateUser((user) => {
        const history = { ...user.history }
        const prev = history[key]
        const finished = posMs >= durMs * 0.95
        if (posMs < 15_000 && !finished) {
          if (prev) {
            delete history[key]
            return { ...user, history }
          }
          return user
        }
        history[key] = {
          key,
          id: meta.id,
          type: meta.type,
          name: meta.name,
          poster: meta.poster ?? prev?.poster ?? null,
          background: meta.background ?? prev?.background ?? null,
          genres: meta.genres ?? prev?.genres ?? [],
          season: video?.season ?? 0,
          episode: video?.episode ?? 0,
          epTitle: video?.title ?? '',
          pos: finished ? durMs : posMs,
          dur: durMs,
          t: now,
          done: finished,
        }
        // Mantém o histórico enxuto: no máximo 120 títulos/episódios.
        const entries = Object.entries(history)
        if (entries.length > 140) {
          entries.sort((a, b) => b[1].t - a[1].t)
          for (const [k] of entries.slice(120)) delete history[k]
        }
        return { ...user, history }
      })
    },

    progressOf: (key) => {
      const u = get().profiles.find((p) => p.name === get().activeName)
      const e = u?.history[key]
      if (!e || e.done) return 0
      return e.pos
    },

    addons: initialAddons,
    addonsReady: false,
    loadAddonsNow: async (force = false) => {
      if (get().addonsReady && !force) return
      const list = await loadAddons((partial) => {
        // Parcial em ordem de instalação; a ordenação final chega no fim.
        set({ addons: partial })
      })
      set({ addons: list, addonsReady: true })
    },

    installAddonUrl: async (url) => {
      const addon = await installAddonApi(url)
      // Atualiza a lista local com o novo manifest.
      const list = await loadAddons((partial) => set({ addons: partial }))
      set({ addons: list, addonsReady: true })
      return addon
    },

    uninstallAddon: async (url) => {
      removeAddon(url)
      saveInstalled(installedUrls())
      set({ addons: get().addons.filter((a) => a.transportUrl !== url) })
      const list = await loadAddons()
      set({ addons: list })
    },

    homeRows: initialRows,
    homeReady: false,
    loadHome: async (force = false) => {
      if (homeLoading && !force) return homeLoading
      const p = (async () => {
        set({ homeReady: false })
        // 1) fileiras guardadas aparecem imediatamente
        if (!initialRows.length) {
          const cached = await cachedCatalogRows(get().addons.length ? get().addons : cachedAddons())
          if (cached.length) {
            initialRows = cached
            set({ homeRows: cached })
          }
        }
        // 2) garante add-ons carregados
        if (!get().addonsReady) await get().loadAddonsNow()
        const rowsMap = new Map<string, HomeRow>()
        for (const r of get().homeRows) rowsMap.set(r.key, r)
        // 3) rede: cada fileira entra quando fica pronta (o cache acima só antecipa a pintura)
        await loadHomeRows(get().addons, (row) => {
          rowsMap.set(row.key, row)
          set({ homeRows: [...rowsMap.values()] })
        })
        const refs = homeCatalogs(get().addons)
        const orderKey = new Map(refs.map((r) => [`${r.addon.transportUrl}|${r.catalog.type}|${r.catalog.id}`, r.order]))
        const finalRows = [...rowsMap.values()].sort((a, b) => (orderKey.get(a.key) ?? 999) - (orderKey.get(b.key) ?? 999))
        initialRows = finalRows
        set({ homeRows: finalRows, homeReady: true })
        homeLoading = null
      })()
      homeLoading = p
      return p
    },
  }
})

function ensureRatedTitle(
  ratedTitles: SavedTitle[],
  ratings: Record<string, number>,
  m: Pick<Meta, 'id' | 'type' | 'name' | 'poster' | 'background' | 'genres'>,
  keep: boolean,
): SavedTitle[] {
  const has = ratedTitles.some((x) => x.id === m.id)
  const shouldKeep = keep || (ratings[m.id] ?? 0) !== 0
  if (shouldKeep && !has) return [savedFromMeta(m), ...ratedTitles].slice(0, 80)
  if (!shouldKeep) return ratedTitles.filter((x) => x.id !== m.id)
  if (!has) return [savedFromMeta(m), ...ratedTitles].slice(0, 80)
  return ratedTitles
}

/** Usuário ativo (ou null). */
export function useUser(): UserData | null {
  return useApp((s) => s.profiles.find((p) => p.name === s.activeName) ?? null)
}

/** Fileiras guardadas: hidrata o estado inicial com o cache do catálogo. */
export async function hydrateHomeCache(): Promise<void> {
  const st = useApp.getState()
  if (st.homeRows.length) return
  const rows = await cachedCatalogRows(st.addons.length ? st.addons : cachedAddons())
  if (rows.length) useApp.setState({ homeRows: rows })
}
