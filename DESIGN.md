# hubstitute: design

How hubstitute works and why. Where it says nothing, hubstitute does what GitHub documents; where
GitHub's docs are silent too, the test covering the case documents the choice. What's next:
[ROADMAP.md](ROADMAP.md).

## 1. Scope

A clean-room, self-hostable emulator of the GitHub REST API in Java, with real state, for two uses:

1. **Integration tests** of software that calls GitHub: it talks to hubstitute through its normal
   client, the test asserts on the resulting state and controls run outcomes, rate limits and
   failures.
2. **Local development environments**: a multi-repository stack whose services and pipelines open
   pull requests, dispatch workflows and wait for runs, on a laptop (kind, k3d), with hubstitute
   playing GitHub and really running workflows.

**Goals:** wire compatibility for what's implemented (paths, verbs, status codes, headers, JSON,
errors), so existing clients work unchanged; durable state; real git; deterministic test control
over HTTP; real workflow execution with act; a web UI of its own (not a copy of GitHub's).

**Non-goals:** GraphQL, webhooks, SSH, more than one instance on the same data, being a GitHub for
people to work in, databases other than PostgreSQL (for now; the SQL stays portable).

## 2. Clean room

Allowed: GitHub's public docs, its MIT-licensed OpenAPI description (vendored with its notice),
behaviour observed against the real API, and open-source *client* libraries as test dependencies.
Not allowed: code, schemas or fixtures from other GitHub emulators, mock servers or
reimplementations (Gitea, Forgejo included), whatever their licence; non-public GitHub material.

## 3. Architecture

```
hubstitute-core            REST API, domain, persistence, git, auth, Executor SPI, admin API
hubstitute-executor-act    runs workflows with nektos/act
hubstitute-executor-mock   (planned) run outcomes controlled by tests over the admin API
hubstitute-ui              web UI (React, TypeScript, Vite), a jar of static files
hubstitute-server          the Spring Boot application and Docker image; the integration suite
hubstitute-openapi-trimmer build only: trims the vendored description before code generation
hubstitute-coverage        build only: aggregates JaCoCo data of all modules, enforces the gate
```

One Maven build on the latest Java (27) and Spring Boot. Spring MVC on virtual threads, not
WebFlux: JGit and JDBC block, and virtual threads make that cheap. Ebean on PostgreSQL, schema by
Liquibase, git by JGit. Executors are found with `ServiceLoader` and never touch the database.

## 4. REST API

- **The spec drives the code.** The `api.github.com` description is vendored, pinned to a commit
  (`openapi/`), plus GitHub Enterprise Server's for the GHES-only bootstrap endpoints (site-admin
  users and organisations, impersonation tokens, OAuth Authorizations). `operations.txt` and
  `operations-ghes.txt` list the implemented `operationId`s; the trimmer keeps those operations
  and what they reference, and openapi-generator makes Jackson 3 records from them (models only,
  GHES ones in their own package, nothing checked in). Controllers return concrete records, never
  `oneOf` interfaces: the spec's discriminators aren't reliable. Required nullable properties are
  written as `null`, others only when set.
- **Tests validate every response** against the operation's schema, and check that every listed
  operation is exercised. The test copy relaxes overlapping `oneOf`s to `anyOf` (GitHub's own
  values would fail them) and validates an `allOf` as one schema.
- **API version:** one behaviour, the vendored spec's (`2026-03-10`); `2022-11-28` is accepted too,
  because `gh` and Octokit pin it. No header means the latest; other versions are `400`.
- **Common behaviour:** GitHub's error bodies (`status` as a string, as observed); request bodies
  are JSON whatever the `Content-Type` (`curl -d`); responses are always JSON; `per_page`/`page`
  with `Link` headers; `X-GitHub-Request-Id` in GitHub's shape, also in the log MDC; unknown paths
  and methods `404`.
- **Rate limits:** the headers and `GET /rate_limit` with GitHub's documented limits, which never
  run out and count nothing until the admin API simulates them.
