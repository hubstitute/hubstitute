import { useState, type FormEvent } from 'react'
import { useChange } from '../hooks'
import { ErrorBox, Field } from '../components'
import type { Token } from '../types'

/** The scopes worth choosing between; GitHub has more, which hubstitute treats the same way. */
const SCOPES = ['repo', 'workflow', 'read:org', 'admin:org', 'delete_repo']

/**
 * hubstitute tokens: what GitHub clients (gh, git, CI) are configured with. They act as the
 * user; the token is shown once.
 */
export function Tokens() {
  const [note, setNote] = useState('')
  const [scopes, setScopes] = useState<string[]>(['repo', 'workflow'])
  const [created, setCreated] = useState<Token | null>(null)
  const create = useChange<Token>(
    () => ({ method: 'POST', path: '/authorizations', body: { note, scopes } }),
    [],
    (token) => {
      setCreated(token)
      setNote('')
    },
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    create.mutate()
  }
  const toggle = (scope: string) =>
    setScopes((current) =>
      current.includes(scope) ? current.filter((s) => s !== scope) : [...current, scope],
    )
  return (
    <section className="narrow">
      <h1>Tokens</h1>
      <p className="muted">
        A token works like a GitHub personal access token: for the GitHub API, and for git over
        HTTPS (as the password).
      </p>
      {created && (
        <div className="panel success" role="status">
          <p>Copy your new token now: it won't be shown again.</p>
          <code data-testid="new-token">{created.token}</code>
        </div>
      )}
      <form onSubmit={submit}>
        <Field label="Note">
          <input value={note} onChange={(event) => setNote(event.target.value)} required />
        </Field>
        <fieldset>
          <legend>Scopes</legend>
          {SCOPES.map((scope) => (
            <label key={scope} className="check">
              <input type="checkbox" checked={scopes.includes(scope)} onChange={() => toggle(scope)} />
              {scope}
            </label>
          ))}
        </fieldset>
        <ErrorBox error={create.error} />
        <button type="submit" disabled={create.isPending}>
          Create token
        </button>
      </form>
    </section>
  )
}
