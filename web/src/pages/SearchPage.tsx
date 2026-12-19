import { useEffect, useMemo, useRef, useState } from 'react'
import type { Meta } from '../lib/types'
import type { Route } from '../lib/router'
import { detailsUrl, navigate, searchUrl } from '../lib/router'
import { useApp, useUser } from '../state/store'
import { searchAll } from '../lib/repository'
import { localSearch } from '../lib/search'
import { MetaCard } from '../components/MetaCard'
import { Icon, Spinner } from '../components/Icon'
import { EmptyState, SectionTitle } from '../components/Misc'
import { prefetchNames } from '../lib/translate'

/** Busca agregada nos catálogos dos add-ons, com resultados locais instantâneos. */
export function SearchPage({ route }: { route: Route }) {
  const addons = useApp((s) => s.addons)
  const addonsReady = useApp((s) => s.addonsReady)
  const loadAddonsNow = useApp((s) => s.loadAddonsNow)
  const homeRows = useApp((s) => s.homeRows)
  const user = useUser()
  const addSearch = useApp((s) => s.addSearch)

  const routeQ = route.params.get('q') ?? ''
  const [text, setText] = useState(routeQ)
  const [query, setQuery] = useState(routeQ)
  const [results, setResults] = useState<Meta[]>([])
  const [loading, setLoading] = useState(false)
  const [touched, setTouched] = useState(!!routeQ)
  const inputRef = useRef<HTMLInputElement>(null)
  const searchSeq = useRef(0)

  const pool = useMemo(() => {
    const seen = new Set<string>()
    const out: Meta[] = []
    for (const r of homeRows) {
      for (const m of r.items) {
        if (seen.has(m.id)) continue
        seen.add(m.id)
        out.push(m)
      }
    }
    return out
  }, [homeRows])

  // Mantém o campo sincronizado quando a rota muda (atalho, voltar/avançar).
  useEffect(() => {
    setText(routeQ)
    setQuery(routeQ)
    setTouched(!!routeQ)
  }, [routeQ])

  useEffect(() => {
    if (!addonsReady) void loadAddonsNow()
  }, [addonsReady, loadAddonsNow])

  // Debounce da digitação.
  useEffect(() => {
    const clean = text.trim()
    if (clean === query) return
    const t = window.setTimeout(() => {
      setQuery(clean)
      setTouched(true)
      if (clean) navigate(searchUrl(clean), { replace: true })
    }, 380)
    return () => window.clearTimeout(t)
  }, [text, query])

  // Resultados locais enquanto a rede responde.
  const local = useMemo(() => localSearch(pool, query, 40), [pool, query])

  useEffect(() => {
    const q = query.trim()
    if (!q) {
      setResults([])
      setLoading(false)
      return
    }
    if (!addonsReady && addons.length === 0) return
    const seq = ++searchSeq.current
    const ctrl = new AbortController()
    setLoading(true)
    if (local.length) setResults(local)
    const timer = window.setTimeout(() => addSearch(q), 900)
    void searchAll(
      addons,
      q,
      (partial) => {
        if (seq !== searchSeq.current) return
        setResults(partial)
      },
      ctrl.signal,
    )
      .then((final) => {
        if (seq !== searchSeq.current) return
        setResults(final)
        prefetchNames(final.slice(0, 24))
      })
      .catch(() => {
        if (seq === searchSeq.current && local.length) setResults(local)
      })
      .finally(() => {
        if (seq === searchSeq.current) setLoading(false)
      })
    return () => {
      window.clearTimeout(timer)
      ctrl.abort()
    }
    // local entra só como ponto de partida; a busca de rede não deve repetir a cada tecla já resolvida.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [query, addons, addonsReady])

  const submit = (e: React.FormEvent) => {
    e.preventDefault()
    const q = text.trim()
    setQuery(q)
    setTouched(true)
    if (q) {
      addSearch(q)
      navigate(searchUrl(q), { replace: true })
    }
    inputRef.current?.blur()
  }

  const showResults = query.length > 0
  const initialHint = !query
  const noResults = showResults && !loading && results.length === 0 && touched

  return (
    <div className="page search-page">
      <div className="search-head">
        <form className="search-form" onSubmit={submit} role="search">
          <Icon name="search" size={22} />
          <input
            ref={inputRef}
            className="search-input"
            value={text}
            onChange={(e) => setText(e.target.value)}
            placeholder="Busque por filme, série, anime…"
            aria-label="Buscar títulos"
            autoFocus
            autoComplete="off"
            spellCheck={false}
            enterKeyHint="search"
          />
          {text ? (
            <button type="button" className="search-clear" onClick={() => { setText(''); setQuery(''); setTouched(true); inputRef.current?.focus() }} aria-label="Limpar busca">
              <Icon name="close" size={19} />
            </button>
          ) : null}
          <button type="submit" className="btn btn-primary search-go">Buscar</button>
        </form>

        {initialHint && user?.searches.length ? (
          <div className="recent-searches">
            <span className="recent-label">Buscas recentes</span>
            <div className="chips">
              {user.searches.slice(0, 10).map((s) => (
                <button key={s} className="chip chip-btn" onClick={() => { setText(s); setQuery(s); setTouched(true); addSearch(s); navigate(searchUrl(s), { replace: true }) }}>
                  <Icon name="clock" size={14} /> {s}
                </button>
              ))}
            </div>
          </div>
        ) : null}
      </div>

      {initialHint ? (
        <div className="search-suggestions">
          <SectionTitle icon="fire">Sugestões para começar</SectionTitle>
          <p className="muted">Digite o nome de um filme ou série. A busca consulta todos os add-ons instalados ao mesmo tempo e prioriza o que já está em português.</p>
          <div className="suggestion-grid">
            {['Vingadores', 'La Casa de Papel', 'Duna', 'Round 6', 'Homem-Aranha', 'Stranger Things', 'Wandinha', 'The Last of Us'].map((s) => (
              <button key={s} className="suggestion" onClick={() => { setText(s); setQuery(s); setTouched(true); addSearch(s); navigate(searchUrl(s), { replace: true }) }}>
                <Icon name="search" size={16} />
                <span>{s}</span>
              </button>
            ))}
          </div>
        </div>
      ) : null}

      {showResults ? (
        <section className="search-results" aria-live="polite">
          <SectionTitle
            right={
              loading ? (
                <span className="section-hint"><Spinner size={14} /> buscando nos add-ons…</span>
              ) : results.length ? (
                <span className="section-hint">{results.length} resultado{results.length === 1 ? '' : 's'}</span>
              ) : null
            }
          >
            Resultados para “{query}”
          </SectionTitle>

          {results.length > 0 ? (
            <div className="meta-grid">
              {results.map((m) => (
                <MetaCard key={`${m.type}:${m.id}`} meta={m} onOpen={(x) => navigate(detailsUrl(x.type, x.id))} />
              ))}
            </div>
          ) : noResults ? (
            <EmptyState
              icon="search"
              title="Nada encontrado com esse nome"
              text="Tente outra grafia, o nome original em inglês ou apenas uma parte do título. Catálogos de torrent não respondem no navegador."
              action={
                <div className="empty-actions">
                  <button className="btn btn-ghost" onClick={() => { setText(''); setQuery(''); inputRef.current?.focus() }}>Limpar busca</button>
                </div>
              }
            />
          ) : (
            <div className="meta-grid">
              {Array.from({ length: 12 }).map((_, i) => (
                <div key={i} className="meta-card skeleton" aria-hidden="true">
                  <div className="meta-card-art shimmer" />
                </div>
              ))}
            </div>
          )}
        </section>
      ) : null}
    </div>
  )
}