- **URLs** are built from `hubstitute.external-url`, never the request's `Host`, in
  `api.github.com`'s layout (no `/api/v3`). `html_url`s are GitHub's web paths on the same host
  (`{external-url}/{owner}/{repo}/pull/3`), which redirect to the web UI's page (section 9).
  Numeric IDs come from sequences; `node_id` is base64 of GitHub's legacy `04:User42` form.

## 5. Identity and access

hubstitute has no passwords or login pages: identity comes from an OIDC provider. It keeps only
GitHub's side: logins, IDs, organisations, memberships, tokens.

- **Credentials**, on every endpoint, as `Bearer` or `token`:
  - OIDC JWTs, checked against the issuer's keys (or `jwk-set-uri`, when the issuer URL isn't
    reachable from hubstitute).
  - hubstitute tokens: `gho_…`, shown once, stored as SHA-256. Anything with a GitHub token prefix
    is one; unknown ones are `401`. A token acts as its user.
  - GitHub App JWTs and installation tokens (below).

  Other schemes are ignored (anonymous, as observed on GitHub). Anonymous requests read public
  resources only.
- **Users appear on their first JWT**, keyed by (`iss`, `sub`), login from a claim (default
  `preferred_username`; a change renames the user). Name, email and the admin flag are refreshed
  from every JWT. Logins are unique ignoring case; users and organisations share one `account`
  table, as they share GitHub's ID space. A user a site admin created is claimed by the first JWT
  with that login.
- **Site admins** carry a configured role (`realm_access.roles` contains `hubstitute-admin` by
  default; a specific role, since IdPs add default roles to every token). They may use
  `/admin/...` and `/_hubstitute/...`.
- **Bootstrap** is GitHub-shaped, from GHES: `POST /admin/users`, `POST /admin/organizations`,
  `POST /admin/users/{u}/authorizations` (always a new token: only hashes are kept), and
  `POST /authorizations` for the caller's own token (no OAuth apps: client IDs are ignored).
- **Organisations:** owners and site admins manage memberships; memberships are active at once (no
  invitations, as nothing sends email).
- **Repository access:** owners have admin rights on their repositories; an organisation's owners
  admin and its members write (and may create repositories); site admins admin everywhere; public
  repositories are readable by anyone. No access means `404`. There are no outside collaborators
  or teams. Token scopes are echoed, not enforced.
- **Workflow tokens** (`ghs_…`): one per run, revoked when it completes. They act as the run's
  actor (hubstitute has no `github-actions[bot]`), with write access to the run's repository and
  read access to public ones, nothing else. What they do triggers no workflows.
- **GitHub Apps** are registered and installed over the admin API (GitHub does it in its web UI),
  with a generated key pair unless a public key is given. App JWTs follow GitHub's rules (RS256,
  `iss` the ID or client ID, at most ten minutes). Installation tokens (`ghs_…`, an hour) act as
  the app's `slug[bot]` account and may be narrowed. Their permissions map onto one repository
  role (`administration: write` admin, other writes push, else read). Unlike workflow tokens,
  their events trigger workflows.

## 6. Domain

- **Repositories:** default branch `main`; the first branch pushed into an empty repository
  becomes the default. Names ending in `.git` are refused (clone URLs may drop it). Renames don't
  redirect. No templates, SHA-256 repositories, forks, stars, topics, languages, Pages or branch
  protection; such settings are refused or constant, other settings are stored and returned.
- **Issues:** per-repository numbers from a counter column, shared with pull requests; counts
  (comments, open issues) kept by update statements, so commenting never conflicts with editing.
  Authors may change their own issues and comments; anyone else needs push access (there's no
  triage role), and without it assignees and labels in a request are dropped, as GitHub
  documents. Not modelled: milestones, issue types, sub-issues, locking, reactions, the timeline;
  filters on them match nothing.
- **Pull requests** are issues plus a row with branches, draft and merge facts. No forks: head and
  base are branches of the same repository, so opening one takes push access. Open pull requests
  read their branches from git; closing or merging records the SHAs. Mergeability is computed on
  read without a working tree (merged trees are written, no commits or refs). Merging: `merge`
  always makes a merge commit, `squash` one commit authored by the pull request's author, `rebase`
  replays like `git rebase`; the base moves by compare-and-swap. Not modelled: reviews, requested
  reviewers, auto-merge, `diff`/`patch`, the commits and files lists; deleting or pushing branches
  doesn't close or merge pull requests.
