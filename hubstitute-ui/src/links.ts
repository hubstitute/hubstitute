import type { UiConfig } from './config'

/**
 * Where a link in Markdown goes in the UI: the page (a router path), and, for a link to github.com,
 * the API path that must exist on hubstitute first (the repository or the organisation).
 */
export interface UiLink {
  to: string
  check: string | null
}

const GITHUB_COM = ['github.com', 'www.github.com']

/**
 * The UI's page for a link to hubstitute (under its external URL) or to github.com, by GitHub's web
 * paths (and, under the external URL, the API's), or null if the UI has no page for it.
 */
export function uiLink(href: string | undefined, config: Pick<UiConfig, 'externalUrl' | 'githubComLinks'>): UiLink | null {
  if (!href) {
    return null
  }
  let url: URL
  try {
    url = new URL(href)
  } catch {
    return null
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    return null
  }
  const external = externalPath(url, config.externalUrl)
  if (external !== null) {
    const page = pageFor(segments(external), true)
    return page && { to: page.to, check: page.org ? `/orgs/${page.org}` : null }
  }
  if (config.githubComLinks && GITHUB_COM.includes(url.hostname.toLowerCase())) {
    const page = pageFor(segments(url.pathname), false)
    return page && { to: page.to, check: page.org ? `/orgs/${page.org}` : `/repos/${page.repo}` }
  }
  return null
}

/** The link's path under the external URL, or null if it isn't under it. */
function externalPath(url: URL, externalUrl: string): string | null {
  let base: URL
  try {
    base = new URL(externalUrl)
  } catch {
    return null
  }
  if (url.origin !== base.origin) {
    return null
  }
  const prefix = base.pathname.replace(/\/+$/, '')
  if (url.pathname !== prefix && !url.pathname.startsWith(prefix + '/')) {
    return null
  }
  return url.pathname.substring(prefix.length)
}

function segments(path: string): string[] {
  return path.split('/').filter((segment) => segment !== '')
}

interface Page {
  to: string
  /** The repository (owner/name) the page is of, if any. */
  repo?: string
  /** The organisation the page is of, if it's an organisation's. */
  org?: string
}

function pageFor(path: string[], api: boolean): Page | null {
  if (path.length === 0 || path[0].startsWith('_')) {
    return null
  }
  if (path[0] === 'orgs') {
    return path.length === 2 ? { to: `/orgs/${path[1]}`, org: path[1] } : null
  }
  if (path[0] === 'repos') {
    return api && path.length >= 3 ? apiRepoPage(path[1], path[2], path.slice(3)) : null
  }
  if (path.length === 1) {
    // A user or an organisation: the UI has pages for organisations only.
    return { to: `/orgs/${path[0]}`, org: path[0] }
  }
  return webRepoPage(path[0], path[1].replace(/\.git$/, ''), path.slice(2))
}

/** GitHub's web pages of a repository. */
function webRepoPage(owner: string, name: string, rest: string[]): Page | null {
  const base = `/repos/${owner}/${name}`
  const page = (to: string): Page => ({ to: base + to, repo: `${owner}/${name}` })
  const [section, id] = rest
  const number = id !== undefined && /^\d+$/.test(id)
  if (rest.length === 0) {
    return page('')
  }
  if (section === 'issues') {
    return rest.length === 1 ? page('/issues') : number ? page(`/issues/${id}`) : null
  }
  if (section === 'pulls' && rest.length === 1) {
    return page('/pulls')
  }
  if (section === 'pull' && number) {
    return page(`/pulls/${id}`)
  }
  if (section === 'actions') {
    if (rest.length === 1) {
      return page('/actions')
    }
    return id === 'runs' && /^\d+$/.test(rest[2] ?? '') ? page(`/actions/runs/${rest[2]}`) : null
  }
  if ((section === 'tree' || section === 'blob') && id !== undefined) {
    return page(`/code/${id}/${rest.slice(2).join('/')}`)
  }
  return null
}

/** The API's URLs of a repository's resources, which clients sometimes link instead. */
function apiRepoPage(owner: string, name: string, rest: string[]): Page | null {
  const base = `/repos/${owner}/${name}`
  const page = (to: string): Page => ({ to: base + to, repo: `${owner}/${name}` })
  const [section, id] = rest
  const number = id !== undefined && /^\d+$/.test(id)
  if (rest.length === 0) {
    return page('')
  }
  if (section === 'issues' || section === 'pulls') {
    return rest.length === 1 ? page(`/${section}`) : number ? page(`/${section}/${id}`) : null
  }
  if (section === 'actions' && id === 'runs' && /^\d+$/.test(rest[2] ?? '')) {
    return page(`/actions/runs/${rest[2]}`)
  }
  return null
}
