import { useMemo } from 'react'
import { useAuth } from 'react-oidc-context'

/** An error response of the GitHub API, with GitHub's message and its validation errors. */
export class ApiError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PATCH' | 'PUT' | 'DELETE'
  body?: unknown
  /** Plain text instead of JSON, e.g. for job logs. */
  text?: boolean
}

export type Api = <T = unknown>(path: string, options?: RequestOptions) => Promise<T>

/** Calls hubstitute's GitHub API, as the signed-in user: with their OIDC access token. */
export function useApi(): Api {
  const auth = useAuth()
  const token = auth.user?.access_token
  return useMemo(() => client(token), [token])
}

function client(token: string | undefined): Api {
  return async <T,>(path: string, options: RequestOptions = {}): Promise<T> => {
    const headers: Record<string, string> = {
      Accept: options.text ? 'application/vnd.github.raw' : 'application/vnd.github+json',
      'X-GitHub-Api-Version': '2022-11-28',
    }
    if (token) {
      headers.Authorization = `Bearer ${token}`
    }
    if (options.body !== undefined) {
      headers['Content-Type'] = 'application/json'
    }
    const response = await fetch(path, {
      method: options.method ?? 'GET',
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
    })
    if (!response.ok) {
      throw new ApiError(response.status, await errorMessage(response))
    }
    if (options.text) {
      return (await response.text()) as T
    }
    if (response.status === 204 || response.headers.get('Content-Length') === '0') {
      return undefined as T
    }
    return (await response.json()) as T
  }
}

/** GitHub's `message`, with the details of its `errors` when there are any. */
async function errorMessage(response: Response): Promise<string> {
  try {
    const body = (await response.json()) as {
      message?: string
      errors?: Array<string | { message?: string; field?: string; code?: string }>
    }
    const details = (body.errors ?? []).map((error) =>
      typeof error === 'string'
        ? error
        : (error.message ?? [error.field, error.code].filter(Boolean).join(' ')),
    )
    return [body.message ?? `HTTP ${response.status}`, ...details].join(': ')
  } catch {
    return `HTTP ${response.status}`
  }
}

/** A path segment, as GitHub's URLs take it. */
export const seg = encodeURIComponent

/** A repository path, e.g. for contents: slashes stay, the rest is encoded. */
export const filePath = (path: string) => path.split('/').map(encodeURIComponent).join('/')
