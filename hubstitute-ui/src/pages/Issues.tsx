import { useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate, useParams, useSearchParams } from 'react-router'
import { useChange, useGet } from '../hooks'
import { Empty, ErrorBox, Field, Loading, State, Text, When } from '../components'
import type { Comment, Issue } from '../types'
import { IssueRuns } from './Actions'
import { useRepoApi, useRepoPath } from './Repo'

/** Open or closed, as the `state` query parameter says. */
export function StateFilter() {
  const [params, setParams] = useSearchParams()
  const state = params.get('state') ?? 'open'
  return (
    <div className="segmented" role="group" aria-label="State">
      {['open', 'closed'].map((value) => (
        <button
          key={value}
          className={state === value ? 'active' : ''}
          aria-pressed={state === value}
          onClick={() => setParams({ state: value })}
        >
          {value[0].toUpperCase() + value.slice(1)}
        </button>
      ))}
    </div>
  )
}

export function IssueList() {
  const api = useRepoApi()
  const base = useRepoPath()
  const [params] = useSearchParams()
  const state = params.get('state') ?? 'open'
  const issues = useGet<Issue[]>(`${api}/issues?state=${state}&per_page=100`)
  // The issues API lists pull requests too.
  const shown = issues.data?.filter((issue) => !issue.pull_request)
  return (
    <section>
      <div className="toolbar">
        <StateFilter />
        <Link to={`${base}/issues/new`} className="button">
          New issue
        </Link>
      </div>
      <ErrorBox error={issues.error} />
      {issues.isPending ? (
        <Loading />
      ) : shown?.length === 0 ? (
        <Empty>No {state} issues.</Empty>
      ) : (
        <ul className="list" aria-label="Issues">
          {shown?.map((issue) => (
            <li key={issue.id}>
              <Link to={`${base}/issues/${issue.number}`} className="title">
                {issue.title}
              </Link>
              <Labels issue={issue} />
              <div className="muted small">
                #{issue.number} opened <When at={issue.created_at} /> by {issue.user.login}
                {issue.comments > 0 && ` · ${issue.comments} comments`}
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

export function Labels({ issue }: { issue: Issue }) {
  return (
    <>
      {issue.labels.map((label) => (
        <span key={label.id} className="label" style={{ borderColor: `#${label.color}` }}>
          {label.name}
        </span>
      ))}
    </>
  )
}

export function NewIssue() {
  const api = useRepoApi()
  const base = useRepoPath()
  const navigate = useNavigate()
  const [title, setTitle] = useState('')
  const [body, setBody] = useState('')
  const create = useChange<Issue>(
    () => ({ method: 'POST', path: `${api}/issues`, body: { title, body: body || undefined } }),
    [`${api}/issues`],
    (issue) => navigate(`${base}/issues/${issue.number}`),
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    create.mutate()
  }
  return (
    <form onSubmit={submit}>
      <h2>New issue</h2>
      <Field label="Title">
        <input value={title} onChange={(event) => setTitle(event.target.value)} required autoFocus />
      </Field>
      <Field label="Description">
        <textarea rows={8} value={body} onChange={(event) => setBody(event.target.value)} />
      </Field>
      <ErrorBox error={create.error} />
      <button type="submit" disabled={create.isPending}>
        Create issue
      </button>
    </form>
  )
}

export function IssuePage() {
  const api = useRepoApi()
  const base = useRepoPath()
  const { number } = useParams()
  const issue = useGet<Issue>(`${api}/issues/${number}`)
  const setState = useChange<Issue, 'open' | 'closed'>(
    (state) => ({ method: 'PATCH', path: `${api}/issues/${number}`, body: { state } }),
    [`${api}/issues`],
  )
  if (issue.error) {
    return <ErrorBox error={issue.error} />
  }
  if (!issue.data) {
    return <Loading />
  }
  if (issue.data.pull_request) {
    return <Navigate to={`${base}/pulls/${number}`} replace />
  }
  const open = issue.data.state === 'open'
  return (
    <article>
      <h2>
        {issue.data.title} <span className="muted">#{issue.data.number}</span>
      </h2>
      <div className="toolbar">
        <State state={issue.data.state} />
        <span className="muted small">
          {issue.data.user.login} opened this <When at={issue.data.created_at} />
        </span>
        <Labels issue={issue.data} />
      </div>
      <div className="panel">
        <Text>{issue.data.body}</Text>
      </div>
      <Comments number={issue.data.number} />
      <IssueRuns number={issue.data.number} />
      <ErrorBox error={setState.error} />
      <button className="secondary" disabled={setState.isPending} onClick={() => setState.mutate(open ? 'closed' : 'open')}>
        {open ? 'Close issue' : 'Reopen issue'}
      </button>
    </article>
  )
}

/** The conversation of an issue or a pull request, and a form to join it. */
export function Comments({ number }: { number: number }) {
  const api = useRepoApi()
  const comments = useGet<Comment[]>(`${api}/issues/${number}/comments?per_page=100`)
  const [body, setBody] = useState('')
  const add = useChange<Comment>(
    () => ({ method: 'POST', path: `${api}/issues/${number}/comments`, body: { body } }),
    [`${api}/issues`, `${api}/pulls`],
    () => setBody(''),
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    add.mutate()
  }
  return (
    <section aria-label="Comments">
      <ErrorBox error={comments.error} />
      {comments.data?.map((comment) => (
        <div key={comment.id} className="panel comment">
          <div className="muted small">
            <strong>{comment.user.login}</strong> commented <When at={comment.created_at} />
          </div>
          <Text>{comment.body}</Text>
        </div>
      ))}
      <form onSubmit={submit}>
        <Field label="Comment">
          <textarea rows={4} value={body} onChange={(event) => setBody(event.target.value)} required />
        </Field>
        <ErrorBox error={add.error} />
        <button type="submit" disabled={add.isPending}>
          Comment
        </button>
      </form>
    </section>
  )
}
