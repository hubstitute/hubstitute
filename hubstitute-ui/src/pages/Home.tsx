import { Link } from 'react-router'
import { useGet } from '../hooks'
import { Empty, ErrorBox, Loading, When } from '../components'
import type { Repo, User } from '../types'

/** The repositories the user can see: their own, and those of their organizations. */
export function Home({ me }: { me: User }) {
  const repos = useGet<Repo[]>('/user/repos?per_page=100&sort=updated')
  return (
    <section>
      <div className="heading">
        <h1>Repositories</h1>
        <Link to="/new" className="button">
          New repository
        </Link>
      </div>
      <ErrorBox error={repos.error} />
      {repos.isPending ? (
        <Loading />
      ) : repos.data && repos.data.length === 0 ? (
        <Empty>{me.login} has no repositories yet.</Empty>
      ) : (
        <RepoList repos={repos.data ?? []} />
      )}
    </section>
  )
}

export function RepoList({ repos }: { repos: Repo[] }) {
  return (
    <ul className="list" aria-label="Repositories">
      {repos.map((repo) => (
        <li key={repo.id}>
          <Link to={`/repos/${repo.full_name}`} className="title">
            {repo.full_name}
          </Link>
          {repo.private && <span className="badge">private</span>}
          <div className="muted small">
            {repo.description ? `${repo.description} · ` : ''}updated <When at={repo.updated_at} />
          </div>
        </li>
      ))}
    </ul>
  )
}
