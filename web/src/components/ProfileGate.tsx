import { useState } from 'react'
import { Icon } from './Icon'
import { ProfileAvatar } from './Poster'
import { useApp, PROFILE_COLORS } from '../state/store'

/** "Quem está assistindo?": escolha/criação de perfis locais (até 5 por aparelho). */
export function ProfileGate() {
  const profiles = useApp((s) => s.profiles)
  const selectProfile = useApp((s) => s.selectProfile)
  const createProfile = useApp((s) => s.createProfile)
  const removeProfile = useApp((s) => s.removeProfile)

  const [adding, setAdding] = useState(profiles.length === 0)
  const [manage, setManage] = useState(false)
  const [name, setName] = useState('')
  const [color, setColor] = useState(PROFILE_COLORS[profiles.length % PROFILE_COLORS.length])
  const [error, setError] = useState('')

  const submit = (e: React.FormEvent) => {
    e.preventDefault()
    try {
      createProfile(name, color)
      setName('')
      setError('')
      setAdding(false)
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Não consegui criar o perfil.')
    }
  }

  return (
    <div className="profile-gate">
      <div className="gate-inner">
        <div className="gate-brand">
          <img src={`${(import.meta as any).env?.BASE_URL || './'}icons/mark.png`} alt="" />
          <span>NETCINE</span>
        </div>

        {!adding ? (
          <>
            <h1 className="gate-title">Quem está assistindo?</h1>
            <p className="gate-sub">Cada perfil guarda a sua lista, histórico, notas e preferências neste aparelho.</p>
            <div className="gate-profiles" role="list">
              {profiles.map((p) => (
                <div key={p.name} className={`gate-profile ${manage ? 'managing' : ''}`} role="listitem">
                  <button
                    className="gate-profile-btn"
                    onClick={() => (manage ? undefined : selectProfile(p.name))}
                    aria-label={manage ? p.name : `Entrar como ${p.name}`}
                    tabIndex={manage ? -1 : 0}
                  >
                    <ProfileAvatar name={p.name} color={p.color} size={104} />
                    <span className="gate-profile-name">{p.name}</span>
                  </button>
                  {manage && (
                    <button
                      className="gate-remove"
                      onClick={() => {
                        if (window.confirm(`Excluir o perfil "${p.name}" e todos os dados dele neste aparelho?`)) removeProfile(p.name)
                        if (profiles.length <= 1) setManage(false)
                      }}
                      aria-label={`Excluir perfil ${p.name}`}
                    >
                      <Icon name="trash" size={16} />
                    </button>
                  )}
                </div>
              ))}
              {profiles.length < 5 && !manage && (
                <button className="gate-profile gate-add" onClick={() => { setAdding(true); setError(''); setColor(PROFILE_COLORS[profiles.length % PROFILE_COLORS.length]) }}>
                  <span className="gate-add-circle">
                    <Icon name="plus" size={40} stroke={1.8} />
                  </span>
                  <span className="gate-profile-name">Adicionar perfil</span>
                </button>
              )}
            </div>
            <div className="gate-actions">
              {profiles.length > 0 && (
                <button className="btn btn-ghost" onClick={() => setManage((m) => !m)}>
                  {manage ? 'Concluir' : 'Gerenciar perfis'}
                </button>
              )}
            </div>
          </>
        ) : (
          <form className="gate-form" onSubmit={submit}>
            <h1 className="gate-title">{profiles.length ? 'Novo perfil' : 'Bem-vindo à Netcine'}</h1>
            <p className="gate-sub">
              {profiles.length
                ? 'Escolha um nome e uma cor. O perfil fica salvo só neste aparelho.'
                : 'Crie seu primeiro perfil para montar sua lista, continuar de onde parou e receber recomendações.'}
            </p>
            <div className="gate-form-row">
              <ProfileAvatar name={name || '?'} color={color} size={84} />
              <div className="gate-form-fields">
                <label htmlFor="profile-name">Nome do perfil</label>
                <input
                  id="profile-name"
                  className="input"
                  value={name}
                  maxLength={24}
                  autoFocus
                  placeholder="Ex.: Maria, Sala, João…"
                  onChange={(e) => { setName(e.target.value); setError('') }}
                />
                <div className="swatches" role="radiogroup" aria-label="Cor do perfil">
                  {PROFILE_COLORS.map((c) => (
                    <button
                      type="button"
                      key={c}
                      role="radio"
                      aria-checked={c === color}
                      aria-label={`Cor ${c}`}
                      className={`swatch ${c === color ? 'active' : ''}`}
                      style={{ background: c }}
                      onClick={() => setColor(c)}
                    />
                  ))}
                </div>
              </div>
            </div>
            {error && <p className="form-error" role="alert">{error}</p>}
            <div className="gate-actions">
              <button type="submit" className="btn btn-primary" disabled={!name.trim()}>
                {profiles.length ? 'Criar perfil' : 'Começar a assistir'}
              </button>
              {profiles.length > 0 && (
                <button type="button" className="btn btn-ghost" onClick={() => { setAdding(false); setError('') }}>
                  Cancelar
                </button>
              )}
            </div>
          </form>
        )}
      </div>
      <p className="gate-foot">Feito para TV, celular e computador · Seus dados ficam neste navegador</p>
    </div>
  )
}
