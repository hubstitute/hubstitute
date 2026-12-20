import { useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { seg } from '../api'
import { useChange, useGet } from '../hooks'
import { Empty, ErrorBox, Field, Loading, When } from '../components'
import type { Branch, Job, Run, Workflow } from '../types'
import { useRepo, useRepoApi, useRepoPath } from './Repo'

/** Runs that aren't done yet get refreshed. */
const POLL = 3000

/** How often an issue's runs are looked for while none is running. */
const IDLE_POLL = 15000

function Status({ status, conclusion }: { status: string; conclusion: string | null }) {
  const shown = status === 'completed' ? (conclusion ?? 'completed') : status
  return <span className={`state run-${shown}`}>{shown.replace(/_/g, ' ')}</span>
}

type RunsPage = { total_count: number; workflow_runs: Run[] }

/**
 * A list of runs from `path`, refreshed while any of them hasn't completed (and every `idle`
 * milliseconds otherwise, if given).
 */
function RunList({ path, empty, idle }: { path: string; empty: string; idle?: number }) {
  const base = useRepoPath()
  const runs = useGet<RunsPage>(path, {
    refetchInterval: (data) => (data?.workflow_runs.some((run) => run.status !== 'completed') ? POLL : (idle ?? false)),
  })
  return (
    <>
      <ErrorBox error={runs.error} />
      {runs.isPending ? (
        <Loading />
      ) : runs.data?.workflow_runs.length === 0 ? (
        <Empty>{empty}</Empty>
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
    </>
  )
}

export function Runs() {
  const api = useRepoApi()
  return (
    <section>
      <Dispatch />
      <h2>Workflow runs</h2>
      <RunList path={`${api}/actions/runs?per_page=50`} empty="No workflow runs yet." />
    </section>
  )
}

/**
 * The runs an issue's or pull request's events triggered. GitHub's API can't tell, so this is
 * hubstitute's own endpoint (DESIGN.md §9).
 */
export function IssueRuns({ number }: { number: number }) {
  const api = useRepoApi()
  return (
    <section>
      <h3>Workflow runs</h3>
      {/* A comment or an edit can start runs at any time: look now and then. */}
      <RunList path={`/_hubstitute/ui/api${api}/issues/${number}/runs?per_page=100`} empty="No workflow runs." idle={IDLE_POLL} />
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
  // An earlier attempt to look at; the latest by default.
  const [chosen, setChosen] = useState<number | null>(null)
  const running = (status: string | undefined) => (status && status !== 'completed' ? POLL : false)
  const latest = useGet<Run>(`${api}/actions/runs/${id}`, { refetchInterval: (data) => running(data?.status) })
  const attempt = chosen !== null && latest.data && chosen < latest.data.run_attempt ? chosen : null
  const earlier = useGet<Run>(attempt === null ? null : `${api}/actions/runs/${id}/attempts/${attempt}`)
  const jobsPath = attempt === null ? `${api}/actions/runs/${id}/jobs` : `${api}/actions/runs/${id}/attempts/${attempt}/jobs`
  const jobs = useGet<{ jobs: Job[] }>(jobsPath, {
    refetchInterval: () => (attempt === null ? running(latest.data?.status) : false),
  })
  const cancel = useChange(() => ({ method: 'POST', path: `${api}/actions/runs/${id}/cancel`, body: {} }), [
    `${api}/actions`,
  ])
  const rerun = useChange(
    () => ({ method: 'POST', path: `${api}/actions/runs/${id}/rerun`, body: {} }),
    [`${api}/actions`],
    () => setChosen(null),
  )
  if (latest.error) {
    return <ErrorBox error={latest.error} />
  }
  const r = attempt === null ? latest.data : earlier.data
  if (!latest.data || !r) {
    return <Loading />
  }
  const attempts = Array.from({ length: latest.data.run_attempt }, (_, i) => i + 1)
  return (
    <article>
      <h2>
        {r.display_title} <span className="muted">{r.name} #{r.run_number}</span>
      </h2>
      <div className="toolbar">
        <Status status={r.status} conclusion={r.conclusion} />
        <span className="muted small">
          Attempt #{r.run_attempt} · {r.event} on {r.head_branch} at <code>{r.head_sha.slice(0, 7)}</code> ·{' '}
          <When at={r.created_at} /> by {r.triggering_actor?.login ?? r.actor.login}
        </span>
        {attempts.length > 1 && (
          <Field label="Attempt">
            <select value={r.run_attempt} onChange={(event) => setChosen(Number(event.target.value))}>
              {attempts.map((n) => (
                <option key={n} value={n}>
                  {n}
                </option>
              ))}
            </select>
          </Field>
        )}
        {attempt === null && r.status !== 'completed' && (
          <button className="secondary" disabled={cancel.isPending} onClick={() => cancel.mutate()}>
            Cancel run
          </button>
        )}
        {attempt === null && r.status === 'completed' && (
          <button className="secondary" disabled={rerun.isPending} onClick={() => rerun.mutate()}>
            Re-run all jobs
          </button>
        )}
      </div>
      <ErrorBox error={cancel.error ?? rerun.error ?? earlier.error ?? jobs.error} />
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
