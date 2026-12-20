// The parts of GitHub's representations the UI shows.

export interface User {
  id: number
  login: string
  name?: string | null
  site_admin: boolean
  type?: string
}

export interface Org {
  id: number
  login: string
  description?: string | null
}

export interface Repo {
  id: number
  name: string
  full_name: string
  owner: User
  private: boolean
  description: string | null
  default_branch: string
  clone_url: string
  updated_at: string
  permissions?: { admin: boolean; push: boolean; pull: boolean }
}

export interface Branch {
  name: string
  commit: { sha: string }
}

export interface Content {
  type: 'file' | 'dir' | 'symlink' | 'submodule'
  name: string
  path: string
  sha: string
  size: number
  content?: string
  encoding?: string
}

export interface Label {
  id: number
  name: string
  color: string
}

export interface Issue {
  id: number
  number: number
  title: string
  body: string | null
  state: 'open' | 'closed'
  user: User
  labels: Label[]
  comments: number
  created_at: string
  updated_at: string
  closed_at: string | null
  pull_request?: unknown
}

export interface Comment {
  id: number
  body: string
  user: User
  created_at: string
}

export interface Pull {
  id: number
  number: number
  title: string
  body: string | null
  state: 'open' | 'closed'
  user: User
  merged: boolean
  mergeable: boolean | null
  merged_at: string | null
  head: { ref: string; sha: string }
  base: { ref: string; sha: string }
  created_at: string
}

export interface Workflow {
  id: number
  name: string
  path: string
  state: string
}

export interface Run {
  id: number
  name: string
  display_title: string
  run_number: number
  event: string
  status: string
  conclusion: string | null
  head_branch: string
  head_sha: string
  created_at: string
  actor: User
  /** Who started the latest attempt: the actor, or who re-ran it. */
  triggering_actor?: User
  run_attempt: number
  path: string
}

export interface Job {
  id: number
  name: string
  status: string
  conclusion: string | null
  steps?: Array<{ name: string; number: number; status: string; conclusion: string | null }>
}

export interface Token {
  token: string
  note: string | null
  scopes: string[]
}
