# hubstitute

A clean-room, self-hostable emulator of the GitHub REST API. It keeps real state (users,
organisations, repositories with real git storage, issues, pull requests, workflow runs) and
survives restarts. Point a GitHub client at it, and test or develop without github.com.

> **Status:** early development. Phase 7 is done: users come from an OIDC provider, site admins
> create users, organisations and tokens over GitHub Enterprise Server's admin endpoints, and
> GitHub clients work with those tokens for users, organisation memberships and repositories.
> Repositories are real git repositories: clone and push over HTTP, or change them through the
> Contents and Git Data APIs, and compare branches. Repositories have issues, issue comments and
> pull requests, which merge by merge commit, squash or rebase. Workflows are dispatched and
> really run with [act](https://github.com/nektos/act), with their actions resolved from
> hubstitute's own git server; their runs, jobs and logs are seen through the Actions API.
> See [DESIGN.md](DESIGN.md) for the design and the implementation phases.

## Why

- **Integration tests.** A stateless HTTP stub can't tell you that your code created a branch
  and then read the wrong tree. hubstitute can, because it really stores the objects. Tests
  control workflow run outcomes, rate limits and failures through an admin API, so even failure
  paths are deterministic.
- **Local development environments.** Run a multi-repository stack, whose services and pipelines
  open pull requests, dispatch workflows and wait for runs, entirely on your laptop (e.g. kind or
  k3d). hubstitute plays GitHub and can actually run selected workflows with
  [act](https://github.com/nektos/act).

## Planned features (v1)

- GitHub REST API wire compatibility for repositories, contents, the Git Data API, compare,
  issues, pull requests and GitHub Actions (workflows, dispatches, runs, jobs, logs).
- Git clone and push over smart HTTP, backed by JGit.
- Durable storage: PostgreSQL plus bare git repositories on disk.
- Identity from any OIDC provider (Keycloak, Dex, mock-oauth2-server, …), with PAT-like tokens
  for GitHub clients.
- Two workflow executors: a mock executor whose outcomes tests control, and an act-based executor
  that really runs workflows.
- A Docker image and a Helm chart. Later, a JUnit 5 extension.

## Building

You need Java 27, Maven 3.9 and a container runtime for Testcontainers (Docker, or Podman with
`DOCKER_HOST` pointing at its socket).

```bash
mvn verify                       # build, all tests, formatting check, coverage gate
mvn spotless:apply               # fix formatting
docker build -t hubstitute hubstitute-server   # after mvn package
docker run -p 8080:8080 hubstitute
curl localhost:8080/_hubstitute/health
```

The coverage report ends up in `hubstitute-coverage/target/site/jacoco/`.

## Running locally

`compose.yaml` starts hubstitute with PostgreSQL and [Keycloak](https://www.keycloak.org/) as
the OIDC provider, with a demo realm (`deploy/keycloak/hubstitute-realm.json`): the users
`alice`, `bob` and `admin` (a site admin), each with their name as the password.

```bash
mvn package -DskipTests
docker compose up --build        # or: podman compose up --build
```

Then open the web UI at <http://localhost:8080/_hubstitute/ui/> and log in. It covers
repositories (browsing and editing files), issues, pull requests, Actions runs, organisations
and tokens.

Scripts get tokens from Keycloak with the password grant:

```bash
token() {
  curl -s localhost:8081/realms/hubstitute/protocol/openid-connect/token -d grant_type=password \
    -d client_id=hubstitute-cli -d username="$1" -d password="$1" | jq -r .access_token
}
TOKEN=$(token alice)
curl -H "Authorization: Bearer $TOKEN" localhost:8080/user
```

GitHub clients are usually configured with a personal access token (the UI's Tokens page makes
them too). As a site admin, create an organisation, a user for your system under test, and a
token for that user:

```bash
ADMIN=$(token admin)
curl -H "Authorization: Bearer $ADMIN" localhost:8080/admin/users -d '{"login": "ci-bot"}'
curl -H "Authorization: Bearer $ADMIN" localhost:8080/admin/organizations \
     -d '{"login": "octo-org", "admin": "ci-bot"}'
PAT=$(curl -s -H "Authorization: Bearer $ADMIN" localhost:8080/admin/users/ci-bot/authorizations \
        -d '{"scopes": ["repo"]}' | jq -r .token)
curl -H "Authorization: token $PAT" localhost:8080/orgs/octo-org
```

Repositories are real git repositories. Create one, then push to it with the token as the
password:

```bash
curl -H "Authorization: token $PAT" localhost:8080/orgs/octo-org/repos -d '{"name": "example-repo"}'
git push http://x-access-token:$PAT@localhost:8080/octo-org/example-repo.git main
```

The Contents API commits too, and both ways see the same repository:

```bash
curl -X PUT -H "Authorization: token $PAT" localhost:8080/repos/octo-org/example-repo/contents/hello.txt \
  -d "{\"message\": \"Say hello\", \"content\": \"$(printf 'Hello\n' | base64)\"}"
git pull http://x-access-token:$PAT@localhost:8080/octo-org/example-repo.git main
```

Issues and their comments work as on GitHub:

```bash
curl -H "Authorization: token $PAT" localhost:8080/repos/octo-org/example-repo/issues -d '{"title": "Found a bug"}'
curl -H "Authorization: token $PAT" localhost:8080/repos/octo-org/example-repo/issues/1/comments -d '{"body": "Me too"}'
curl -X PATCH -H "Authorization: token $PAT" localhost:8080/repos/octo-org/example-repo/issues/1 -d '{"state": "closed"}'
```

hubstitute is configured with Spring Boot properties or environment variables:

| Property | Default | |
|---|---|---|
| `spring.datasource.url`, `.username`, `.password` | | PostgreSQL connection |
| `hubstitute.external-url` | `http://localhost:8080` | Base of every URL in responses |
| `hubstitute.data-dir` | `data` (`/var/lib/hubstitute` in the image) | Where the git repositories live |
| `hubstitute.auth.issuer-uri` | (required) | OIDC issuer |
| `hubstitute.auth.jwk-set-uri` | from the issuer's discovery document | Where to fetch signing keys |
| `hubstitute.auth.login-claim` | `preferred_username` | Claim holding the GitHub login |
| `hubstitute.auth.admin-claim` | `realm_access.roles` | Claim (dotted path) holding roles |
| `hubstitute.auth.admin-role` | `hubstitute-admin` | Role that makes a site admin |
| `hubstitute.ui.client-id` | `hubstitute-ui` | The web UI's public OIDC client (code flow with PKCE) |
| `hubstitute.ui.issuer-uri` | `hubstitute.auth.issuer-uri` | Where the web UI's users log in |
| `hubstitute.ui.scope` | `openid profile email` | Scopes the web UI asks for |

In the Docker image, `HUBSTITUTE_EXECUTOR=act` runs workflows with the bundled act; by default
(`none`) runs stay queued. act starts the jobs through the container runtime at
`hubstitute.executor.act.docker-host`.

## Running on Kubernetes

`deploy/helm/hubstitute` is a Helm chart: hubstitute, PostgreSQL, optionally a development OIDC
provider, and executor-act with a Docker-in-Docker sidecar. `deploy/kind/quickstart.sh` brings it
up on a local kind cluster and runs a workflow that calls a service in another namespace. See
[deploy/kind/README.md](deploy/kind/README.md).

## Compatibility and clean-room policy

hubstitute is built only from GitHub's public documentation, GitHub's MIT-licensed
[OpenAPI description](https://github.com/github/rest-api-description), and behaviour observed
against the real API. See [DESIGN.md §2](DESIGN.md#2-clean-room-policy).

hubstitute isn't affiliated with or endorsed by GitHub. GitHub is a trademark of GitHub, Inc.

## Licence

Not decided yet.
