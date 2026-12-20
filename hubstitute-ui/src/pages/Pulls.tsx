import { useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { useChange, useGet } from '../hooks'
import { Empty, ErrorBox, Field, Loading, State, Text, When } from '../components'
import type { Branch, Pull } from '../types'
import { IssueRuns } from './Actions'
import { Comments, StateFilter } from './Issues'
import { useRepo, useRepoApi, useRepoPath } from './Repo'

export function PullList() {
  const api = useRepoApi()
  const base = useRepoPath()
  const [params] = useSearchParams()
  const state = params.get('state') ?? 'open'
  const pulls = useGet<Pull[]>(`${api}/pulls?state=${state}&per_page=100`)
  return (
    <section>
      <div className="toolbar">
        <StateFilter />
        <Link to={`${base}/pulls/new`} className="button">
          New pull request
        </Link>
      </div>
      <ErrorBox error={pulls.error} />
      {pulls.isPending ? (
        <Loading />
      ) : pulls.data?.length === 0 ? (
        <Empty>No {state} pull requests.</Empty>
      ) : (
        <ul className="list" aria-label="Pull requests">
          {pulls.data?.map((pull) => (
            <li key={pull.id}>
              <Link to={`${base}/pulls/${pull.number}`} className="title">
                {pull.title}
              </Link>
              {pull.merged_at && <State state="closed" merged />}
              <div className="muted small">
                #{pull.number} · {pull.head.ref} → {pull.base.ref} · opened <When at={pull.created_at} /> by{' '}
                {pull.user.login}
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

export function NewPull() {
  const repo = useRepo()
  const api = useRepoApi()
  const base = useRepoPath()
  const navigate = useNavigate()
  const branches = useGet<Branch[]>(`${api}/branches?per_page=100`)
  const names = branches.data?.map((branch) => branch.name) ?? []
  const [into, setInto] = useState(repo.default_branch)
  const [from, setFrom] = useState('')
  const [title, setTitle] = useState('')
  const [body, setBody] = useState('')
  const head = from || names.find((name) => name !== into) || ''
  const create = useChange<Pull>(
    () => ({ method: 'POST', path: `${api}/pulls`, body: { head, base: into, title, body: body || undefined } }),
    [`${api}/pulls`, `${api}/issues`],
    (pull) => navigate(`${base}/pulls/${pull.number}`),
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    create.mutate()
  }
  return (
    <form onSubmit={submit}>
      <h2>New pull request</h2>
      <div className="row">
        <Field label="Base branch">
          <select value={into} onChange={(event) => setInto(event.target.value)}>
            {names.map((name) => (
              <option key={name}>{name}</option>
            ))}
          </select>
        </Field>
        <Field label="Head branch">
          <select value={head} onChange={(event) => setFrom(event.target.value)}>
            {names.map((name) => (
              <option key={name}>{name}</option>
            ))}
          </select>
        </Field>
      </div>
      <Field label="Title">
        <input value={title} onChange={(event) => setTitle(event.target.value)} required />
      </Field>
      <Field label="Description">
        <textarea rows={8} value={body} onChange={(event) => setBody(event.target.value)} />
      </Field>
      <ErrorBox error={create.error} />
      <button type="submit" disabled={create.isPending || !head}>
        Create pull request
      </button>
    </form>
  )
}

export function PullPage() {
  const api = useRepoApi()
  const { number } = useParams()
  // Mergeability is computed on demand: ask again until it's known.
  const pull = useGet<Pull>(`${api}/pulls/${number}`, {
    refetchInterval: (data) => (data && data.state === 'open' && data.mergeable === null ? 2000 : false),
  })
  const invalidates = [`${api}/pulls`, `${api}/issues`, `${api}/branches`, `${api}/contents`, `${api}/actions`]
  const merge = useChange(
    () => ({ method: 'PUT', path: `${api}/pulls/${number}/merge`, body: { merge_method: 'merge' } }),
    invalidates,
  )
  const setState = useChange<Pull, 'open' | 'closed'>(
    (state) => ({ method: 'PATCH', path: `${api}/pulls/${number}`, body: { state } }),
    invalidates,
  )
  if (pull.error) {
    return <ErrorBox error={pull.error} />
  }
  if (!pull.data) {
    return <Loading />
  }
  const p = pull.data
  return (
    <article>
      <h2>
        {p.title} <span className="muted">#{p.number}</span>
      </h2>
      <div className="toolbar">
        <State state={p.state} merged={p.merged} />
        <span className="muted small">
          {p.user.login} wants to merge <code>{p.head.ref}</code> into <code>{p.base.ref}</code> · opened{' '}
          <When at={p.created_at} />
        </span>
      </div>
      <div className="panel">
        <Text>{p.body}</Text>
      </div>
      <Comments number={p.number} />
      <IssueRuns number={p.number} />
      <div className="panel">
        {p.merged ? (
          <p>Merged {p.merged_at && <When at={p.merged_at} />}.</p>
        ) : p.state === 'open' ? (
          <>
            <p className="small">
              {p.mergeable === null
                ? 'Checking whether it can be merged…'
                : p.mergeable
                  ? 'This branch has no conflicts with the base branch.'
                  : 'This branch has conflicts that must be resolved.'}
            </p>
            <ErrorBox error={merge.error ?? setState.error} />
            <div className="toolbar">
              <button disabled={!p.mergeable || merge.isPending} onClick={() => merge.mutate()}>
                Merge pull request
              </button>
              <button className="secondary" disabled={setState.isPending} onClick={() => setState.mutate('closed')}>
                Close pull request
              </button>
            </div>
          </>
        ) : (
          <>
            <ErrorBox error={setState.error} />
            <button className="secondary" disabled={setState.isPending} onClick={() => setState.mutate('open')}>
              Reopen pull request
            </button>
          </>
        )}
      </div>
    </article>
  )
}
