import { useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { seg } from '../api'
import { useChange, useGet } from '../hooks'
import { Empty, ErrorBox, Field, Loading, When } from '../components'
import type { Branch, Job, Run, Workflow } from '../types'
import { useRepo, useRepoApi, useRepoPath } from './Repo'

/** Runs that aren't done yet get refreshed. */
const POLL = 3000

function Status({ status, conclusion }: { status: string; conclusion: string | null }) {
  const shown = status === 'completed' ? (conclusion ?? 'completed') : status
  return <span className={`state run-${shown}`}>{shown.replace(/_/g, ' ')}</span>
}

export function Runs() {
  const api = useRepoApi()
  const base = useRepoPath()
  const runs = useGet<{ total_count: number; workflow_runs: Run[] }>(`${api}/actions/runs?per_page=50`, {
    refetchInterval: (data) => (data?.workflow_runs.some((run) => run.status !== 'completed') ? POLL : false),
  })
  return (
    <section>
      <Dispatch />
      <h2>Workflow runs</h2>
      <ErrorBox error={runs.error} />
      {runs.isPending ? (
        <Loading />
      ) : runs.data?.workflow_runs.length === 0 ? (
        <Empty>No workflow runs yet.</Empty>
      ) : (
        <ul className="list" aria-label="Workflow runs">
          {runs.data?.workflow_runs.map((run) => (
            <li key={run.id}>
              <Status status={run.status} conclusion={run.conclusion} />{' '}
              <Link to={`${base}/actions/runs/${run.id}`} className="title">
                {run.display_title}
              </Link>
              <div className="muted small">
                {run.name} #{run.run_number} · {run.event} on {run.head_branch} · <When at={run.created_at} /> by{' '}
                {run.actor.login}
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

/** Starts a run of a workflow with a `workflow_dispatch` trigger. */
function Dispatch() {
  const repo = useRepo()
  const api = useRepoApi()
  const workflows = useGet<{ workflows: Workflow[] }>(`${api}/actions/workflows?per_page=100`)
  const branches = useGet<Branch[]>(`${api}/branches?per_page=100`)
  const [workflow, setWorkflow] = useState('')
  const [ref, setRef] = useState(repo.default_branch)
  const [started, setStarted] = useState(false)
  const chosen = workflow || String(workflows.data?.workflows[0]?.id ?? '')
  const dispatch = useChange(
    () => ({ method: 'POST', path: `${api}/actions/workflows/${seg(chosen)}/dispatches`, body: { ref } }),
    [`${api}/actions`],
    () => setStarted(true),
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    setStarted(false)
    dispatch.mutate()
  }
  if (!workflows.data || workflows.data.workflows.length === 0) {
    return null
  }
  return (
    <form onSubmit={submit} className="panel">
      <h2>Run a workflow</h2>
      <div className="row">
        <Field label="Workflow">
          <select value={chosen} onChange={(event) => setWorkflow(event.target.value)}>
            {workflows.data.workflows.map((w) => (
              <option key={w.id} value={w.id}>
                {w.name} ({w.path})
              </option>
            ))}
          </select>
        </Field>
        <Field label="Branch">
          <select value={ref} onChange={(event) => setRef(event.target.value)}>
            {(branches.data ?? []).map((branch) => (
              <option key={branch.name}>{branch.name}</option>
            ))}
          </select>
        </Field>
      </div>
      <ErrorBox error={dispatch.error} />
      {started && <p role="status">The run was started.</p>}
      <button type="submit" disabled={dispatch.isPending}>
        Run workflow
      </button>
    </form>
  )
}

export function RunPage() {
  const api = useRepoApi()
  const { id } = useParams()
  const running = (status: string | undefined) => (status && status !== 'completed' ? POLL : false)
  const run = useGet<Run>(`${api}/actions/runs/${id}`, { refetchInterval: (data) => running(data?.status) })
  const jobs = useGet<{ jobs: Job[] }>(`${api}/actions/runs/${id}/jobs`, {
    refetchInterval: () => running(run.data?.status),
  })
  const cancel = useChange(() => ({ method: 'POST', path: `${api}/actions/runs/${id}/cancel`, body: {} }), [
    `${api}/actions`,
  ])
  if (run.error) {
    return <ErrorBox error={run.error} />
  }
  if (!run.data) {
    return <Loading />
  }
  const r = run.data
  return (
    <article>
      <h2>
        {r.display_title} <span className="muted">{r.name} #{r.run_number}</span>
      </h2>
      <div className="toolbar">
        <Status status={r.status} conclusion={r.conclusion} />
        <span className="muted small">
          {r.event} on {r.head_branch} at <code>{r.head_sha.slice(0, 7)}</code> · <When at={r.created_at} /> by{' '}
          {r.actor.login}
        </span>
        {r.status !== 'completed' && (
          <button className="secondary" disabled={cancel.isPending} onClick={() => cancel.mutate()}>
            Cancel run
          </button>
        )}
      </div>
      <ErrorBox error={cancel.error ?? jobs.error} />
      {jobs.data?.jobs.length === 0 && <Empty>No jobs yet.</Empty>}
      {jobs.data?.jobs.map((job) => <JobPanel key={job.id} job={job} />)}
    </article>
  )
}

function JobPanel({ job }: { job: Job }) {
  const api = useRepoApi()
  const [showLog, setShowLog] = useState(false)
  const log = useGet<string>(showLog ? `${api}/actions/jobs/${job.id}/logs` : null, { text: true })
  return (
    <section className="panel" aria-label={`Job ${job.name}`}>
      <div className="toolbar">
        <Status status={job.status} conclusion={job.conclusion} />
        <strong>{job.name}</strong>
        <button className="link" onClick={() => setShowLog(!showLog)}>
          {showLog ? 'Hide log' : 'Show log'}
        </button>
      </div>
      {job.steps && job.steps.length > 0 && (
        <ol className="steps">
          {job.steps.map((step) => (
            <li key={step.number}>
              <Status status={step.status} conclusion={step.conclusion} /> {step.name}
            </li>
          ))}
        </ol>
      )}
      {showLog && (log.error ? <ErrorBox error={log.error} /> : log.isPending ? <Loading /> : <pre className="log">{log.data}</pre>)}
    </section>
  )
}
