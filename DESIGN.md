# hubstitute: Design Document

Status: **phases 0–7 implemented** (§12). This document records the decisions taken so far, the
reasoning behind them, the open questions, and the implementation phases.

## 1. What hubstitute is

hubstitute is a clean-room, self-hostable emulator of the GitHub REST API, written in Java. It
keeps real state (users, organisations, repositories, git objects, issues, pull requests,
workflow runs), so that software talking to GitHub can be tested and developed against it
without github.com.

It serves two use cases, which drive every decision below:

1. **Integration tests for software that calls GitHub.** A test sets up hubstitute, lets the
   system under test talk to it through its normal GitHub client, and asserts on the resulting
   state. The test fully controls workflow run outcomes, rate limits and failures. This replaces
   hand-written, stateless HTTP stubs, which can't catch bugs like "we created the branch but
   then read the wrong tree".
2. **Local development environments.** A multi-repository stack, whose services and pipelines
   create pull requests, dispatch workflows and wait for their runs, can run entirely on a laptop
   (e.g. on kind or k3d). hubstitute plays the role of GitHub, including actually running
   selected workflows.

### Goals

- Wire compatibility with the GitHub REST API for the supported endpoints: same paths, verbs,
  status codes, headers, JSON shapes and error formats. Existing clients (e.g. `hub4j/github-api`,
  Octokit, `gh`) work against hubstitute when pointed at its base URL.
- Real state with durable persistence: hubstitute survives restarts and can back a long-lived
  local environment.
- Real git: repositories can be cloned from and pushed to over smart HTTP, and the Git Data API
  is backed by the same repositories.
- Deterministic control for tests: workflow run outcomes, timing, rate limits and fault injection
  are all driven through an HTTP admin API.