- **Labels:** unique per repository ignoring case, colours lower-case hex; no default labels.
  Unknown labels are created when applied, as on GitHub. Each change is an `issues`
  `labeled`/`unlabeled` event.
- **Releases:** publishing creates a missing tag at `target_commitish`; deleting keeps the tag.
  Drafts are visible with push access only. Uploads go to hubstitute itself (not
  `uploads.github.com`); downloads redirect to `/_hubstitute/release-assets/{id}/{token}`, where
  the random token is the credential, like GitHub's signed URLs. Asset files live in the
  repository's directory. No release notes generation.

## 7. Persistence and git

- **Database:** Ebean with portable SQL; Liquibase XML changelogs own the schema, and
  `SchemaTest` compares Ebean's generated DDL with the migrated schema so they can't drift.
  Transactions are Spring's. Keys are UUIDs, except where the API exposes integer IDs (sequences);
  `version` (optimistic locking) and timestamps are `Instant`s.
- **Git:** bare repositories under `{data-dir}/repositories/{id}.git`, keyed by ID so renames move
  nothing.
- **Consistency:** refs live only in git, never cached; the database stores SHAs only as
  historical facts. Ref updates are compare-and-swap. Creation rolls back the directory with the
  transaction; deletion removes the row first and the directory after commit, and a startup sweep
  removes directories without a row.
- **Transport:** smart HTTP only (JGit's `GitFilter` behind an access check), at
  `{external-url}/{owner}/{repo}[.git]`, with a token as Basic password or username. Without
  credentials, `401` with a challenge so git asks; with them, unreadable repositories are `404`
  and pushes without write access `403`. Force pushes and branch deletion are allowed.
- **Contents, Git Data, commits, compare** work on the same repositories, so the API and pushes
  always agree. Objects may be created in empty repositories. Commits by the caller default to
  `{login}@users.noreply.localhost`; signatures are stored, never verified. Contents changes are
  one compare-and-swap commit each. Limits follow GitHub's docs (250 commits and 300 files in a
  compare, 300 files in a commit). No raw downloads or `diff`/`patch` media types.

## 8. Actions

- **Model** (core; executors hold no state): workflows are the `.yml`/`.yaml` files in
  `.github/workflows` on the default branch, with stable IDs, kept as `deleted` when their file
  goes. Runs follow GitHub's lifecycle and are numbered per workflow; jobs and steps come from the
  executor; logs are plain text per job, downloaded through a signed `/_hubstitute/logs/...` URL.
  Executor reports drive the state machine, one transaction each; reports for completed runs are
  ignored, so a run never moves back.
- **Triggers:** `workflow_dispatch` (inputs checked against the workflow at that ref); `issues`
  and `issue_comment` (on the default branch's latest commit); `push` from every ref change (git,
  the Contents and refs APIs, merges, release tags), with the pushed commit's workflows and
  GitHub's branch, tag and path filters; `pull_request` (`opened`, `synchronize`, `reopened`,
  `edited`, `closed`), which runs on `refs/pull/N/merge`, a merge commit hubstitute keeps up to
  date (none, and no run, on conflicts). Payloads are GitHub's webhook payloads. Deleting a ref runs
  nothing. `pull_request_target` isn't modelled.
- **Actions permissions** of a repository, for its admins: `enabled` (new repositories have it)
  and `allowed_actions` and `sha_pinning_required`, which are stored and returned but not enforced.
  While Actions is disabled, events start no runs: they're dropped where every event becomes runs,
  so enabling Actions again runs nothing for them. Dispatches and re-runs are `422`, "Actions has
  been disabled for this repository." (GitHub's message for a disabled account, worded for a
  repository). Runs that exist go on, and may be cancelled; GitHub's docs don't say. No
  organisation-level permissions.
