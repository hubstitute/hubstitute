import { useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router'
import { seg } from '../api'
import { useChange, useGet } from '../hooks'
import { ErrorBox, Field } from '../components'
import type { Org, Repo, User } from '../types'

export function NewRepo({ me }: { me: User }) {
  const navigate = useNavigate()
  const orgs = useGet<Org[]>('/user/orgs?per_page=100')
  const [owner, setOwner] = useState(me.login)
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [isPrivate, setPrivate] = useState(false)
  const [autoInit, setAutoInit] = useState(true)
  const create = useChange<Repo>(
    () => ({
      method: 'POST',
      path: owner === me.login ? '/user/repos' : `/orgs/${seg(owner)}/repos`,
      body: { name, description: description || undefined, private: isPrivate, auto_init: autoInit },
    }),
    ['/user/repos', '/orgs/'],
    (repo) => navigate(`/repos/${repo.full_name}`),
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    create.mutate()
  }
  return (
    <section className="narrow">
      <h1>New repository</h1>
      <form onSubmit={submit}>
        <div className="row">
          <Field label="Owner">
            <select value={owner} onChange={(event) => setOwner(event.target.value)}>
              <option value={me.login}>{me.login}</option>
              {orgs.data?.map((org) => (
                <option key={org.id} value={org.login}>
                  {org.login}
                </option>
              ))}
            </select>
          </Field>
          <Field label="Repository name">
            <input value={name} onChange={(event) => setName(event.target.value)} required autoFocus />
          </Field>
        </div>
        <Field label="Description">
          <input value={description} onChange={(event) => setDescription(event.target.value)} />
        </Field>
        <label className="check">
          <input type="checkbox" checked={isPrivate} onChange={(event) => setPrivate(event.target.checked)} />
          Private
        </label>
        <label className="check">
          <input type="checkbox" checked={autoInit} onChange={(event) => setAutoInit(event.target.checked)} />
          Add a README
        </label>
        <ErrorBox error={create.error} />
        <button type="submit" disabled={create.isPending}>
          Create repository
        </button>
      </form>
    </section>
  )
}