- Optional real workflow execution with [nektos/act](https://github.com/nektos/act).
- Runs as a Docker container. Running in-process from JUnit is a later goal (see §13).
- A web UI for the people using a local environment: see what's there and change it (§9, "Web
  UI"). It's hubstitute's own, not a copy of GitHub's pages or URLs.

### Non-goals (for now)

- GraphQL API.
- Webhook delivery.
- SSH git transport.
- High availability, or more than one instance on the same data.
- Being a GitHub replacement for humans. hubstitute is a test and development tool.
- Databases other than PostgreSQL (e.g. H2). The SQL stays database-independent, so this can
  come later (§13).

## 2. Clean-room policy

hubstitute must be compatible with GitHub without copying anyone's implementation.

**Allowed sources:**

- GitHub's public REST API documentation (docs.github.com).
- GitHub's OpenAPI description,
  [`github/rest-api-description`](https://github.com/github/rest-api-description). It's MIT
  licensed (© 2020 GitHub), so it may be vendored and used for code generation, as long as its
  licence notice is kept next to the vendored copy.
- Behaviour observed by calling the real GitHub API.
- Open-source *client* libraries, used as test clients (as dependencies, not copied code).

**Not allowed:**

- Copying code, schemas or fixtures from other GitHub emulators, mock servers or reimplementations
  (including Gitea/Forgejo), whatever their licence.
- Any non-public GitHub material.

If a behaviour is undocumented, the spec is silent, and nobody has observed it against real
GitHub, we pick the simplest reasonable behaviour and write it down in the test that covers it.

## 3. Architecture

### Modules

```
hubstitute-core            REST API, domain model, persistence, JGit storage, auth,
                           Executor SPI, admin API (/_hubstitute)
hubstitute-executor-mock   Executor whose run outcomes the test controls via the admin API
hubstitute-executor-act    Executor that really runs workflows with nektos/act
hubstitute-ui              The web UI (React, TypeScript, Vite), built into a jar of static
                           files (§9, "Web UI")
hubstitute-server          Runnable Spring Boot application and Docker image. Also holds the
                           integration test suite (see §10)
hubstitute-junit           (later) JUnit 5 extension: launcher + typed admin API client

Build-only modules, never shipped:
hubstitute-openapi-trimmer Trims the vendored OpenAPI description before code generation (§4)
hubstitute-coverage        Aggregates JaCoCo data of all modules; enforces the coverage gate (§10)
```

Everything is one Maven multi-module build, on Java 27 (always the latest Java release) and
Spring Boot. The root POM's parent is `spring-boot-starter-parent`. Group ID: `eu.vnagy.hubstitute`.

```
 GitHub client (hub4j, Octokit, gh, git)        test / operator
        │  REST + smart HTTP git                   │  /_hubstitute admin API
        ▼                                          ▼
 ┌───────────────────────── hubstitute-core ─────────────────────────┐
 │  Auth (OIDC JWT | hubstitute token)  →  REST controllers           │
 │        │                                                           │
 │  Domain services ── Ebean ──► PostgreSQL                           │
 │        │                       schema owned by Liquibase           │
 │        └── JGit ─────────────► bare repos on a volume              │
 │                                                                    │
 │  Run state machine ◄── Executor SPI (exactly one implementation    │
 │                        on the classpath, found via ServiceLoader)  │
 └───────────────────────────────┬────────────────────────────────────┘
                                 │
              ┌──────────────────┴──────────────────┐
     hubstitute-executor-mock             hubstitute-executor-act
     outcomes from admin API rules        act in a container, job
     and gates                            containers via the Docker socket
```

### Web stack

Spring MVC on virtual threads (not WebFlux). The REST API is request/response with blocking JGit
and JDBC calls underneath, and virtual threads make that cheap.

## 4. REST API

### Fidelity rules

- **Spec as source of truth.** A pinned snapshot of the `api.github.com` OpenAPI description is
  vendored into the repository, with its MIT notice. DTOs are generated from it, but only for the
  operations hubstitute implements: a checked-in list of `operationId`s drives a trimming step
  before code generation. The full spec is about 15 MB and has around 850 paths. Generating all
  of it is pointless.
  - The vendored file is `openapi/github/api.github.com.<version>.json` (the date-versioned
    description of the latest API version), pinned to a commit. `openapi/README.md` records the
    commit and how to update it.
  - The list is `openapi/operations.txt`. Listing an operation that doesn't exist fails the build.
  - The GHES-only endpoints that bootstrapping uses (§5: site-admin users, organisations and
    impersonation tokens, and the OAuth Authorizations API) aren't in `api.github.com`'s
    description. They come from GitHub Enterprise Server's description, vendored from the same
    commit (`openapi/github/ghes-<release>.<version>.json`, the newest release, same API
    version), with their own list, `openapi/operations-ghes.txt`. Both are trimmed separately,
    and the GHES DTOs go into a package of their own (`…github.model.ghes`), so that schemas both
    descriptions define can't clash. Response validation checks each operation against the
    description it comes from.
  - `hubstitute-openapi-trimmer` keeps the listed operations and every component they reference,
    transitively (including discriminator mappings), and drops webhooks and unused tags. The
    result is on `hubstitute-core`'s classpath as `hubstitute/openapi/api.github.com.json`, for
    response validation.
  - openapi-generator's `spring` generator produces models only (no API interfaces), as Java
    records, with Jackson 3, into `eu.vnagy.hubstitute.core.github.model`. A `oneOf` response
    becomes an interface that the member records implement. Records were chosen over
    mutable classes for immutability, at the price of long canonical constructors (a GitHub user
    has around 40 properties). Generated code isn't checked in, and it's excluded from coverage.
  - Controllers return the concrete member records (e.g. `PrivateUser` for `GET /user`), never
    the `oneOf` interface. Where a `oneOf` member is an array (`repos/get-content`'s directory),
    the generator gets that schema mapped to `java.util.List`, so that the interface compiles. GitHub's spec doesn't mark some discriminators as required
    (`user_view_type`), so openapi-generator's `@JsonTypeInfo` on the interface can't be relied
    on; the concrete records serialise every property as the spec describes it.
  - Required but nullable properties are always written (`null`), the others only when set,
    as GitHub does.
- **Response validation in tests.** In the test suite, every response hubstitute returns is
  validated against the spec's schema for that operation and status code. A schema violation
  fails the test. One correction to the description, in the test's copy only: a `oneOf` whose
  alternatives overlap is checked as `anyOf`, because strict `oneOf` would refuse every value
  GitHub sends. These are the ones with `empty-object` (matches every object, e.g. a commit's
  `author`) or `repository-rule-violation-error` (a `basic-error` with an optional `metadata`, e.g.
  the Contents API's `409`) as an alternative. Path parameters marked `x-multi-segment` (a file's
  path, a ref) may span several segments. An `allOf` is checked as the one schema it stands for
  (the validator's `resolveCombinators`): checked part by part, every property of one part would
  count as additional to the others (`issues/update`'s answer). Where an operation's error schema allows only `message`
  and `documentation_url` (`DELETE /repos/{owner}/{repo}`'s `403`), the body has no `status`;
  where it has no body (`git/delete-ref`'s `422`), there is none.
- **Serialisation** uses only the Jackson modules Spring configures
  (`spring.jackson.find-and-add-modules: false`), so responses don't depend on the classpath.
- **Operation coverage.** A test asserts that every implemented `operationId` is exercised by at
  least one test.
- **API version.** hubstitute implements one behaviour: that of the vendored spec's version
  (`2026-03-10`). It accepts every version GitHub publishes a description for (`2022-11-28` and
  `2026-03-10`), because common clients such as `gh` and Octokit pin the older one, and answers
  both with that behaviour. Requests without `X-GitHub-Api-Version` get the latest version. Any
  other version gets `400`, as GitHub's documentation says (the message is ours). The chosen
  version is echoed in `X-GitHub-Api-Version-Selected`. Real GitHub, observed anonymously,
  answers every request with `2022-11-28`; we follow the documentation instead.
- **Common behaviour**, implemented once:
  - `Accept: application/vnd.github+json`.
  - Error bodies `{"message", "documentation_url", "status"}`. As observed on GitHub, `status`
    is a string and `documentation_url` is `https://docs.github.com/rest` for generic errors.
    Unknown paths and unsupported methods get `404 Not Found`.
  - `422 Validation Failed` bodies are `{"message", "errors", "documentation_url"}`, with
    GitHub's documented error codes (`missing_field`, `invalid`, `already_exists`, `custom`).
    The description's `validation-error` allows no other property, so they have no `status`.
  - Request bodies are JSON whatever their `Content-Type` says, as on GitHub (`curl -d` sends a
    form content type). A body that isn't JSON gets `400 Problems parsing JSON`; a value of the
    wrong type, or outside an enum, gets a `422` for that field.
  - Responses are always `application/json`, whatever the `Accept` header asks for.
  - Pagination with `per_page`/`page` and RFC 8288 `Link` headers.
  - Rate-limit headers (`x-ratelimit-*`) and `GET /rate_limit`, with GitHub's documented primary
    limits, fixed until phase 9's simulation: they never run out and nothing is counted (`used`
    is always 0). Core is 5000 an hour authenticated and 60 anonymous; search 30 and 10; graphql,
    integration_manifest and code_search are answered too. Windows are whole hours, so `reset` is
    the next full hour. Every response but the admin API's has the headers, with resource `core`
    (`search` under `/search/`). The description's `rate-limit-overview` has no deprecated
    top-level `rate`, so `GET /rate_limit` doesn't answer it.
  - `X-GitHub-Request-Id`, in GitHub's shape (five colon-separated hex groups), also put in
    the logging MDC.
  - ISO-8601 UTC timestamps.
- **URLs in responses.** Every `url`, `html_url`, `*_url` and `clone_url` is built from a
  configurable external base URL (`hubstitute.external-url`), because hubstitute usually runs
  behind a port mapping or an ingress. They never depend on the request's `Host`. Paths are
  `api.github.com`-shaped (no `/api/v3` prefix); see §14.
- **IDs.** Numeric IDs come from database sequences. `node_id` is an opaque, stable string
  derived from the type and the ID: base64 of GitHub's legacy format (`04:User42`).

### v1 endpoint scope

| Area | Endpoints |
|---|---|
| Users | `GET /user`, `GET /users/{username}` |
| Rate limit | `GET /rate_limit` |
| Admin (GHES-shaped) | `POST /admin/users`, `POST /admin/organizations`, `POST`/`DELETE /admin/users/{username}/authorizations` |
| Tokens (GHES-shaped) | `POST /authorizations` (create a token for the caller) |
| Orgs | `GET /orgs/{org}`, `GET /user/orgs`, org membership (minimal) |
| Repositories | `POST`/`GET /user/repos`, `POST`/`GET /orgs/{org}/repos`, `GET`/`PATCH`/`DELETE /repos/{owner}/{repo}`, branches, tags |
| Contents | `GET`/`PUT`/`DELETE /repos/{owner}/{repo}/contents/{path}` |
| Git Data | blobs, trees, commits: create and get. Refs: get, list, create, update, delete (and the older `GET …/git/refs[/{ref}]`). |
| Commits and compare | `GET /repos/{owner}/{repo}/commits/{ref}`, `GET /repos/{owner}/{repo}/compare/{basehead}` |
| Issues | create, get, list, update (including close). Comments: create, list (per issue and repository-wide), get, update, delete |
| Pull requests | create, get, list, update, merge (merge, squash, rebase), `GET …/merge` |
| Labels | the repository's: create, list, get, update, delete. On issues and pull requests: list, add, set, remove one, remove all |
| Releases | create, list, get (by ID, tag, latest), update, delete. Assets: upload, list, get, download, update, delete |
| Actions | workflows: list, get (by ID or file name). Dispatch. Runs: list (repo-wide and per workflow, with filters), get, cancel. Jobs, logs. Secrets and variables of repositories and organisations (with their public keys and selected repositories). |

More endpoints are added as consumers need them. Each new endpoint means adding its
`operationId` to the generation list, implementing it, and testing it.

## 5. Identity and authentication

hubstitute has **no passwords, login pages or authentication flows of its own.** Identity comes
from any OIDC provider (Keycloak, Dex, …); the web UI logs its users in there (§9, "Web UI"). hubstitute keeps only the GitHub-side data: logins, numeric IDs,
organisations, memberships and tokens.

### Two kinds of credentials, accepted on every GitHub endpoint

1. **OIDC JWTs** (`Authorization: Bearer <jwt>` or `token <jwt>`), validated against the
   configured issuer's JWKS using Spring Security's resource-server support. A token is
   recognised as a JWT by its shape and issuer. The keys come from the issuer's discovery
   document, or from `hubstitute.auth.jwk-set-uri` when the issuer URL isn't reachable from
   hubstitute (e.g. in compose, where clients and hubstitute see the provider under different
   host names). The issuer claim is checked either way.
2. **hubstitute tokens**: opaque, long-lived, PAT-like strings (`Authorization: token …` or
   `Bearer …`), stored hashed. This is what GitHub clients are normally configured with.
   - They look like GitHub's OAuth tokens: `gho_` and 36 random letters and digits. Only their
     SHA-256 is stored (GitHub's `hashed_token`), so a token is shown once, when it's created.
   - A credential with one of GitHub's token prefixes (`ghp_`, `gho_`, …, `github_pat_`) is a
     hubstitute token, anything else a JWT. Unknown tokens get `401 Bad credentials`.
   - A token acts as its user, with the admin flag the user's last JWT set.
3. **GitHub App credentials** (see "GitHub Apps" below): an app's own JWT, and the installation
   tokens (`ghs_`) it mints. A JWT whose issuer is a registered app's ID or client ID is checked
   against that app's key; any other JWT goes to the OIDC provider.

A request with neither is anonymous. Anonymous requests can only read public resources, as on
GitHub. As observed on GitHub, an `Authorization` header with any other scheme is ignored, so
the request is anonymous too (`401 Requires authentication` where a user is needed). A token
that fails validation (bad signature, expired, other issuer, not a JWT) gets
`401 Bad credentials`.

### Just-in-time users

The first time a valid JWT arrives, the user is created. The user is keyed by (`iss`, `sub`); the
login comes from a configurable claim (default `preferred_username`). If the claim changes later,
the login is updated, like a GitHub rename. No separate "whoami" endpoint is needed:
`GET /user` returns the (possibly just created) user. Name, email and the admin flag are
refreshed from every token too.

- Logins are unique case-insensitively, as on GitHub. A token whose login claim is missing or
  isn't a valid GitHub login, or whose login belongs to another account, gets `401` with a
  message naming the problem.
- Concurrent first requests for the same identity create one user: provisioning retries on a
  unique-constraint or optimistic-lock conflict.
- Users and organisations share one `account` table (GitHub's numeric IDs are shared between
  them, and both own repositories), distinguished by a `type` column.
- Avatars: `avatar_url` points at `/_hubstitute/avatars/u/{id}`, which isn't served yet (§13).
- A user a site admin created (`POST /admin/users`) has no OIDC identity yet. The first JWT with
  that login claims it: from then on, the user is keyed by that JWT's (`iss`, `sub`), and the
  token's login case, name and email win. Organisations can't be logged into: a JWT with an
  organisation's login gets `401`, like any login conflict.

### Admins

A user is an admin (`site_admin: true` in the user representation) if their JWT carries a
configured role:

```yaml
hubstitute:
  auth:
    issuer-uri: https://idp.example/realms/dev
    login-claim: preferred_username
    admin-claim: realm_access.roles
    admin-role: hubstitute-admin
```

It's a specific role, not "any role": IdPs such as Keycloak put default roles into every token.
Admins may call the GHES-shaped `/admin/...` endpoints and the `/_hubstitute/...` admin API.
Since everything is protected by role, all of it shares one port. Without credentials, the admin
API answers `401`; a user without the role gets `403 Must be a site administrator`.

An OIDC issuer is therefore **mandatory**: it's the only way the first user gets in. The Docker
quickstart's compose file runs Keycloak with a demo realm (`deploy/keycloak`: users, the UI's
client, a password-grant client for scripts). The API tests use
[navikt/mock-oauth2-server](https://github.com/navikt/mock-oauth2-server) (MIT) in-process, and
the UI tests a Keycloak container with the same demo realm. Being a real OIDC server that issues real signed tokens, it doesn't
break the "no mocks" rule. In tests it runs on its Netty server; its OkHttp `mockwebserver`
dependency is excluded, since the enforcer bans it.

### Bootstrap flow (tests and local environments)

1. Get a JWT from the OIDC provider. For admin work, the JWT must carry the admin role.
2. Optionally create organisations: `POST /admin/organizations`.
3. Create repositories: `POST /user/repos` or `POST /orgs/{org}/repos`.
4. Create a hubstitute token: `POST /authorizations` for yourself, or
   `POST /admin/users/{username}/authorizations` as an admin for another user.
5. Configure the system under test with that token. From here on it behaves like a GitHub PAT.

The admin endpoints are taken from the GHES section of GitHub's spec, so bootstrapping uses
GitHub-shaped endpoints too. Where hubstitute differs from GitHub Enterprise Server:

- `POST /admin/users` normalises logins as GHES documents (`octo_cat` becomes `octo-cat`), and
  refuses `suspended: true` with a `422`: hubstitute doesn't suspend users.
- `POST /admin/users/{username}/authorizations` always creates a new token (`201`). GHES returns
  an existing one (`200`); hubstitute only keeps hashes. `DELETE` revokes all of the user's
  impersonation tokens, and none of their own.
- `POST /authorizations` creates a token for the caller, whichever way they authenticated.
  hubstitute has no OAuth apps: `client_id` and `client_secret` are ignored, and every token
  belongs to one pseudo-app (client ID `00000000000000000000`, named after the token's note).

### Organisations and memberships (v1)

- `POST /admin/organizations` creates the organisation and makes `admin` its owner.
- Anyone may read an organisation. Owners and site admins also see its private details and
  settings; everyone else gets those as `null` or not at all.
- Owners and site admins add members, change roles and remove members
  (`PUT`/`DELETE /orgs/{org}/memberships/{username}`). Members may read memberships.
- **No invitations:** a membership is `active` at once, where GitHub would invite the user and
  report `pending` until they accept. Nothing in hubstitute sends emails, so there's no one to
  accept.
- `GET /orgs/{org}/members/{username}` answers `204`/`404` (without a body, as the spec has it)
  to members and site admins, and redirects everyone else to the public membership check, as
  GitHub does. There are no public memberships yet, so that check answers `404`.
- Nothing stops an owner from removing the last owner; a site admin can repair that.

### Workflow tokens

Each workflow run gets its own `GITHUB_TOKEN`, minted when the run is handed to the executor and
revoked when it completes. It looks like GitHub's installation tokens (`ghs_`) and is a hubstitute
token like the others, with two differences:

- It acts as the run's actor (GitHub uses the `github-actions[bot]` identity; hubstitute's
  bots are only GitHub Apps'), so what a workflow creates is attributed to whoever dispatched it.
- It's scoped to the run's repository: push (write) access there, whatever the actor's own
  rights, and read access to public repositories. Nothing else, and never site-admin rights.
- As on GitHub, the events it causes trigger no workflows (§8).
- It doesn't get the actor's rights in organisations either: it isn't an organisation owner, so
  it can't manage organisation secrets or variables (§8).

### GitHub Apps

GitHub makes apps in its web UI, so hubstitute registers them over the admin API (§9):
`POST /_hubstitute/apps` with `name`, `owner` (a user's or organisation's login), `permissions`
(GitHub's permission names, each `read`, `write` or `admin`) and an optional `public_key` (PEM).
Without a public key, hubstitute makes an RSA key pair and answers the private key once, as `pem`
(PKCS#1, as GitHub hands them out). The slug is the name in lower case, with runs of other
characters as single hyphens (at most 34 characters, so that `slug[bot]` fits a login). The
client ID is `Iv23` and 16 random characters. `POST /_hubstitute/apps/{slug}/installations` with
`account` and `repository_selection` (`all`, the default, or `selected` with `repositories`)
installs it; an app has at most one installation per account. Installations have the app's
permissions. Webhooks, events and app manifests aren't modelled.

- **App JWTs**: RS256, signed with the app's key, `iss` its ID (string or number) or its client
  ID, `iat` at most a minute in the future, `exp` in the future and at most ten minutes (and a
  minute's allowance) from now, as GitHub documents. A bad one is `401 Bad credentials`. An app's
  JWT works on the `/app/...` and `.../installation` endpoints (`apps/get-authenticated`, listing
  and finding installations, minting tokens); elsewhere it reads public resources only. Anything
  else on those endpoints is `401 A JSON web token could not be decoded`.
- **Installation tokens**: minted with `POST /app/installations/{id}/access_tokens`, `ghs_` like
  GitHub's, for an hour (expired tokens are `401 Bad credentials`). They act as the app's bot, an
  account of type `Bot` with login `slug[bot]` (`slug%5Bbot%5D` in URLs, as on GitHub), made when
  the app is registered. `repositories`, `repository_ids` and `permissions` narrow a token; asking
  for more than the installation has is a `422`. `DELETE /installation/token` revokes the token
  it's called with, and `GET /installation/repositories` lists what it may access.
- **What a token may do**: hubstitute has repository roles, not GitHub's fine-grained
  permissions, so a token's permissions map onto one role on its repositories: `administration:
  write` is admin, any other `write` push access, the rest read access. It reads public
  repositories too, and has no organisation rights (it isn't an owner). Unlike the workflow
  token, the events it causes **do** trigger workflows, as on GitHub.

### Authorisation (v1)

- A user's own repositories: full access for the owner.
- Organisation repositories: org owners have admin rights, members get write access.
  Outside collaborators come later. Members (and owners) may create repositories in the
  organisation, GitHub's default; others get `403`.
- Site admins have admin rights on every repository.
- Anyone, also anonymously, may read public repositories.
- Private repositories return `404` to anyone without access, as on GitHub.
- Updating and deleting a repository needs admin rights (`403 Must have admin rights to
  Repository.`). An archived repository is read-only (pushes and changes are refused) until it's
  unarchived.
- Token scopes are stored and echoed in `X-OAuth-Scopes`, but not enforced in v1.

### Repositories (v1)

- Names follow GitHub's rule: letters, digits, `-`, `_` and `.`, at most 100 characters; anything
  else becomes `-`. `.` and `..` aren't names. hubstitute also refuses names ending in `.git`,
  because clone URLs may leave out the `.git`. Names are unique per owner, case-insensitively.
- New repositories have the default branch `main`, GitHub's default. `auto_init` commits a
  `README.md` by the creator. `gitignore_template`, `license_template` and SHA-256 repositories
  are refused with a `422`: hubstitute ships no templates, and JGit has only SHA-1.
- The default branch is `HEAD` in git. `default_branch` can only name an existing branch. The
  first branch pushed into an empty repository becomes the default branch, unless the default
  branch itself is pushed, as on GitHub.
- Renaming doesn't redirect the old name (GitHub does); the old name answers `404`.
- `team_id`, `security_and_analysis` and `custom_properties` are ignored: hubstitute has none of
  these. The other settings (merge strategies, discussions, …) are stored and returned.
- Not modelled, so constant: forks, stars, watchers, topics, languages, licences, Pages, `size`
  (0). Branches are never protected; commits are never verified.
- Branches are listed by name; tags too (GitHub's order isn't documented).
- Lists: `GET /user/repos` has the caller's own repositories and their organisations' (there are
  no outside collaborators, so `collaborator` finds nothing), with `visibility`, `affiliation`,
  `type` (not with the other two: `422`), `sort`, `direction`, `since` and `before`.
  `GET /orgs/{org}/repos` has what the caller can see; `type=member` means through the
  membership, and `forks` finds nothing. Orders tie-break by age. `GET /user/repos` and
  `GET /user/orgs` (the caller's organisations, oldest first) are a person's: an installation or
  workflow token gets `403 Resource not accessible by integration`.

### Issues (v1)

- **Access.** Anyone who may read a repository may read its issues and comments. Anyone
  authenticated who may read it may open issues and comment (`401` without credentials). The
  author of an issue or comment may change it (and delete a comment), and so may everyone with
  push access; others get `403` (`Must have push access to Repository.`, ours). hubstitute has no
  triage role, so push access is what GitHub's triage permission needs. A repository with
  `has_issues: false` answers `410 Issues are disabled for this repo`; an archived one is
  read-only (`403`).
- **Numbers** come from a per-repository counter on the repository row (`last_issue_number`),
  counted up by an update statement, which serialises concurrent creators on the row's lock.
  Pull requests will share it. It doesn't count as a change to the repository (like `pushed_at`).
- **Assignees** need push access to the repository, as on GitHub; an unknown or unassignable login
  is a `422`. As GitHub documents, a caller without push access can't set assignees, milestones or
  labels: they're silently dropped.
- **Not modelled yet** (§13): milestones, issue types, sub-issues, locking, reactions, pinned
  comments, events and the timeline. Asking for a milestone, a type or a parent issue is a `422`
  (there are none to find). `status` and `issue_field_values` are ignored, as GitHub documents for
  repositories without them. List filters on milestones, types and issue fields match nothing
  (`none` matches everything). Reactions are always zero. Labels are below.
- **State.** Closing records `closed_at`, `closed_by` and `state_reason` (`completed` unless
  given); reopening clears them, with `state_reason` `reopened`. As GitHub documents,
  `state_reason` counts only when the state changes. A reason that contradicts the new state is a
  `422`.
- **Listing** filters on state, creator, assignee (`none`, `*` or a login), `mentioned` (an
  `@login` in the body or a comment, case-insensitively) and `since` (`updated_at`), and sorts by
  creation, update or comment count, ties by number. Invalid `state`, `sort`, `direction` or
  `since` values are a `422`; an unknown user in a filter matches nothing. Comments are listed
  oldest first; repository-wide, `direction` counts only with `sort`, as GitHub documents.
- **Counts.** An issue's comment count is kept on the issue and changed by update statements, so
  that commenting never conflicts with a concurrent change to the issue; a new or deleted comment
  also counts as an update of the issue (`updated_at`). The repository's `open_issues_count` is
  real.
- `author_association` is `OWNER` for the repository's owner, `MEMBER` for members of the owning
  organisation, `NONE` otherwise: there are no collaborators, and contributors aren't tracked.
- Issues and comments are deleted with their repository (foreign keys with `ON DELETE CASCADE`).

### Pull requests (v1)

- **Every pull request is an issue**, as on GitHub: same number sequence, and the issue holds the
  title, body, author, state, assignees and comments. A `pull_request` row holds the rest (head
  and base branch, draft, merge facts). The Issues API lists pull requests too, with
  `pull_request` links, `html_url`s under `/pull/`, and `open_issues_count` counting them, as
  GitHub does. Closing or reopening through the Issues API closes or reopens the pull request;
  pull requests have no `state_reason`.
- **No forks**: head and base are branches of the same repository. `head` is `branch` or
  `owner:branch` with the repository's owner; `head_repo`, if given, is the repository's own name.
  Opening a pull request takes push access (`403 Must have push access to Repository.`, ours):
  without forks, nobody else has a branch to propose. Its author and those with push access may
  change it, merging takes push access. Archived repositories are read-only.
- **Creating** needs both branches (`422` `invalid` `head`/`base` otherwise), commits in the head
  that the base hasn't (`No commits between main and feature`), a common history, and no other
  open pull request for the same branches (`A pull request already exists for owner:feature.`).
  GitHub's messages, as `custom` errors. `issue` turns an open issue into the pull request (its
  number, title, body and comments).
- **Branches.** An open pull request shows where its branches point now, read from git (§6). When
  it's closed or merged, the SHAs are recorded and shown from then on. A merged pull request can't
  be reopened, nor one whose branches are gone, nor while another one is open for the same
  branches. Deleting the head branch doesn't close the pull request (GitHub does), and pushing
  the head into the base doesn't mark it merged: both need push events, which come later.
- **Mergeability** is computed when the pull request is read, without a working tree: `mergeable`
  (a merge without conflicts), `rebaseable` (every commit replays without conflicts), and
  `mergeable_state` `clean`, `dirty`, `draft`, or `unknown` (with `mergeable: null`) for closed
  pull requests and those with a branch gone. Checking writes the merged trees, but no commits or
  refs, into the repository, like GitHub's test merge commits.
- **Merging** by the methods the repository allows (`405 Merge commits are not allowed on this
  repository.` and the like). `merge` makes a merge commit (always, even where the base could fast-
  forward), `squash` one commit on the base, `rebase` replays the head's commits onto the base as
  `git rebase` does (without merge commits and without commits whose changes the base has
  already), keeping their authors. The caller commits; a squash commit is authored by the pull
  request's author. Messages follow the repository's `merge_commit_*`/`squash_merge_commit_*`
  settings unless `commit_title`/`commit_message` are given. `sha` must be the head
  (`409 Head branch was modified. Review and try the merge again.`); conflicts, closed and merged
  pull requests are `405 Pull Request is not mergeable`, drafts `405 Pull Request is still a
  draft` (ours). The base branch moves by compare-and-swap; a concurrent change is a `409`. A merge
  counts as a push. With `delete_branch_on_merge`, the head branch is deleted, unless it's the
  default branch or an open pull request goes into it.
- **Labels** are the pull request's issue's: set through the issue endpoints, as on GitHub (see
  "Labels").
- **Not modelled yet** (§13): reviews, review comments, requested reviewers, milestones,
  auto-merge, locking, the `diff`/`patch` media types, the commits and files lists of a pull
  request. The vendored description has no `merge_commit_sha`, so it isn't served.
- **Listing** filters on state, head (`owner:branch`) and base, sorts by creation, update,
  comments (`popularity`) or `long-running` (open for a month, changed in the last month), with
  GitHub's default directions.

### Labels

- A repository's labels have a name, unique ignoring case (so `BUG` finds `bug`), a colour (six
  hex digits, kept without a leading `#` and in lower case; `ededed` if none is given) and a
  description of up to 100 characters. They sort by name, ignoring case. None are `default`, and
  new repositories have none: GitHub's default labels aren't made.
- Whoever may read the repository reads them; creating, changing (`new_name` renames, as does
  `name`, which `hub4j/github-api` sends) and deleting take push access. Deleting a label takes it
  off every issue.
- **On issues and pull requests** (the issue endpoints serve both): add appends, set replaces (an
  empty list removes all), remove one answers the labels left (`404 Label does not exist` if the
  issue hasn't it). The body may be a name, a list of names or of `{name}` objects, or an object
  with such a list as `labels`. Labelling takes push access (`403`). Labels the repository doesn't
  have are made, with the default colour, as GitHub does. Issue create and update requests take
  `labels` too, from those with push access; from others they're silently dropped, as GitHub
  documents.
- A change of labels is an update of the issue (`updated_at`), and each label added or removed is
  an `issues` `labeled` or `unlabeled` event (§8) with the label in the payload. Deleting a label
  is no event.
- `GET …/issues?labels=a,b` lists issues that have all of them.
- In `pulls/list`, a label without a description has `""`: the API description makes it a
  string, not nullable.

### Releases (v1)

- Reading takes read access, changing push access (`403 Must have push access to Repository.`).
  **Drafts** are only visible with push access, and have no `published_at`.
- A release names a tag, which no other release has (`422` `already_exists`). Publishing a release
  (creating it, or un-drafting it) whose tag doesn't exist makes the tag, at `target_commitish`: a
  branch or a full commit SHA, the default branch if not given (`422` `invalid` otherwise). An
  existing tag is used as it is. Deleting a release deletes its assets but not its tag, as on
  GitHub.
- Listed newest first. The latest is the newest that's neither a draft nor a prerelease.
- **Uploads** go to `upload_url`, which names hubstitute itself (GitHub's is another host,
  `uploads.github.com`; clients take it from the release). The body is the file, with its own
  `Content-Type` (`application/octet-stream` without one), so the JSON body rule (§4) doesn't
  apply. `name` is required and unique in the release; the description's `422` has no body. The
  asset gets its size and `digest` (`sha256:…`).
- **Downloads:** `GET …/releases/assets/{id}` answers the asset's JSON, or, with `Accept:
  application/octet-stream`, `302` to `/_hubstitute/release-assets/{id}/{token}`, which serves the
  file without credentials: the random per-asset token is the credential, like GitHub's signed
  URLs (and like job logs, §8). `browser_download_url` (`/{owner}/{repo}/releases/download/{tag}/
  {name}`) redirects there too, for whoever may read the release. Each download of the file counts
  in `download_count`, with an update statement.
- Asset files are kept in the repository's directory (`release-assets/{id}`), so they go with it
  (§6); their metadata is in the database.
- Not modelled: `generate-notes`, release notes generation, `make_latest` (the latest is always
  computed), discussions, reactions, immutable releases. `tarball_url` and `zipball_url` aren't
  served.

## 6. Persistence

- **Ebean** for the database model, with SQL that doesn't depend on a particular database.
  **PostgreSQL** is the only supported database for now; others (H2, …) are a later goal (§13),
  so no PostgreSQL-specific SQL.
- **Liquibase** owns the schema, with hand-written XML changelogs under
  `db/changelog/` (one file per changeset, included from `db.changelog-master.xml`). Ebean's own DDL generation and migrations are turned off. A test
  (`SchemaTest`) has Ebean generate its DDL into a scratch schema and compares columns, types,
  nullability and primary and unique keys with the migrated one, so the model and the
  changesets can't drift apart.
- **Transactions** belong to Spring. Ebean joins them through `ebean-spring-txn`, and code uses
  Spring's `@Transactional` or `TransactionTemplate`. The Ebean `Database` bean depends on
  Liquibase, so it starts on a migrated schema. Ebean wants a default database, so the first
  instance in a JVM is the default; later ones (several Spring contexts in one test JVM) get a
  unique name. Code always uses the injected `Database`, never Ebean's static `DB`.
- **Entities** are found by Ebean's classpath scan at startup, limited to the packages in
  `ebean.mf` (`entity-packages`), and enhanced at build time by `ebean-maven-plugin`. There is
  no list to keep up to date; SchemaTest fails if a changeset and the entities disagree.
- **Schema conventions:**
  - Primary keys are UUIDs wherever the API allows it. Where GitHub's API exposes an ID as an
    integer (accounts, repositories, issues, workflow runs, …), the primary key is a `bigint`
    from a database sequence, and that number is the API's `id`.
  - Optimistic locking with a `version` column holding an `Instant` (`timestamp with time
    zone`), which Ebean sets on every update. `created_at`/`updated_at` have the same type.
  - Changesets are authored `vilmos.nagy`.
- **JGit bare repositories** on the filesystem, under `${hubstitute.data-dir}/repositories/{repoId}.git`.
  They're keyed by repository ID, not name, so renames and transfers don't move directories.
  A repository's release assets are files in its directory too (§5).
  `hubstitute.data-dir` defaults to `data` in the working directory; the Docker image uses
  `/var/lib/hubstitute`, a volume. In Kubernetes, this is a PVC.

### Consistency rules between git and the database

- **Refs exist only in git.** The database never caches where a branch points. Branch and ref
  endpoints read JGit directly.
- **The database stores SHAs only as historical facts.** Examples: a pull request's head and base
  SHA at an event, a merge commit SHA, the head SHA of a workflow run.
- **Ref updates are compare-and-swap.** JGit `RefUpdate` with the expected old object ID gives
  GitHub's "not a fast-forward" and conflict semantics (422/409) for free.
- **Repository creation** inserts the database row, then initialises the bare repository, in the
  same transaction scope. If git initialisation fails, the transaction rolls back and the
  directory is removed (a transaction synchronisation removes it unless the row is committed).
- **Deletion** removes the row first, then deletes the directory after the commit. A startup
  sweep, before hubstitute takes requests, deletes the directories that have no row.
- **Pushes** record `pushed_at`, a historical fact, with an update that doesn't touch
  `updated_at` or the version. Ref changes through the API (refs, the Contents API) count as
  pushes.

## 7. Git

- Storage: JGit bare repositories (§6).
- Transport: **smart HTTP from v1**, for both clone/fetch (upload-pack) and push
  (receive-pack), using JGit's servlet support (`GitFilter`, behind a filter that checks access).
  The URL is `{external-url}/{owner}/{repo}.git`; as on GitHub, the `.git` may be left out. The
  "dumb" HTTP protocol isn't served.
- Authentication is HTTP Basic, as git clients send it to GitHub: a hubstitute token (or an OIDC
  JWT) as the password with any username, or as the username without a password
  (`https://<token>@host/…`). Basic credentials count only on git's paths, not for the REST API.
- Access follows the REST API's rules (§5). Without credentials, a request for anything it may not
  read or a push gets `401` with a Basic challenge, so that git asks for credentials. With
  credentials, a repository the caller may not read doesn't exist (`404`), and pushing without
  write access gets `403` (`Permission to {owner}/{repo}.git denied to {login}.`, GitHub's
  message).
- Without branch protection, force pushes and branch deletions are allowed.
- Pushing an existing local clone into hubstitute is how real repository content gets seeded,
  for example in a local environment.
- The Contents API and the Git Data API work on the same repositories, so changes made through
  the API and changes pushed over git are always consistent.
- SSH transport: later.

### Contents, Git Data and compare (v1)

- **Access.** Reading needs read access (a `404` otherwise, §5). Writing needs push access:
  without credentials `401`, with read access only `403` (`Must have push access to
  Repository.`, ours); archived repositories are read-only (`403`).
- **Objects** (blobs, trees, commits) are only ever added, so they can be created in any
  repository, an empty one too. Unknown objects, and objects of another type, are `404`.
  Contents are Base64, 60 characters a line, as GitHub's documented examples show.
- **Trees** are built on `base_tree` (if given): an entry replaces what's at its path, a nested
  path (`a/b/c.txt`) creates the directories, a tree entry replaces a whole directory, and `"sha":
  null` deletes a path (deleting a path that doesn't exist is an error, as GitHub's documentation
  says). An entry's `type` is optional but must match its `mode`. Submodule (`160000`) commits
  aren't checked: they live in other repositories.
- **Commits.** The author is the caller unless given, the committer the author; dates default to
  now and are returned in UTC. A `signature` is stored as the commit's `gpgsig` but never
  verified: `verification.reason` is `unknown_key` for signed commits, `unsigned` otherwise. The
  caller's identity is their name (or login) and email address, or `{login}@users.noreply.localhost`
  (RFC 2606's `localhost`: no real domain, and an address the description's `email` format
  accepts); such commits link back to the user.
- **Refs** change by compare-and-swap (§6). `update-ref` only fast-forwards unless `force`
  (`422 Update is not a fast forward`). New refs follow GitHub's rule (`refs/…` with at least two
  slashes) and git's. As GitHub's documentation says, refs don't work in a repository without
  branches (`409 Git Repository is empty.`). The older `GET …/git/refs[/{ref}]`, which GitHub
  still serves and `hub4j/github-api` uses, answers the ref itself if it exists, or else the refs
  that start with it.
- **Contents.** `ref` is a branch, tag or commit SHA, the default branch if absent. A symlink to a
  file in the repository is answered with that file (GitHub's documentation), other symlinks as
  symlinks. A submodule's URL comes from `.gitmodules`; a gitlink without an entry there is a
  `404`. `download_url` is always `null`: hubstitute serves no raw files, and the `raw`, `html` and
  `object` media types aren't supported.
- **Changes** through the Contents API are one commit each, by the caller unless a committer is
  given, onto the branch with a compare-and-swap. An update needs the file's current blob SHA:
  without it `422`, with another `409` (GitHub's messages). In an empty repository the first file
  creates the branch, which becomes the default branch. A DELETE's parameters may also be query
  parameters, as `hub4j/github-api` sends them.
- **Compare** (`BASE...HEAD`, each optionally `OWNER:REF`, with the repository's own owner only:
  hubstitute has no forks): the commits `head` has that `base` hasn't, oldest first, and the files
  changed from their merge base to `head`, with renames detected. As GitHub's documentation says:
  at most 250 commits without pagination, a page of them with it, and files (at most 300) on the
  first page only. Binary files and pure renames have no `patch`. The `diff` and `patch` media
  types aren't supported.
- **A commit** (`GET …/commits/{ref}`, by SHA, short SHA, branch or tag): the commit, with the
  files it changed from its first parent (from nothing for a root commit) and their stats. As
  GitHub's documentation says: at most 300 files without pagination; with `page` or `per_page`,
  a page of them, up to 3000. An unknown ref is a `422` (`No commit found for SHA: …`).

## 8. GitHub Actions

### Run model

The domain model and API live in `hubstitute-core`. Executors never own state.

- **Workflows** are discovered from `.github/workflows/*.yml` on the default branch. A workflow
  has a stable numeric ID and can also be addressed by file name, as on GitHub.
- **Runs** follow GitHub's lifecycle: `queued` → `in_progress` → `completed`, with a conclusion
  (`success`, `failure`, `cancelled`, `timed_out`, `skipped`, …). Runs have run numbers,
  attempts, head SHA and branch, event and actor.
- **Jobs and steps** live under runs. Each has its own status, conclusion and timing.
- **Logs** are stored per job.
- **Triggers:** `workflow_dispatch`, via the dispatch endpoint, the `issues` and
  `issue_comment` events, `push` and `pull_request` (below).
- **`push`:** every ref change through git (receive-pack), the contents API, the refs API,
  merges and release tags. The workflows are those of the pushed commit, not the default
  branch's; a file the repository had no workflow for becomes one, as on GitHub. Filters as GitHub
  documents them: `branches`/`branches-ignore`, `tags`/`tags-ignore` (with only tag filters,
  branch pushes don't run, and the other way round) and `paths`/`paths-ignore` (not for tags).
  Patterns are GitHub's globs (`*`, `**`, `?`, `+`, `[...]`, `!` negation, later patterns
  winning). The changed files are those between `before` and `after`, or, for a new ref, those of
  the commits no other branch has. The payload has `ref`, `before`, `after`, `created`,
  `deleted`, `forced`, `compare`, `commits` (at most 20, the newest, oldest first, each with
  `added`/`removed`/`modified`), `head_commit` and `pusher`. Deletions run nothing (the simplest
  choice: GitHub's docs don't settle it).
- **`pull_request`:** `opened`, `synchronize` (a push to the head), `reopened` (the default
  types), `edited` (title, body or base) and `closed` (also merged, and through the Issues API).
  hubstitute keeps `refs/pull/N/head` and `refs/pull/N/merge` up to date as either branch moves:
  the latter is a commit merging the head into the base (author and committer `hubstitute`). Runs
  run it: `GITHUB_REF` is `refs/pull/N/merge` and `GITHUB_SHA` the merge commit, while the run's
  `head_branch` and `head_sha` are the pull request's head, and its `pull_requests` lists the
  pull request. The workflows are the merge commit's. A pull request with conflicts has no merge
  commit and runs nothing, as on GitHub. Filters: `branches`/`branches-ignore` on the base and
  `paths`/`paths-ignore` on the files from the merge base to the head. The payload has `action`,
  `number`, `pull_request`, and `before`/`after` (`synchronize`) or `changes` (`edited`).
  `pull_request_target` isn't modelled.
- As on GitHub, nothing a workflow's `GITHUB_TOKEN` does (issues, pushes, pull requests) triggers
  workflows; installation tokens' events do.
- **Cancellation** goes through the API and is forwarded to the executor.

### Executor SPI

`hubstitute-core` defines a small SPI. An executor receives a run (the workflow file content,
the event payload, the head SHA, the run's `GITHUB_TOKEN`, the API and git base URLs). It
reports transitions back through a callback that drives the core state machine: run started,
job/step started and finished, log chunk, run completed with a conclusion. Executors must never
write to the database directly.

The executor is found with `ServiceLoader`:

- **Exactly one** implementation on the classpath: it's used for every run.
- **None**: dispatched runs stay `queued` forever, which is what GitHub does when no runner picks
  up a job. This is honest behaviour, and it can be tested.
- **More than one**: startup fails with a clear error.

Choosing an executor per workflow (e.g. mostly mock, with act for a few workflows) is a possible
later extension. The SPI is designed so it can be added without changing executors.

### Actions (v1)

- **Workflows** are the `.yml` and `.yaml` files directly in `.github/workflows/` on the default
  branch. Each gets a numeric ID when first seen (any Actions request discovers them). A workflow
  whose file is gone stays, with state `deleted`, and keeps its ID if the file comes back. Its
  name is the file's `name`, or its path when it has none or isn't valid YAML, as on GitHub.
  hubstitute doesn't disable workflows.
- **Dispatch** takes a branch, a tag or a full ref, and the workflow file as that ref has it
  (`404` if it hasn't). The file must have a `workflow_dispatch` trigger; inputs must be declared
  there (`Unexpected inputs provided`), required ones without a default must be given, and
  defaults fill in the rest. As the vendored description documents, the answer is `200` with the
  new run's ID and URLs.
- **Event triggers:** opening, editing (title or body), closing, reopening and labelling an issue
  are `issues` events (`opened`, `edited`, `closed`, `reopened`, `labeled`, `unlabeled`); creating, editing and deleting a
  comment, on an issue or a pull request, are `issue_comment` events. Pull requests' own changes
  aren't `issues` events, as on GitHub. An event runs the workflows of the default branch's latest
  commit whose `on` has it (string, list or map form) and whose `types` have its activity type
  (without `types`, every type). The run is for the default branch at that commit, its actor is
  whoever caused the event, and the executor gets GitHub's webhook payload: `action`, `issue` (as
  the REST API returns it), `comment`, `label` (for `labeled` and `unlabeled`), `changes` (for `edited`), `repository` and `sender`. A
  dispatch's payload has `inputs`, `ref`, `workflow`, `repository` and `sender`. Runs are created
  in the transaction of the change. A run keeps its payload, and the number of the issue or pull
  request it's about (its `issue`'s or `pull_request`'s), so that the web UI can list an issue's
  runs (§9); runs from before that column were given it from their payloads. What a workflow's `GITHUB_TOKEN` does triggers nothing (§5),
  so workflows can't trigger themselves. Other activity types come with the features that cause
  them.
- **Runs** are numbered per workflow, and re-runs are attempts of them (below). The run's name is the workflow's
  name. Its **display title** is the workflow's `run-name`, evaluated when the run is made, or
  without one the event's default: the issue's title for `issues` and `issue_comment`, the
  workflow's name for a dispatch. hubstitute evaluates the part of the expression language that
  `run-name` needs: `${{ }}` interpolation, the `github` and `inputs` contexts, literals,
  property access (`.` and `['…']`, no array indexes or `*`), `! == != < <= > >= && ||`, and
  `format`, `contains`, `startsWith`, `endsWith`, `toJSON`, with GitHub's coercions (missing
  values are `null` and interpolate as nothing; string comparisons ignore case). `github` has
  `event_name`, `event` (the payload), `actor`, `actor_id`, `triggering_actor`, `repository`,
  `repository_id`, `repository_owner`, `ref`, `ref_name`, `ref_type`, `sha`, `workflow`,
  `run_number`, `run_attempt` and `server_url`; not `run_id`, which doesn't exist yet. GitHub
  rejects a workflow whose `run-name` doesn't parse; hubstitute doesn't validate workflows (the
  executor does), so such a run, or one whose title is blank, is titled by the default. Titles are
  cut at 1024 characters.
  `status` filters on a status or a conclusion; `created` takes GitHub's
  date syntax (`>=`, `<`, `a..b`, a date standing for its whole UTC day). Runs have no check
  suites (the run stands in for its own) and no pull requests, so `check_suite_id` finds
  nothing and `exclude_pull_requests` changes nothing.
- **Jobs and steps** come from the executor. hubstitute has no runners: jobs report runner `0`,
  `hubstitute`. A job belongs to an attempt of its run (`run_attempt`): the run's jobs are its
  latest attempt's (`filter=latest`, the default), or all attempts' (`filter=all`).
- **Logs** are plain text per job. `…/jobs/{id}/logs` answers `302` to
  `/_hubstitute/logs/{id}/{token}`, which needs no credentials: the random per-job token in the
  URL is the credential, like GitHub's signed log URLs.
- **The state machine** follows the executor's reports, each in its own transaction. Reports for
  completed or deleted runs are ignored, so a run never moves back. When a run completes, what's
  still open in it gets the same conclusion.
- **Cancellation:** a completed run can't be cancelled (`409`). A queued run that no executor has
  completes `cancelled` right away. Otherwise the request goes to the executor, and the answer
  is `202`. Once cancellation is requested, the run ends `cancelled`, and jobs or steps that fail
  meanwhile count as `cancelled` (stopping them is what made them fail).
- **Re-runs** (`POST …/runs/{id}/rerun`, `201` with `{}`): a completed run starts its next
  attempt, as on GitHub: the same run (ID, number, `created_at`), `run_attempt` counted up, back
  to `queued`, with `triggering_actor` whoever re-ran it (`actor` stays). It runs with the event
  payload, `GITHUB_REF`, `GITHUB_SHA` and workflow file of the first attempt (the run keeps its
  ref and sha), and with the secrets and variables of now; the executor gets
  `GITHUB_RUN_ATTEMPT`. A run that isn't completed can't be re-run (`403`, `This workflow run is
  not completed.`). Re-running takes push access, as cancelling. The attempt that ended is kept
  (conclusion, start, end, who started it): `…/runs/{id}/attempts/{n}` is the run as of that
  attempt (the latest is the run itself), with `previous_attempt_url` pointing at the one before,
  and `…/attempts/{n}/jobs` its jobs, whose logs stay readable. Re-running only failed jobs or one
  job isn't supported: act runs whole workflows. Runs from before re-runs existed kept no ref or
  sha; theirs are their head branch and head commit.

### Secrets and variables

- Repository and organisation secrets and variables, with GitHub's endpoints (environments come
  later). A repository's are for those with admin rights to it, an organisation's for its owners
  and site admins; anyone else gets `403` (`Must have admin rights to Repository.`, `Must be an
  organization owner.`, ours), without credentials `401`.
- Names follow GitHub's rules (letters, digits and `_`, not starting with a digit or `GITHUB_`),
  are case-insensitive and kept upper case. Values are at most 48 KB.
- **Secrets** come encrypted by the client, as on GitHub: a libsodium sealed box for the
  repository's or organisation's public key (`…/secrets/public-key`). Each has a key pair (X25519),
  made the first time it's asked for and kept, so clients may cache the public key. hubstitute
  opens sealed boxes with Bouncy Castle's primitives (X25519, HSalsa20, XSalsa20-Poly1305, BLAKE2b
  nonces); tests seal with libsodium itself. A value that doesn't open, or a wrong `key_id`, is a
  `422` (`Bad request - could not decrypt the secret.`, ours). Creating answers `201`, updating
  `204`. No API returns a secret's value.
- At rest, secret values and private keys are encrypted with AES-256-GCM, with the key in
  `hubstitute.actions.secret-key` (32 bytes, Base64), or, without it, a key generated into
  `secret.key` in the data directory. Losing the key loses the secrets.
- **Variables** are plain text: create (`409 Already exists - Variable already exists` for a taken
  name), get, list, update (including a rename), delete.
- **Organisation** secrets and variables have a `visibility`: `all` repositories, `private` ones,
  or `selected` ones (`selected_repository_ids`, and the `…/repositories` endpoints, which answer
  `409` without a body for other visibilities). Selected repositories must be the
  organisation's. `…/organization-secrets` and `…/organization-variables` list what a repository
  gets.
- **In a run**, the executor gets the repository's secrets and variables and those of its
  organisation that reach it; the repository's win where names clash. They're handed over when the
  run starts, with its `GITHUB_TOKEN`.

### hubstitute-executor-mock

The test controls outcomes over the admin API (§9). It installs **rules**, matched on
repository, workflow (ID or file name) and optionally dispatch inputs. A rule describes the run:

- which jobs and steps it has, and their log lines
- a delay before it moves to `in_progress` (or never, to simulate no runner)
- either a final conclusion after a delay, or a **gate**: the run stays `in_progress` until the
  test releases the gate with a conclusion

The pattern is: **gates control, polling observes.** Tests never sleep. They release gates and
wait with Awaitility until the system under test reacts.

Runs that no rule matches use a configurable default (initially: complete with `success` right
away).

### hubstitute-executor-act

Really runs workflows with nektos/act (MIT), for local environments and for anyone who wants
GitHub-like execution:

- act runs as a process next to hubstitute (the Docker image ships the binary, §11). Job
  containers are started through the container runtime's socket; act doesn't mount the socket
  into them. A Kubernetes-native variant (e.g. a Job per run) can come later.
- For each run, the executor clones the repository from hubstitute at the run's commit, on a
  branch named as the run's, and starts act there. act copies that clone into the job for
  `actions/checkout`, so the workflow sees exactly the run's commit.
- hubstitute writes the event payload and passes the run's secrets and `GITHUB_TOKEN`
  (`--secret-file`) and variables (`--var-file`), in files, never on the command line; act masks
  secrets in the log. It also passes
  `GITHUB_SERVER_URL`, `GITHUB_API_URL`, `GITHUB_REPOSITORY`, `GITHUB_RUN_ID` and
  `GITHUB_RUN_NUMBER`, pointing at itself, so API calls go to hubstitute.
- **`uses:` actions are resolved from hubstitute's own git server, then from github.com.** Every
  `owner/repo@ref` in the workflow, and in the actions it uses (remote ones, and local ones,
  `uses: ./path`, read from the run's checkout), is cloned from hubstitute at that ref (with the
  run's token, so public and the run's own repositories) and handed to act with
  `--local-repository`. act's GitHub Enterprise mode was ruled out: it forces HTTPS and the
  `/api/v3` layout. Users seed *stand-in* repositories for actions that would reach the outside
  world (cloud credentials, VPNs, notifications), and mirrors of what they want pinned. Workflow
  files stay unchanged.
  - If hubstitute hasn't the repository, **or hasn't the ref** (a partial mirror shouldn't break
    workflows; GitHub Enterprise Server uses its own repository whenever it exists), the action
    comes from the fallback server, `fallback-action-url` (default `https://github.com`), as GitHub
    Enterprise Server gets actions from github.com through GitHub Connect. The executor fetches it
    itself, anonymously, into a cache in the data directory (`actions/fallback`): a commit is
    fetched only once; branches and tags are fetched again once the repository's last fetch
    (successful or not) is older than `fallback-action-ttl` (default an hour). act is never left
    to fetch an action: it would fetch it from `GITHUB_SERVER_URL`, hubstitute.
  - An action found nowhere fails the run before act starts: every job fails in `Set up job`, its
    log naming the action (`Error: Unable to resolve action owner/repo@ref: it is not on
    hubstitute or https://github.com`), as on GitHub. act would skip it and fail later, with an
    unrelated error. `actions/checkout` is the exception: act checks out the run's repository
    without it. An empty `fallback-action-url` turns the fallback off (offline setups).
- act's `--json` output is parsed into job and step transitions and logs. Steps are numbered as
  on GitHub: `Set up job` first, the workflow's steps by their place in it, then `Complete job`.
  Steps that didn't run (their `if` was false, or an earlier step failed) are `skipped`, as on
  GitHub: act doesn't report them, so the executor takes the job's steps from the workflow (act
  reports a step by its `id`, if it has one). Unnamed steps get act's names (GitHub would prefix
  them with `Run `). Composite actions' inner steps only go into the log.
- **Artifacts and caches:** act's own artifact and cache servers are on, so
  `actions/upload-artifact` and `actions/download-artifact` (v4 to v6; tested with v4.6.2 and
  v4.3.0, and v6.0.0 of both with a multi-path artifact) and `actions/cache` (v4; tested with
  v4.3.0) work. v7 doesn't: act's artifact server rejects its `CreateArtifact` (nektos/act#6022). Each run has its own artifact server, on a
  free port, storing into the run's directory: artifacts go with the run, and the REST artifacts
  API isn't served. The cache server stores under the data directory's `actions/cache/{repository
  ID}`, so caches last between runs but aren't shared between repositories. `actions/cache` needs
  GNU `tar` in the job image, as GitHub's runners have (Alpine's BusyBox `tar` won't do). Jobs
  must reach both servers: their addresses are configurable (`artifact-server-addr`,
  `cache-server-addr`).
- **The artifact server proxy.** act signs the blob URLs it hands out with padded base64url;
  `upload-artifact` v5 and later (a newer `@azure/storage-blob`) drop the padding from the `sig`
  parameter, which act 0.2.99 rejects with an empty `401` (an empty `::error::` in the job). So
  jobs reach the artifact server through a proxy in the executor, which puts the padding back:
  it listens on the artifact server's address (`artifact-server-addr`, or what act would pick:
  loopback on Linux with the host's network and no service containers, the host's outbound
  address otherwise), act's server listens on `127.0.0.1`, and act tells jobs the proxy's URL
  (`ACTIONS_RUNTIME_URL`). The proxy points the signed URLs in act's responses back at itself
  (act doesn't sign the host). TODO: remove the proxy once act accepts unpadded signatures in a
  release (nektos/act#6021; fix proposed in nektos/act#6099).
- **`concurrency.queue`.** act 0.2.99 checks workflows against its own schema, which doesn't
  know `concurrency.queue` yet, and runs no job of a workflow that has one. The executor takes it
  out of the checked-out workflow before act reads it (the whole `concurrency` if `queue` is all
  it has), at the top level and in jobs, removing only those lines of a block mapping; a flow
  mapping is left as it is. Nothing is lost: hubstitute doesn't queue runs by concurrency group.
  TODO: remove once act accepts it in a release (nektos/act#6095; fix proposed in
  nektos/act#6096).
- **The server's host name in jobs.** `@actions/artifact` (behind `upload-artifact` v4 and
  later) takes any server other than `github.com`, `*.ghe.com` and `*.localhost` for GitHub
  Enterprise Server and refuses to run. So, unless `server-url` says otherwise, jobs see
  hubstitute as `hubstitute.localhost` (`server-host-alias`; empty to keep the external URL's
  host) in `GITHUB_SERVER_URL` and `GITHUB_API_URL`.
  - git and curl (so `actions/checkout` with a `ref`, which act doesn't serve from its own copy)
    resolve every `*.localhost` name to loopback themselves, as RFC 6761 allows, and never read
    `/etc/hosts`. So where the jobs share the executor's network (Linux, the host's network, no
    service containers, and a container runtime on a local socket or a loopback address, as the
    Docker-in-Docker sidecar in the Kubernetes pod), every client reaches the alias on loopback:
    `/etc/hosts` maps it to `127.0.0.1`, and the URL's port is the external URL's if hubstitute
    answers there (`/_hubstitute/health/liveness`; e.g. the external URL is the pod's own port).
    Otherwise the executor forwards TCP from loopback (`127.0.0.1`, and `::1` if it can) to the
    external URL, at the external URL's port if it can listen there (not taken, not privileged),
    else at a free port, which then shows in `GITHUB_SERVER_URL`. This also covers jobs in a
    `container:`, to which act passes no `/etc/hosts` entry.
  - Elsewhere (a `network`, service containers, a remote container runtime) the job containers'
    `/etc/hosts` maps the alias to the external URL's host's address, which Node.js-based actions
    read but git and curl don't. Workflows that use git or curl against hubstitute there need
    `server-url`, with a host jobs reach (not `*.localhost`, unless hubstitute answers at that
    port on the jobs' loopback). A rootless Docker daemon's host network isn't the host's either,
    though its socket is local: set `server-url` there too.
- Cancelling sends act `SIGTERM`, upon which it stops and removes its containers.
- Runner images are pinned and configurable: `hubstitute.executor.act.platforms` maps `runs-on`
  labels to images. `binary`, `pull`, `network`, `docker-host`, `server-url` (where jobs reach
  hubstitute, if not at its external URL), `server-host-alias`, `artifact-server-addr`,
  `cache-server-addr`, `fallback-action-url` and `fallback-action-ttl` are set under the same
  prefix.

## 9. Admin API (`/_hubstitute`)

These are hubstitute-specific endpoints for things GitHub has no API for. Only admins may call
them. Users, organisations, repositories and tokens are **not** here: they use the GitHub-shaped
endpoints from §5.

- **GitHub Apps:** register apps and install them (§5, "GitHub Apps").
- **Executor control:** each executor contributes its own endpoints under
  `/_hubstitute/executors/{id}/...`, e.g. executor-mock's rules and gates.
- **Rate-limit simulation:** set `remaining` and `reset` per user or token, then observe the
  client's back-off. When the limit is exhausted, GitHub's 403/429 responses and headers are
  returned.
- **Fault injection:** make the next N requests matching a method and path pattern fail with a
  given status, or add latency.
- **Reset:** wipe all state, between test classes or for a fresh local environment.
- **Request journal (maybe):** list received requests, so tests can assert on calls that leave no
  state behind. To be decided while building it. Asserting on state is preferred.

Test control goes through HTTP rather than Java objects, so it works identically whether
hubstitute runs in a container, in Kubernetes or, later, in-process.

### Web UI

The web UI is a single-page app at `/_hubstitute/ui/`: like the admin API, under a path no
GitHub URL has. (`/app` would clash with GitHub's `GET /app`.) Its pages have their own scheme
(`/_hubstitute/ui/repos/{owner}/{repo}/issues/1`, …), not GitHub's.

- **What it does:** repositories (list, create, browse and edit files at any branch), issues
  (list, open, comment, close, reopen), pull requests (open, comment, merge, close), Actions
  (runs and their jobs, steps and logs; dispatch; cancel; re-run, and earlier attempts), organisations (list; site admins
  create them) and tokens (create). Everything goes through the GitHub API with the user's
  access token, so the UI can do only what the API can. Issue and pull request bodies and
  comments are Markdown, rendered as GitHub-flavoured Markdown (tables, task lists, autolinks;
  line breaks kept, as GitHub does in comments) with `react-markdown`; raw HTML is shown as text.
  Links to hubstitute (under `hubstitute.external-url`) open the UI's page for them, by GitHub's
  web paths (`/{owner}/{repo}`, `/issues/{n}`, `/pull/{n}`, `/actions/runs/{id}`, `/tree/…`,
  `/blob/…`, `/orgs/{org}`, and their sub-pages) and the API's (`/repos/{owner}/{repo}/issues/{n}`,
  …).
  So do links to github.com, for repositories and organisations hubstitute has (the UI checks with
  the API, and keeps the github.com link until it knows), unless `hubstitute.ui.github-com-links`
  is `false`: tools that don't know they talk to an emulator write github.com URLs. A link keeps
  its text, and its original URL is its title; paths without a UI page (`/commit/{sha}`, …) and
  other hosts keep their link. The UI learns the external URL from its `config.json`.
- **Logging in:** OIDC authorization code flow with PKCE, in the browser (oidc-client-ts), against
  `hubstitute.ui.issuer-uri` (by default the API's issuer), with the public client
  `hubstitute.ui.client-id`. The UI learns both from `/_hubstitute/ui/config.json`. The
  provider's client needs the UI's own address, `<origin>/_hubstitute/ui/*`, as redirect and
  post-logout redirect URI. Every page needs a logged-in user: there's no anonymous browsing.
  Browsers only do PKCE's crypto on secure origins, so the UI must be served over https or from
  localhost (`*.localhost` included).
- **An issue's runs:** the issue and pull request pages list the runs their events triggered
  (`issues`, `issue_comment`, `pull_request`), old ones included, linked to the run pages. GitHub's
  API can't answer that (a run doesn't say which issue it's about), so it's hubstitute's own
  endpoint: `GET /_hubstitute/ui/api/repos/{owner}/{repo}/issues/{number}/runs`, newest first,
  paginated and shaped as `GET …/actions/runs`. Unlike the rest of `/_hubstitute`, it's for
  anyone who can read the repository (others get `404`, as for the repository).
- **Other origins:** the UI may be opened on another origin than the external URL (e.g.
  `hubstitute.localhost` in front of a plain-http `github.localtest.me`). Its API calls are
  same-origin, but log downloads redirect to the external URL, as GitHub's redirect to its storage.
  So those signed URLs (`/_hubstitute/logs/…`, `/_hubstitute/release-assets/…`) allow any origin,
  without credentials: the token in the URL is the credential. The API itself sends no CORS
  headers.
- **Caching:** the assets have content hashes in their names, and are `Cache-Control:
  max-age=31536000, public, immutable`. Everything else (index.html, config.json) is
  `no-cache`, revalidated with `Last-Modified`. The UI's own pages (paths without a file
  extension) are index.html; a missing file is a 404.
- **Build:** `hubstitute-ui` runs `npm ci` and `npm run build` (type check, Vite) through the
  frontend-maven-plugin, with a pinned Node downloaded into the module. The jar holds the files
  under `hubstitute-ui/`, and the server depends on it. `npm run dev` serves the UI with hot
  reloading, proxying everything else to a hubstitute on port 8080.

The Spring Boot Actuator base path is also `/_hubstitute`, so management endpoints can't clash
with GitHub paths such as `/{owner}/{repo}.git` (GitHub logins can't start with `_`). Only health
is exposed: `/_hubstitute/health`, plus `/liveness` and `/readiness` for Kubernetes probes. Unlike
the rest of the admin API, health stays anonymous.

## 10. Testing strategy

Same philosophy as the rest of the code: **integration tests, almost 100 % coverage, almost no
unit tests, no mocks at all.** Every regression must be caught by a test.

- **Harness:** tests start the real Spring Boot application on a free port, against PostgreSQL
  (Testcontainers) and an in-process mock-oauth2-server. They talk to it only over HTTP and git.
  The port is picked before the context starts, so `hubstitute.external-url` can name it and
  tests can tell external URLs from the request's host (they call `127.0.0.1`, URLs say
  `localhost`).
- **Real clients:** tests use real GitHub clients, e.g. `hub4j/github-api`. They use JGit (and the
  `git` CLI in a container for a few smoke tests) for clone and push. A few `gh` CLI smoke tests
  run in a container. If a real client can't use an endpoint, it isn't compatible, whatever the
  JSON looks like.
- **Spec validation** of every response, plus the operation-coverage check (§4). A servlet
  filter in the test configuration validates each response against the trimmed spec; a JUnit
  extension fails the test on a violation. Operations answered with a 2xx (or a 3xx) are recorded in
  `target/exercised-operations.txt`, and `OperationCoverageIT` (Failsafe, so it runs after the
  whole Surefire suite) checks that the list covers `openapi/operations.txt`. When running a
  subset of tests, pass `-DskipITs`.
- **Banned dependencies:** Mockito, WireMock and similar are banned through the Maven Enforcer
  plugin.
- **Where the suite lives:** in `hubstitute-server`, the module that has the whole application.
  It can't live in `hubstitute-core`: putting an executor on core's test classpath would make a
  dependency cycle. Tests that need the packaged jar or the Docker image are `*IT` classes, run by
  Failsafe after `package`. All others run with Surefire.
- **Coverage:** JaCoCo, with a high minimum enforced in the build (and so in CI): 95 % of lines
  and 90 % of branches, over all modules together. The `jacoco-maven-plugin` can only check one
  module's own tests, and most code here is tested from another module. So `hubstitute-coverage`
  runs JaCoCo's Ant task, which aggregates every module's data, writes the report and enforces
  the gate. Excluded: generated DTOs, and the application class (it only holds `main()`, which
  the Docker image test runs out of process). A JaCoCo summary is posted on pull requests.
- **Formatting:** Spotless with google-java-format, checked during `verify`. Run
  `mvn spotless:apply` to fix.
- **Executor tests:** executor-mock is covered by the main suite. executor-act has its own suite
  running tiny workflows on a Node.js Alpine image, so it stays fast and has no network
  dependency beyond pinned images, the pinned act release (downloaded once, checked against its
  SHA-256) and, for the artifacts and caches test, GitHub's `actions/upload-artifact`,
  `download-artifact` and `cache` at pinned commits (fetched once, seeded as mirrors) and
  Alpine's `tar` package. It's
  a second Surefire execution in `hubstitute-server`: only it has executor-act on the classpath,
  so the main suite runs without an executor (runs stay `queued`). Each execution records its
  exercised operations in its own file, and `OperationCoverageIT` reads both. Redirects count
  as exercised too: some operations only answer with one. The act tests skip themselves without
  act on the classpath, and the queued-run tests with it, so `-Dtest=…` works for either.
- **UI tests:** Playwright drives the web UI in a real Chromium, with a real Keycloak (the demo
  realm), both Testcontainers on one container network. The browser runs in Playwright's image
  (`run-server`), the Java client in the test. It reaches hubstitute through Testcontainers'
  host port forwarding, and Keycloak by its network alias, which is the issuer; hubstitute
  fetches Keycloak's keys through the mapped port (`jwk-set-uri`). Each test makes its own
  Keycloak users through Keycloak's admin API, logs in on Keycloak's login page, and checks what
  the UI did through the API too. The API responses the UI gets are validated like any other.
  Chromium is told to treat the UI's origin as secure, since it's neither https nor localhost.
- **Contract tests against real github.com:** later (§13).

## 11. Packaging and deployment

- **Docker image** (`hubstitute-server/Dockerfile`): built from the jar that `mvn package`
  produces, split into Spring Boot's layers, on `eclipse-temurin:27-jre`, running as a non-root
  user with a writable home (JGit and act keep files there). It ships the act binary (a pinned
  release, checked against its SHA-256, for amd64 and arm64) and the executors' jars under
  `/app/executors/{id}`. `HUBSTITUTE_EXECUTOR` (`none`, the default, or `act`) picks which one
  Spring Boot's `PropertiesLauncher` puts on the classpath (`LOADER_PATH`), so "exactly one" (§8)
  still holds. executor-mock joins once it exists. `DockerImageIT` checks the default image, and
  `DockerImageActIT` runs a workflow with act in a Docker-in-Docker container next to it, as in the
  Kubernetes pod.
- **Configuration:** Spring Boot properties and environment variables: database, data directory,
  external URL, OIDC settings, the Actions secret key, executor settings.
- **Quickstart:** a compose file with hubstitute, PostgreSQL and mock-oauth2-server.
- **Kubernetes:** a Helm chart, `deploy/helm/hubstitute`: hubstitute with a PVC for its data
  directory, PostgreSQL (bundled for local use, or external), optionally mock-oauth2-server as a
  development OIDC provider, and, for executor-act, a privileged Docker-in-Docker native sidecar
  as the jobs' container runtime. Jobs leave through the pod, with its DNS servers and search
  domains, so they reach cluster services by name. `deploy/kind/quickstart.sh` (with
  `deploy/kind/README.md`) brings it up on kind, seeds a repository whose workflow calls a service
  in another namespace by its cluster DNS name, and runs it. It's run by hand, not by `mvn
  verify`.

## 12. Implementation phases

Each phase is meant to be **one reviewable pull request**, roughly up to 2,000–3,000 changed
lines including tests. A phase that grows beyond that is split. Every phase ends with a green
build, the coverage gate passing, and the "done when" items demonstrated by tests.

### Phase 0: Skeleton and build

- Maven multi-module layout (`core`, `executor-mock`, `executor-act`, `server`). The executors
  are empty for now.
- Java 27, Spring Boot. A health endpoint.
- Build tooling: formatting (Spotless with google-java-format), Maven Enforcer with the
  banned mocking libraries, JaCoCo with a coverage gate.
- GitHub Actions CI: build, test, coverage report on pull requests.
- Dockerfile for `hubstitute-server`.
- The vendored OpenAPI spec with its MIT notice, and the trimming and code generation pipeline,
  with an empty or one-entry operation list.

**Done when:** a test starts the Docker image and gets `200` from the health endpoint, CI is
green, and code generation produces DTOs for the listed operation.

**Review focus:** module boundaries, build conventions, CI.

**Status:** done. The operation list holds `users/get-authenticated`, the first operation phase 1
implements. Two build-only modules were added (`hubstitute-openapi-trimmer`,
`hubstitute-coverage`, see §3), and the integration suite lives in `hubstitute-server` (§10).

### Phase 1: Persistence, auth and users

- Ebean and Liquibase on PostgreSQL.
- The test harness: PostgreSQL in Testcontainers, in-process mock-oauth2-server, the app on a
  random port, response validation against the spec.
- OIDC JWT validation, just-in-time users, admins from the configured role.
- `GET /user`, `GET /users/{username}`.
- Common API behaviour: error format, API version handling, request IDs, external URL rendering.
- A compose file with mock-oauth2-server.

**Done when:** a JWT creates a user on first use, `hub4j/github-api` reads `GET /user`, admin
detection works, and invalid or expired tokens are rejected with GitHub's error shape.

**Review focus:** the auth model, the schema conventions, the shared API plumbing everything else
builds on.

**Status:** done. The H2 profile moved out of scope (§1, §13). `compose.yaml` at the repository
root is the quickstart (README).

### Phase 2: Tokens and organisations

- `POST /authorizations`, `POST`/`DELETE /admin/users/{username}/authorizations`.
- `POST /admin/users`, `POST /admin/organizations`, `GET /orgs/{org}`, minimal membership.
- hubstitute token authentication on all endpoints.

**Done when:** the full bootstrap flow (§5) works with a real client.

**Status:** done. Rate limits moved to phase 9. The GHES-only endpoints brought in GitHub
Enterprise Server's description (§4). Minimal membership is `GET`/`PUT`/`DELETE
/orgs/{org}/memberships/{username}` and `GET /orgs/{org}/members/{username}`.

### Phase 3: Repositories and git hosting

- Repository create, get, update and delete, for users and organisations. Visibility rules.
- JGit bare repository storage and the consistency rules (§6).
- Smart HTTP clone, fetch and push with token authentication.
- Branches and tags endpoints.

**Done when:** a test creates a repository through the API, pushes a local JGit repository into
it, clones it back, and lists its branches and tags through the API. Private repositories return
`404` to strangers.

**Status:** done. The repository rules are in §5 ("Repositories (v1)"), the transport's in §7.
Repository counts on users and organisations are real now. `GitHostingTest` is the "done when".

### Phase 4: Contents, Git Data and compare

- Contents: get, create/update, delete.
- Git Data: blobs, trees and commits (create and get); refs (get, list, create, update, delete).
- Compare.

**Done when:** the classic "create blob → tree → commit → move ref" flow works through
`hub4j/github-api`, the result can be cloned over git, and stale ref updates fail as they do on
GitHub.

**Status:** done. The rules are in §7 ("Contents, Git Data and compare (v1)"). `GitDataFlowTest`
is the "done when".

### Phase 5: Issues and comments

- Issue create, get, list and update (including closing). Comments.
- Issue numbers per repository, a sequence shared with pull requests (as on GitHub).

**Done when:** these endpoints work through a real client, including list filters and pagination
with `Link` headers.

**Status:** done. The rules are in §5 ("Issues (v1)"). Besides create and list, comments can be
read, edited and deleted, which `hub4j/github-api` needs for its comment objects.
`IssuesClientTest` is the "done when".

### Phase 6: Pull requests

- Pull request create, get, list and update.
- Mergeability.
- Merge with the merge, squash and rebase methods, and `GET …/merge`.
- Head and base SHA bookkeeping (§6).

**Done when:** a pull request created from a pushed branch can be merged through the API by each
method, the merged result is visible over git, and conflicting pull requests report
non-mergeable and refuse to merge.

**Status:** done. The rules are in §5 ("Pull requests (v1)"). `PullRequestsClientTest` is the
"done when".

### Phase 7: Actions core and executor-act

- Workflow discovery, and workflow lookup by ID and file name.
- `workflow_dispatch`, runs (with filters), jobs, logs, cancel. The run state machine.
- The Executor SPI and ServiceLoader lookup (none / one / many).
- executor-act: act next to hubstitute, event payload and environment, per-run `GITHUB_TOKEN`.
- Action resolution from hubstitute's git server, including stand-in actions.
- Parsing act's output into job and step transitions and logs. Cancellation.

Real execution comes first, so that the SPI and the run state machine are shaped by a real
executor rather than by a test double. Until executor-mock arrives (phase 8), tests can't hold a
run at a step: they dispatch tiny workflows and observe the outcome with Awaitility.

**Done when:** a tiny workflow that checks out its repository, runs a local stand-in action, and
calls the hubstitute API with `GITHUB_TOKEN` completes with the right conclusion and logs, seen
through the runs, jobs and logs API. A failing step produces `failure`, and a cancelled run ends
`cancelled`. Without an executor, the run stays `queued`.

**Status:** done. The rules are in §8 ("Actions (v1)", "hubstitute-executor-act") and §5
("Workflow tokens"). `ActRunsTest` is the "done when"; `WorkflowRunsTest` shows runs staying
queued without an executor. The many-executors startup failure gets its test in phase 8, when
there's a second executor.

### Phase 8: executor-mock

- executor-mock: rules, gates and defaults, over `/_hubstitute/executors/mock/...`.

**Done when:** a test dispatches a workflow, holds the run with a gate, observes `in_progress`,
releases it with `failure`, and sees the final state through the runs API. With two executors
(act and mock) on the classpath, startup fails.

### Phase 9: Fault injection and rate limits

- Admin API fault injection (status codes, latency) on request patterns.
- The admin API's rate-limit simulation and reset, with counting. (`GET /rate_limit` and the
  headers, with fixed limits, came first: §4.)
- Optionally, the request journal.

**Done when:** a client's retry behaviour can be driven deterministically from a test, and a
client gets GitHub's rate-limit responses when the admin API exhausts its quota.

### Phase 10: Packaging for local environments

- The Docker image with executor selection through an environment variable.
- Compose quickstart, and Kubernetes manifests or a Helm chart for kind and k3d.
- Documentation: seeding a local environment (users, organisations, repositories, pushing
  existing clones, action mirrors and stand-ins).

**Done when:** a documented quickstart brings up hubstitute on kind with act execution, and runs
a seeded workflow end to end.

**Status:** the image's executor selection, the Helm chart and the kind quickstart are done
(§11), ahead of phases 8 and 9. Left: executor-mock in the image, once it exists.

### Phase 11: Web UI

- The web UI (§9, "Web UI"): repositories, files, issues, pull requests, Actions, organisations
  and tokens, logging in with the OIDC provider.
- The lists it needs: `GET /user/repos`, `GET /orgs/{org}/repos`, `GET /user/orgs`.
- Keycloak in the compose quickstart, with a demo realm.

**Done when:** browser tests log in on Keycloak's page, create a repository and edit a file, open,
comment on and close an issue, open and merge a pull request, run and cancel a workflow, create
an organisation and a token.

**Status:** done.

## 13. Later

- `hubstitute-junit`: a JUnit 5 extension that starts hubstitute in-process (probably in an
  isolated classloader, so its dependencies don't clash with the test's) or as a container, plus
  a typed client for the admin API.
- Contract tests that run the same scenarios against real github.com and compare response
  shapes. We first need to investigate how GitHub's terms and API handle this.
- Choosing an executor per workflow. A Kubernetes-native
  act executor.
- Reviews, commit statuses, check runs, collaborators. Release notes generation.
- Webhooks, GitHub App manifests and user-to-server tokens, GraphQL, SSH transport.
- In the web UI: anonymous browsing of public repositories, code review
  (diffs, review comments), settings (secrets, variables, labels, members).
- Databases other than PostgreSQL, starting with H2, and running the suite against each.
- Serving avatars (`/_hubstitute/avatars/...`).

## 14. Open questions

- **Licence.** Not chosen yet. Until it is, the repository has no licence file, and the vendored
  OpenAPI spec keeps its own MIT notice.
- **Dependency update bot.** Renovate or Dependabot.
- **New Java releases.** When a dependency (e.g. something ASM-based) doesn't support the newest
  Java yet, do we wait to upgrade, or compile with `--release` at the previous version until it
  does?
- **Request journal.** In or out (§9)?
- **GHES path prefix.** GHES serves the API under `/api/v3`, and some clients (`gh` with a
  custom host, act) assume that layout for anything that isn't `api.github.com`. Do we serve
  both, or only the `api.github.com` layout? To be settled when the `gh` smoke tests arrive.
