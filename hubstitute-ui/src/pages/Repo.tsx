import { createContext, useContext, useState, type FormEvent } from 'react'
import { Link, NavLink, Route, Routes, useNavigate, useParams } from 'react-router'
import { ApiError, filePath, seg } from '../api'
import { useChange, useGet } from '../hooks'
import { Empty, ErrorBox, Field, Loading } from '../components'
import type { Branch, Content, Repo } from '../types'
import { IssueList, IssuePage, NewIssue } from './Issues'
import { NewPull, PullList, PullPage } from './Pulls'
import { RunPage, Runs } from './Actions'

const RepoContext = createContext<Repo | null>(null)

/** The repository the page is about. */
export function useRepo(): Repo {
  return useContext(RepoContext)!
}

/** The API path of the repository, e.g. {@code /repos/octo-org/example-repo}. */
export function useRepoApi(): string {
  const repo = useRepo()
  return `/repos/${seg(repo.owner.login)}/${seg(repo.name)}`
}

/** The UI path of the repository. */
export function useRepoPath(): string {
  const repo = useRepo()
  return `/repos/${repo.owner.login}/${repo.name}`
}

export function RepoRoutes() {
  const { owner, repo: name } = useParams()
  const repo = useGet<Repo>(`/repos/${seg(owner!)}/${seg(name!)}`)
  if (repo.error) {
    return <ErrorBox error={repo.error} />
  }
  if (!repo.data) {
    return <Loading />
  }
  const base = `/repos/${repo.data.owner.login}/${repo.data.name}`
  return (
    <RepoContext.Provider value={repo.data}>
      <div className="heading">
        <h1>
          <Link to={repo.data.owner.type === 'Organization' ? `/orgs/${repo.data.owner.login}` : '/'}>
            {repo.data.owner.login}
          </Link>{' '}
          / {repo.data.name}
        </h1>
        {repo.data.private && <span className="badge">private</span>}
      </div>
      <nav className="tabs" aria-label="Repository">
        <NavLink to={base} end>
          Code
        </NavLink>
        <NavLink to={`${base}/issues`}>Issues</NavLink>
        <NavLink to={`${base}/pulls`}>Pull requests</NavLink>
        <NavLink to={`${base}/actions`}>Actions</NavLink>
      </nav>
      <Routes>
        <Route index element={<Code />} />
        <Route path="code/:ref/*" element={<Code />} />
        <Route path="new/:ref/*" element={<EditFile editing={false} />} />
        <Route path="edit/:ref/*" element={<EditFile editing />} />
        <Route path="issues" element={<IssueList />} />
        <Route path="issues/new" element={<NewIssue />} />
        <Route path="issues/:number" element={<IssuePage />} />
        <Route path="pulls" element={<PullList />} />
        <Route path="pulls/new" element={<NewPull />} />
        <Route path="pulls/:number" element={<PullPage />} />
        <Route path="actions" element={<Runs />} />
        <Route path="actions/runs/:id" element={<RunPage />} />
      </Routes>
    </RepoContext.Provider>
  )
}

/** Base64 (as the contents API has it, with line breaks) to text. */
export function decode(base64: string): string {
  const binary = atob(base64.replace(/\s/g, ''))
  return new TextDecoder().decode(Uint8Array.from(binary, (c) => c.charCodeAt(0)))
}

function encode(text: string): string {
  let binary = ''
  for (const byte of new TextEncoder().encode(text)) {
    binary += String.fromCharCode(byte)
  }
  return btoa(binary)
}

function contentsPath(api: string, path: string, ref: string) {
  return `${api}/contents/${filePath(path)}?ref=${seg(ref)}`
}

