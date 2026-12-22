import { createContext, useContext } from 'react'

/**
 * What hubstitute tells the UI at startup (UiController): where users log in, and which links are
 * to its own pages.
 */
export interface UiConfig {
  /** The OIDC issuer: the same one hubstitute accepts tokens from. */
  issuer: string
  /** The UI's public OIDC client: authorization code flow with PKCE, no secret. */
  clientId: string
  /** The scopes to ask for. */
  scope: string
  /** hubstitute's external URL: links under it open the UI's pages. */
  externalUrl: string
  /** Whether links to github.com open the UI's pages too, for what hubstitute has. */
  githubComLinks: boolean
}

export const ConfigContext = createContext<UiConfig | null>(null)

export function useConfig(): UiConfig {
  const config = useContext(ConfigContext)
  if (!config) {
    throw new Error('No UI configuration')
  }
  return config
}

export async function loadConfig(): Promise<UiConfig> {
  const response = await fetch(`${import.meta.env.BASE_URL}config.json`, { cache: 'no-cache' })
  if (!response.ok) {
    throw new Error(`Can't load the UI's configuration (HTTP ${response.status})`)
  }
  return (await response.json()) as UiConfig
}
