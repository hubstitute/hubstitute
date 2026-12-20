import { useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { seg } from '../api'
import { useChange, useGet } from '../hooks'
import { Empty, ErrorBox, Field, Loading, Text } from '../components'
import type { Org, Repo, User } from '../types'
import { RepoList } from './Home'

export function Orgs({ me }: { me: User }) {
  const orgs = useGet<Org[]>('/user/orgs?per_page=100')
  return (
    <section>
      <h1>Organizations</h1>
      <ErrorBox error={orgs.error} />
      {orgs.isPending ? (
        <Loading />
      ) : orgs.data?.length === 0 ? (
        <Empty>{me.login} isn't a member of any organization.</Empty>
      ) : (
        <ul className="list" aria-label="Organizations">
          {orgs.data?.map((org) => (
            <li key={org.id}>
              <Link to={`/orgs/${org.login}`} className="title">
                {org.login}
              </Link>
              {org.description && <div className="muted small">{org.description}</div>}
            </li>
          ))}
        </ul>
      )}
      {me.site_admin && <NewOrg me={me} />}
    </section>
  )
}

/** Site admins create organizations through GitHub Enterprise Server's admin API. */
function NewOrg({ me }: { me: User }) {
  const [login, setLogin] = useState('')
  const create = useChange<Org>(
    () => ({ method: 'POST', path: '/admin/organizations', body: { login, admin: me.login } }),
    ['/user/orgs'],
    () => setLogin(''),
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    create.mutate()
  }
  return (
    <form onSubmit={submit} className="panel narrow">
      <h2>New organization</h2>
      <p className="muted small">You'll be its owner.</p>
      <Field label="Organization name">
        <input value={login} onChange={(event) => setLogin(event.target.value)} required />
      </Field>
      <ErrorBox error={create.error} />
      <button type="submit" disabled={create.isPending}>
        Create organization
      </button>
    </form>
  )
}

export function OrgPage() {
  const { org } = useParams()
  const details = useGet<Org>(`/orgs/${seg(org!)}`)
  const repos = useGet<Repo[]>(`/orgs/${seg(org!)}/repos?per_page=100`)
  return (
    <section>
      <h1>{org}</h1>
      <ErrorBox error={details.error ?? repos.error} />
      {details.data?.description && <Text>{details.data.description}</Text>}
      <h2>Repositories</h2>
      {repos.isPending ? (
        <Loading />
      ) : repos.data?.length === 0 ? (
        <Empty>No repositories yet.</Empty>
      ) : (
        <RepoList repos={repos.data ?? []} />
      )}
    </section>
  )
}