function Code() {
  const repo = useRepo()
  const api = useRepoApi()
  const base = useRepoPath()
  const navigate = useNavigate()
  const params = useParams()
  const ref = params.ref ?? repo.default_branch
  const path = params['*'] ?? ''
  const branches = useGet<Branch[]>(`${api}/branches?per_page=100`)
  const contents = useGet<Content | Content[]>(contentsPath(api, path, ref))
  const empty = contents.error instanceof ApiError && contents.error.status === 404 && path === ''
  const crumbs = path === '' ? [] : path.split('/')
  return (
    <section>
      <div className="toolbar">
        <select
          aria-label="Branch"
          value={ref}
          onChange={(event) => navigate(`${base}/code/${seg(event.target.value)}/${path}`)}
        >
          {(branches.data ?? [{ name: ref, commit: { sha: '' } }]).map((branch) => (
            <option key={branch.name}>{branch.name}</option>
          ))}
        </select>
        <span className="crumbs">
          <Link to={`${base}/code/${seg(ref)}/`}>{repo.name}</Link>
          {crumbs.map((crumb, i) => (
            <span key={i}>
              {' / '}
              <Link to={`${base}/code/${seg(ref)}/${crumbs.slice(0, i + 1).join('/')}`}>{crumb}</Link>
            </span>
          ))}
        </span>
        <input className="clone" readOnly value={repo.clone_url} aria-label="Clone URL" onFocus={(e) => e.target.select()} />
      </div>
      {empty ? (
        <div className="panel">
          <p>This repository is empty. Push to it, or add the first file:</p>
          <Link className="button" to={`${base}/new/${seg(repo.default_branch)}/`}>
            Add a file
          </Link>
        </div>
      ) : contents.error ? (
        <ErrorBox error={contents.error} />
      ) : !contents.data ? (
        <Loading />
      ) : Array.isArray(contents.data) ? (
        <Directory entries={contents.data} refName={ref} path={path} />
      ) : (
        <File file={contents.data} refName={ref} />
      )}
    </section>
  )
}

function Directory({ entries, refName, path }: { entries: Content[]; refName: string; path: string }) {
  const base = useRepoPath()
  const sorted = [...entries].sort(
    (a, b) => Number(b.type === 'dir') - Number(a.type === 'dir') || a.name.localeCompare(b.name),
  )
  return (
    <>
      <div className="toolbar">
        <Link className="button secondary" to={`${base}/new/${seg(refName)}/${path}`}>
          Add a file
        </Link>
      </div>
      {sorted.length === 0 ? (
        <Empty>No files.</Empty>
      ) : (
        <ul className="files" aria-label="Files">
          {sorted.map((entry) => (
            <li key={entry.path}>
              <span className="icon" aria-hidden>
                {entry.type === 'dir' ? '▸' : '·'}
              </span>
              <Link to={`${base}/code/${seg(refName)}/${entry.path}`}>{entry.name}</Link>
            </li>
          ))}
        </ul>
      )}
    </>
  )
}

function File({ file, refName }: { file: Content; refName: string }) {
  const base = useRepoPath()
  return (
    <div className="panel file">
      <div className="toolbar">
        <strong>{file.name}</strong>
        <span className="muted small">{file.size} bytes</span>
        <Link className="button secondary" to={`${base}/edit/${seg(refName)}/${file.path}`}>
          Edit
        </Link>
      </div>
      <pre aria-label="File content">{file.content !== undefined ? decode(file.content) : ''}</pre>
    </div>
  )
}

/** Adds a file (new/…: the path is the directory) or edits one (edit/…), as one commit. */
function EditFile({ editing }: { editing: boolean }) {
  const api = useRepoApi()
  const base = useRepoPath()
  const navigate = useNavigate()
  const params = useParams()
  const ref = params.ref!
  const at = params['*'] ?? ''
  const existing = useGet<Content>(editing ? contentsPath(api, at, ref) : null)
  const [name, setName] = useState(editing ? at : at === '' ? '' : `${at.replace(/\/$/, '')}/`)
  const [text, setText] = useState<string | null>(null)
  const [message, setMessage] = useState('')
  const content = text ?? (existing.data?.content !== undefined ? decode(existing.data.content) : '')
  const save = useChange(
    () => ({
      method: 'PUT',
      path: `${api}/contents/${filePath(name)}`,
      body: {
        message: message || (editing ? `Update ${name}` : `Create ${name}`),
        content: encode(content),
        branch: ref,
        sha: editing ? existing.data?.sha : undefined,
      },
    }),
    [`${api}/contents`, `${api}/branches`, `${api}/actions`],
    () => navigate(`${base}/code/${seg(ref)}/${name}`),
  )
  const submit = (event: FormEvent) => {
    event.preventDefault()
    save.mutate()
  }
  if (editing && existing.isPending) {
    return <Loading />
  }
  return (
    <form onSubmit={submit}>
      <h2>{editing ? `Edit ${at}` : 'Add a file'}</h2>
      <ErrorBox error={existing.error} />
      <Field label="Path">
        <input value={name} onChange={(event) => setName(event.target.value)} readOnly={editing} required />
      </Field>
      <Field label="Content">
        <textarea className="code" rows={16} value={content} onChange={(event) => setText(event.target.value)} />
      </Field>
      <Field label="Commit message">
        <input value={message} onChange={(event) => setMessage(event.target.value)} placeholder={editing ? `Update ${name}` : `Create ${name}`} />
      </Field>
      <p className="muted small">Commits to {ref}.</p>
      <ErrorBox error={save.error} />
      <button type="submit" disabled={save.isPending}>
        Commit
      </button>
    </form>
  )
}
