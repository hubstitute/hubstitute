# hubstitute

A clean-room, self-hostable emulator of the GitHub REST API. It keeps real state (users,
organisations, repositories with real git storage, issues, pull requests, workflow runs) and
survives restarts. Point a GitHub client at it, and test or develop without github.com.

> **Status:** early development. Only the skeleton (phase 0) exists: the build, a health
> endpoint and a Docker image. No GitHub endpoint works yet. See [DESIGN.md](DESIGN.md) for the
> design and the implementation phases.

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
- Durable storage: PostgreSQL (or another database) plus bare git repositories on disk.
- Identity from any OIDC provider (Keycloak, Dex, mock-oauth2-server, …), with PAT-like tokens
  for GitHub clients.
- Two workflow executors: a mock executor whose outcomes tests control, and an act-based executor
  that really runs workflows.
- A Docker image. Later, a JUnit 5 extension.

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

## Compatibility and clean-room policy

hubstitute is built only from GitHub's public documentation, GitHub's MIT-licensed
[OpenAPI description](https://github.com/github/rest-api-description), and behaviour observed
against the real API. See [DESIGN.md §2](DESIGN.md#2-clean-room-policy).

hubstitute isn't affiliated with or endorsed by GitHub. GitHub is a trademark of GitHub, Inc.

## Licence

Not decided yet.
