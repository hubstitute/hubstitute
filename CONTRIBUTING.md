# Contributing

[DESIGN.md](DESIGN.md) is the source of truth: read the part you're changing first, and update it
in the same change if the change contradicts it. Code doesn't refer to it, as it changes often.
What's next is in [ROADMAP.md](ROADMAP.md).

## Rules

- **Clean room** (DESIGN.md): only GitHub's public docs, the
  vendored MIT-licensed OpenAPI description, and behaviour observed against the real API. Never
  copy code, schemas or fixtures from other GitHub emulators, mock servers or reimplementations
  (Gitea and Forgejo included). Where behaviour is unknown, pick the simplest reasonable one and
  document it in the test that covers it.
- **Generic examples:** `octo-org`, `example-repo`, `alice`; no real companies or projects.
- **Integration tests only, no mocks** (Mockito, WireMock and the like are banned by the
  enforcer), no test-only seams in production code, no sleeping (use Awaitility). Tests start the
  real application and talk to it over HTTP and git with real clients. Every bug fix comes with a
  test that fails without it.
- **New endpoints** start with their `operationId` in `openapi/operations.txt` (or
  `operations-ghes.txt` for GHES-only ones), which drives code generation. Every implemented
  operation must be exercised by a test, and every response is validated against the spec. The
  vendored specs under `openapi/github/` are never edited by hand.
- **SQL stays database-independent**; Liquibase owns the schema.

## Building

Java 27, Maven 3.9 and a container runtime for Testcontainers (Docker, or Podman with
`DOCKER_HOST` pointing at its socket, e.g. `unix:///run/user/1000/podman/podman.sock`).

```bash
mvn spotless:apply               # format (google-java-format); verify checks it
mvn verify                       # build, all tests, formatting, enforcer, coverage gate
mvn test -pl hubstitute-server -am -Dtest=IssuesTest -DskipITs   # a subset: always -DskipITs
docker build -t hubstitute hubstitute-server                     # after mvn package
```

The coverage gate is 95 % of lines and 90 % of branches over all modules; the report is in
`hubstitute-coverage/target/site/jacoco/`. `npm run dev` in `hubstitute-ui` serves the web UI with
hot reloading against a hubstitute on port 8080.

## Running locally

`compose.yaml` runs hubstitute with PostgreSQL and Keycloak, with a demo realm
(`deploy/keycloak/hubstitute-realm.json`): `alice`, `bob` and `admin` (a site admin), each with
their name as the password.

```bash
mvn package -DskipTests
docker compose up --build        # or: podman compose up --build
```

The web UI is at <http://localhost:8080/_hubstitute/ui/>. Scripts get tokens from Keycloak with
the password grant:

```bash
token() {
  curl -s localhost:8081/realms/hubstitute/protocol/openid-connect/token -d grant_type=password \
    -d client_id=hubstitute-cli -d username="$1" -d password="$1" | jq -r .access_token
}
curl -H "Authorization: Bearer $(token alice)" localhost:8080/user
```

GitHub clients usually get a personal access token (the UI's Tokens page makes them too). As a
site admin, create a user for the system under test, an organisation and a token:

```bash
ADMIN=$(token admin)
curl -H "Authorization: Bearer $ADMIN" localhost:8080/admin/users -d '{"login": "ci-bot"}'
curl -H "Authorization: Bearer $ADMIN" localhost:8080/admin/organizations \
     -d '{"login": "octo-org", "admin": "ci-bot"}'
PAT=$(curl -s -H "Authorization: Bearer $ADMIN" localhost:8080/admin/users/ci-bot/authorizations \
        -d '{"scopes": ["repo"]}' | jq -r .token)
```

Repositories are real git repositories, and git and the API see the same one:

```bash
curl -H "Authorization: token $PAT" localhost:8080/orgs/octo-org/repos -d '{"name": "example-repo"}'
git push http://x-access-token:$PAT@localhost:8080/octo-org/example-repo.git main
curl -X PUT -H "Authorization: token $PAT" localhost:8080/repos/octo-org/example-repo/contents/hello.txt \
  -d "{\"message\": \"Say hello\", \"content\": \"$(printf 'Hello\n' | base64)\"}"
curl -H "Authorization: token $PAT" localhost:8080/repos/octo-org/example-repo/issues -d '{"title": "Found a bug"}'
```

## Configuration

Spring Boot properties or environment variables:

| Property | Default | |
|---|---|---|
| `spring.datasource.url`, `.username`, `.password` | | PostgreSQL |
| `hubstitute.external-url` | `http://localhost:8080` | Base of every URL in responses |
| `hubstitute.data-dir` | `data` (`/var/lib/hubstitute` in the image) | Git repositories, assets, caches |
| `hubstitute.auth.issuer-uri` | (required) | OIDC issuer |
| `hubstitute.auth.jwk-set-uri` | the issuer's discovery document | Where signing keys come from |
| `hubstitute.auth.login-claim` | `preferred_username` | Claim holding the GitHub login |
| `hubstitute.auth.admin-claim` | `realm_access.roles` | Claim (dotted path) holding roles |
| `hubstitute.auth.admin-role` | `hubstitute-admin` | Role that makes a site admin |
| `hubstitute.actions.secret-key` | generated into the data directory | AES key (32 bytes, Base64) for secrets at rest |
| `hubstitute.ui.client-id` | `hubstitute-ui` | The web UI's public OIDC client (PKCE) |
| `hubstitute.ui.issuer-uri` | `hubstitute.auth.issuer-uri` | Where the web UI's users log in |
| `hubstitute.ui.scope` | `openid profile email` | Scopes the web UI asks for |
| `hubstitute.ui.github-com-links` | `true` | Open github.com links to known repositories in the UI |

In the Docker image, `HUBSTITUTE_EXECUTOR=act` runs workflows with the bundled act; by default
(`none`) runs stay queued. act's settings (`hubstitute.executor.act.*`: runner images, Docker
host, network, where jobs reach hubstitute, the action fallback) are in DESIGN.md.

## Kubernetes

`deploy/helm/hubstitute` is a Helm chart: hubstitute, PostgreSQL, optionally a development OIDC
provider, and executor-act with a Docker-in-Docker sidecar. `deploy/kind/quickstart.sh` brings it
up on kind and runs a workflow that calls a service in another namespace; see
[deploy/kind/README.md](deploy/kind/README.md).

CI publishes the image (amd64 and arm64) and the chart to quay.io: from `main` as `edge` (the image
also as `sha-<commit>`, the chart as `<version>-edge.<run>`), from a `vX.Y.Z` tag as `X.Y.Z`. The
chart's default image tag is its appVersion.

```bash
helm install hubstitute oci://quay.io/hubstitute/charts/hubstitute --devel -f my-values.yaml  # newest edge
```
