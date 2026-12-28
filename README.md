# hubstitute

A clean-room, self-hostable emulator of the GitHub REST API, with real state, real git and real
workflow runs. Point a GitHub client at it, and test or develop without github.com.

> **100 % vibe-coded.** Every line (code, tests, docs) was written by AI coding agents (Claude
> Code), steered by a human. The safety net is the test suite: integration tests with real
> clients, every response validated against GitHub's OpenAPI description, and a coverage gate.

## What it is

- **GitHub's REST API, wire-compatible** for what it implements: same paths, status codes,
  headers, JSON shapes and errors; the tests check every response against GitHub's own OpenAPI
  description. Real clients (`hub4j/github-api`, Octokit, `gh`, git) work against it as they are.
- **Stateful and durable:** PostgreSQL plus bare git repositories on disk; it survives restarts.
- **Covered so far:** users, organisations, tokens and GitHub Apps; repositories with git over
  smart HTTP; contents, Git Data, commits and compare; issues, comments and labels; pull requests
  with merge, squash and rebase; releases and assets; Actions: workflows, dispatch and the
  `issues`, `issue_comment`, `push` and `pull_request` triggers, runs, jobs, logs, cancel,
  re-runs, secrets and variables, turning Actions off and on per repository. The full list is in
  [openapi/operations.txt](openapi/operations.txt) and
  [openapi/operations-ghes.txt](openapi/operations-ghes.txt).
- **Workflows really run**, with [act](https://github.com/nektos/act): actions come from
  hubstitute's own git server, then from github.com; artifacts and caches work.
- **Identity from any OIDC provider** (Keycloak, Dex, …), with GitHub-style tokens for clients.
- **A web UI** for repositories, files, issues, pull requests, Actions runs, organisations and
  tokens.
- A Docker image and a Helm chart, for compose, kind or k3d.

## What it is not

- Not a GitHub for people to work in: a test and development tool, one instance, not hardened for
  the internet.
- Not a stateless stub: there are no canned responses to configure.
- Not complete: no GraphQL, webhooks or SSH. Endpoints are added as consumers need them
  ([ROADMAP.md](ROADMAP.md)).
- Not a copy of anyone's implementation: it's built only from GitHub's public docs, its
  MIT-licensed [OpenAPI description](https://github.com/github/rest-api-description) and behaviour
  observed against the real API ([DESIGN.md](DESIGN.md)).
- Not affiliated with or endorsed by GitHub. GitHub is a trademark of GitHub, Inc.

## Why

- **Integration tests.** A stateless stub can't tell you that your code created a branch and then
  read the wrong tree; hubstitute can, because it really stores the objects. Tests will control
  run outcomes, rate limits and failures over an admin API ([ROADMAP.md](ROADMAP.md)).
- **Local development environments.** A multi-repository stack whose services and pipelines open
  pull requests, dispatch workflows and wait for runs can run on a laptop (e.g. on kind), with
  hubstitute playing GitHub and really running the workflows.

## Try it

```bash
mvn package -DskipTests && docker compose up --build    # or podman compose
```

Open <http://localhost:8080/_hubstitute/ui/> and log in as `alice`, `bob` or `admin` (a site
admin), each with their name as the password. Using the API, configuration and Kubernetes:
[CONTRIBUTING.md](CONTRIBUTING.md). How it works and why: [DESIGN.md](DESIGN.md).

## Licence

Not chosen yet ([ROADMAP.md](ROADMAP.md)).