- **Display titles:** `run-name` is evaluated with the part of GitHub's expression language it
  needs (the `github` and `inputs` contexts, operators, `format`, `contains`, `startsWith`,
  `endsWith`, `toJSON`); a title that fails to evaluate falls back to the event's default.
- **Cancel and re-run:** cancelling a queued run completes it at once; otherwise the executor stops
  it, and whatever fails meanwhile counts as `cancelled`. Re-running a completed run starts its
  next attempt with the first attempt's payload, ref, SHA and workflow file, and today's secrets;
  earlier attempts stay readable. Whole runs only: act can't re-run single jobs.
- **Secrets and variables** of repositories and organisations (no environments): secrets arrive
  sealed for a per-owner X25519 key, as on GitHub, are opened with Bouncy Castle, and are stored
  AES-256-GCM-encrypted with `hubstitute.actions.secret-key` (generated into the data directory if
  unset; losing it loses the secrets). A run gets its repository's and the organisation's that
  reach it, the repository's winning.
- **Executor SPI:** an executor gets the workflow, payload, SHA, token, secrets and URLs, and
  reports transitions and logs through a callback. Exactly one on the classpath is used; with
  none, runs stay `queued` (what GitHub does without a runner); with several, startup fails.

### executor-act

- act runs as a process next to hubstitute, starting job containers through the container
  runtime's socket. Per run, the executor clones the repository at the run's commit, writes the
  payload, secrets and variables to files (never the command line), and points `GITHUB_*` at
  hubstitute. act's `--json` output becomes transitions and logs. Steps are numbered as on GitHub
  (`Set up job` first), and those act doesn't report (an `if` false, an earlier failure) are
  taken from the workflow as `skipped`. Cancelling sends act `SIGTERM`.
- **Actions** come from hubstitute's git server (stand-ins and mirrors seeded there win), then from
  `fallback-action-url` (github.com by default; empty for offline), as GHES does with GitHub
  Connect, also when hubstitute has the repository but not the ref. The executor resolves every
  `uses:` itself, local composite actions included, and hands act the clones: act would fetch from
  `GITHUB_SERVER_URL`, hubstitute. Fallback fetches are cached in the data directory (commits
  forever, branches and tags for `fallback-action-ttl`, an hour). An action found nowhere fails
  every job in `Set up job`, naming it; `actions/checkout` is left to act.
- **Artifacts and caches:** act's own servers, per run (artifacts go with the run; no REST
  artifacts API) and per repository under the data directory (caches). `upload-artifact` and
  `download-artifact` v4–v6 and `cache` v4 work; v7 doesn't (nektos/act#6022).
