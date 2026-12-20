import { useEffect, useState } from 'react'
import type { UserManager } from 'oidc-client-ts'
import { AuthProvider, hasAuthParams, useAuth } from 'react-oidc-context'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { BrowserRouter, Link, NavLink, Route, Routes } from 'react-router'
import { useGet } from './hooks'
import { ErrorBox, Loading } from './components'
import type { User } from './types'
import { Home } from './pages/Home'
import { NewRepo } from './pages/NewRepo'
import { Orgs, OrgPage } from './pages/Orgs'
import { Tokens } from './pages/Tokens'
import { RepoRoutes } from './pages/Repo'

const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false } },
})

interface ReturnState {
  returnTo?: string
}

export function App({ userManager }: { userManager: UserManager }) {
  return (
    <AuthProvider
      userManager={userManager}
      onSigninCallback={(user) => {
        // Away with ?code=…&state=…: back to where the user was before logging in.
        const state = user?.state as ReturnState | undefined
        window.history.replaceState({}, '', state?.returnTo ?? import.meta.env.BASE_URL)
      }}
    >
      <QueryClientProvider client={queryClient}>
        <SignedIn />
      </QueryClientProvider>
    </AuthProvider>
  )
}

/** Everything needs a signed-in user: hubstitute's API knows them by their OIDC token. */
function SignedIn() {
  const auth = useAuth()
  const [redirecting, setRedirecting] = useState(false)

  useEffect(() => {
    if (!hasAuthParams() && !auth.isAuthenticated && !auth.activeNavigator && !auth.isLoading && !auth.error && !redirecting) {
      setRedirecting(true)
      const returnTo = window.location.pathname + window.location.search
      void auth.signinRedirect({ state: { returnTo } satisfies ReturnState })
    }
  }, [auth, redirecting])

  if (auth.error) {
    return (
      <div className="page">
        <ErrorBox error={auth.error} />
        <button onClick={() => void auth.signinRedirect()}>Log in again</button>
      </div>
    )
  }
  if (!auth.isAuthenticated) {
    return <Loading what="Logging in" />
  }
  return (
    <BrowserRouter basename={import.meta.env.BASE_URL.replace(/\/$/, '')}>
      <Layout />
    </BrowserRouter>
  )
}

function Layout() {
  const auth = useAuth()
  const me = useGet<User>('/user')
  return (
    <>
      <header className="topbar">
        <Link to="/" className="brand">
          hubstitute
        </Link>
        <nav>
          <NavLink to="/" end>
            Repositories
          </NavLink>
          <NavLink to="/orgs">Organizations</NavLink>
          <NavLink to="/tokens">Tokens</NavLink>
        </nav>
        <div className="me">
          {me.data && (
            <span data-testid="user-login">
              {me.data.login}
              {me.data.site_admin && <span className="badge">admin</span>}
            </span>
          )}
          <button
            className="link"
            onClick={() => {
              queryClient.clear()
              void auth.signoutRedirect()
            }}
          >
            Log out
          </button>
        </div>
      </header>
      <main className="page">
        {me.error ? (
          <ErrorBox error={me.error} />
        ) : !me.data ? (
          <Loading />
        ) : (
          <Routes>
            <Route path="/" element={<Home me={me.data} />} />
            <Route path="/new" element={<NewRepo me={me.data} />} />
            <Route path="/orgs" element={<Orgs me={me.data} />} />
            <Route path="/orgs/:org" element={<OrgPage />} />
            <Route path="/tokens" element={<Tokens />} />
            <Route path="/repos/:owner/:repo/*" element={<RepoRoutes />} />
            <Route path="*" element={<p>There's nothing here.</p>} />
          </Routes>
        )}
      </main>
    </>
  )
}
