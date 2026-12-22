import './styles.css'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { UserManager, WebStorageStateStore } from 'oidc-client-ts'
import { App } from './App'
import { ConfigContext, loadConfig } from './config'

const root = createRoot(document.getElementById('root')!)
const home = `${window.location.origin}${import.meta.env.BASE_URL}`

loadConfig()
  .then((config) => {
    const userManager = new UserManager({
      authority: config.issuer,
      client_id: config.clientId,
      scope: config.scope,
      // Back to the UI's root, which finishes the login and goes on to where the user was.
      redirect_uri: home,
      post_logout_redirect_uri: home,
      // The code flow, with PKCE (oidc-client-ts always uses S256).
      response_type: 'code',
      userStore: new WebStorageStateStore({ store: window.sessionStorage }),
      automaticSilentRenew: true,
    })
    root.render(
      <StrictMode>
        <ConfigContext.Provider value={config}>
          <App userManager={userManager} />
        </ConfigContext.Provider>
      </StrictMode>,
    )
  })
  .catch((error: unknown) =>
    root.render(
      <div className="page">
        <p role="alert" className="error">
          {error instanceof Error ? error.message : String(error)}
        </p>
      </div>,
    ),
  )