- **Workarounds for act 0.2.99**, to drop once act releases the fixes: a proxy in front of the
  artifact server that re-pads the base64url signatures newer `upload-artifact` sends
  (nektos/act#6021, #6099); stripping `concurrency.queue`, which act's schema rejects
  (nektos/act#6095, #6096).
- **Host name:** `@actions/artifact` treats any server but `github.com`, `*.ghe.com` and
  `*.localhost` as GHES, so jobs see hubstitute as `hubstitute.localhost` (`server-host-alias`)
  unless `server-url` is set. git and curl resolve `*.localhost` to loopback themselves, ignoring
  `/etc/hosts`; so when jobs share the executor's network (Linux, host network, no service
  containers, a local or loopback container runtime, as the DinD sidecar), the executor makes the
  alias answer on loopback: at the external URL's port if hubstitute is there, else through a TCP
  forwarder. Elsewhere `/etc/hosts` maps the alias (enough for Node.js), and git or curl need
  `server-url`.
- Settings under `hubstitute.executor.act.`: `binary`, `platforms` (`runs-on` labels to pinned
  images), `pull`, `network`, `docker-host`, `server-url`, `server-host-alias`,
  `artifact-server-addr`, `cache-server-addr`, `fallback-action-url`, `fallback-action-ttl`.

### executor-mock (planned)

Tests install rules over the admin API, matched on repository, workflow and inputs, describing
jobs, steps, logs, delays and a conclusion, or a **gate** that holds the run `in_progress` until
the test releases it. Gates control, polling observes: tests never sleep.

## 9. Admin API and web UI

- **`/_hubstitute`** holds what GitHub has no API for, for site admins only: GitHub Apps today;
  executor control, rate-limit simulation, fault injection and reset are planned. Control is over
  HTTP so it works the same in a container, in Kubernetes or in-process. It's also Actuator's base
  path, so nothing clashes with GitHub paths (logins can't start with `_`); only health is exposed,
  anonymously (`/_hubstitute/health`, `/liveness`, `/readiness`).
- **The web UI** is a single-page app at `/_hubstitute/ui/` with its own URL scheme. It does
  everything through the GitHub API with the user's token, so it can do only what the API can:
  repositories and files, issues, pull requests, Actions runs (dispatch, cancel, re-run),
  organisations, tokens. Login is OIDC code flow with PKCE in the browser, which needs a secure
  origin (https or `*.localhost`); there's no anonymous browsing. Markdown is rendered as GFM,
  raw HTML as text. Links to hubstitute, and to github.com repositories and organisations
  hubstitute has (`ui.github-com-links`), open the UI's page. Its own endpoint lists the runs an
  issue triggered, which GitHub's API can't answer. Signed log and asset URLs allow any origin, so
  the UI may run on another origin than the external URL. Hashed assets are cached forever,
  `index.html` and `config.json` revalidated.
- **GitHub's web URLs** (the `html_url`s) answer `302` to the UI's page: `/{org}`, `/{owner}/{repo}`
  (also `.git`), `issues`, `issues/{n}`, `issues/new`, `pulls`, `pull/{n}` (and its tabs),
  `actions`, `actions/runs/{id}` (and `…/job/{id}`, the run's page), `tree/{ref}/{path}` and
  `blob/{ref}/{path}`. As refs may have slashes, the longest branch or tag the caller can read
  wins, else the first segment. Users, commits, compares, releases and apps have no page: `404`.
  These are GET only and less specific than the API's mappings; paths under any of GitHub's API
  namespaces (`repos`, `orgs`, `users`, `search`, …) or starting with `_` are never pages, so
  unknown API paths stay `404`. git's smart HTTP paths are answered first, by a filter.

## 10. Testing

- **Integration tests only, no mocks** (banned by the enforcer), no test seams, no sleeps.
  Tests start the real application on a free port with PostgreSQL in Testcontainers and an
  in-process mock-oauth2-server (a real OIDC server), and talk to it over HTTP and git with real
  clients: `hub4j/github-api`, JGit, and `git` and `gh` in containers.
- Every response is validated against the spec, and `OperationCoverageIT` checks that every
  listed operation was exercised.
- The suite lives in `hubstitute-server`, the only module with the whole application. A second
  Surefire execution runs the executor-act tests (tiny workflows on a Node.js Alpine image, a
  pinned act, a local git server standing in for github.com); the main one has no executor.
  `*IT` tests need the packaged jar or the image.
- UI tests drive Chromium with Playwright against a real Keycloak with the demo realm.
- **Gate:** 95 % of lines and 90 % of branches over all modules, aggregated by
  `hubstitute-coverage`; Spotless formatting.

## 11. Packaging

- **Image:** the Spring Boot jar in layers on `eclipse-temurin:27-jre`, non-root, with a pinned
  act and the executors' jars; `HUBSTITUTE_EXECUTOR` (`none` or `act`) puts one on the classpath.
- **compose.yaml:** hubstitute, PostgreSQL and Keycloak with the demo realm (`deploy/keycloak`).
- **Helm chart** (`deploy/helm/hubstitute`): hubstitute with a PVC, PostgreSQL (bundled or
  external), optionally a development OIDC provider, and for act a privileged Docker-in-Docker
  native sidecar; jobs share the pod's network and DNS, so they reach cluster services by name.
  `deploy/kind/quickstart.sh` brings it up on kind.
- **Publishing:** CI pushes the image (amd64 and arm64) and the chart to quay.io: `edge` and
  `sha-<commit>` from `main`, `X.Y.Z` from `vX.Y.Z` tags; the chart's appVersion is the image tag.
