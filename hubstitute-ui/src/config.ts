/** What hubstitute tells the UI at startup (UiController): where users log in. */
export interface UiConfig {
  /** The OIDC issuer: the same one hubstitute accepts tokens from. */
  issuer: string
  /** The UI's public OIDC client: authorization code flow with PKCE, no secret. */
  clientId: string
  /** The scopes to ask for. */
  scope: string
}

export async function loadConfig(): Promise<UiConfig> {
  const response = await fetch(`${import.meta.env.BASE_URL}config.json`, { cache: 'no-cache' })
  if (!response.ok) {
    throw new Error(`Can't load the UI's configuration (HTTP ${response.status})`)
  }
  return (await response.json()) as UiConfig
}
