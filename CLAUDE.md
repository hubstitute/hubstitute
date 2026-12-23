# hubstitute

A clean-room GitHub REST API emulator. [DESIGN.md](DESIGN.md) is the source of truth for
architecture and decisions; [ROADMAP.md](ROADMAP.md) has what's next and the open questions.
Read DESIGN.md before changing anything. If a change contradicts it, update DESIGN.md in the same
change, or ask first. Don't refer to DESIGN.md (or ROADMAP.md) from code, tests or build files:
it changes often.

## Public, generic project

This is a public open-source project. Never add references to any company, employer, customer
or private codebase that uses or inspired it: not in code, tests, fixtures, docs or commit
messages. Example names in tests and docs stay generic (`octo-org`, `example-repo`, `alice`).

## Clean-room rules

Allowed sources: GitHub's public docs, the vendored MIT-licensed `github/rest-api-description`
spec, and behaviour observed against the real GitHub API. Never copy code, schemas or fixtures
from other GitHub emulators, mock servers or reimplementations (including Gitea/Forgejo). When
behaviour is unknown, choose the simplest reasonable behaviour and document it in the test that
covers it.

## Tests

- Integration tests only. Aim for almost 100 % coverage, with almost no unit tests and **no
  mocks at all**: no Mockito, no WireMock, no test-only seams in production code. These libraries
  are banned through the Maven Enforcer plugin.
- Tests start the real application and talk to it only over HTTP and git, using real clients
  (`hub4j/github-api`, JGit, `gh`/`git` CLI containers).
- Every response is validated against the vendored OpenAPI spec. Every implemented `operationId`
  must be exercised by at least one test.
- Never sleep in tests. Control asynchronous behaviour with executor-mock gates over the admin
  API, and observe it with Awaitility.
- Every bug fix comes with a test that fails without the fix.

## Container runtime

Tests use Testcontainers. If the machine uses Podman instead of Docker, `DOCKER_HOST` must point
to the Podman socket:

```bash
DOCKER_HOST=unix:///run/user/<uid>/podman/podman.sock mvn verify
```

When constructing shell commands, resolve environment variables once (e.g. `echo $XDG_RUNTIME_DIR`)
and embed the literal value in later commands, rather than `${VAR}` expansions.

## Build

- Maven multi-module. Java: always the latest Java release (currently 27).
- Spring Boot (Spring MVC on virtual threads), Ebean, Liquibase (owns the schema), JGit.
- SQL must stay database-independent. PostgreSQL is the only supported database for now; other
  databases (H2, …) are a later goal, so don't use PostgreSQL-specific SQL.
- `mvn verify` runs everything: formatting check (Spotless, google-java-format), enforcer, tests,
  and the coverage gate in `hubstitute-coverage`. Run `mvn spotless:apply` before building.
- The integration test suite lives in `hubstitute-server`. `*IT` tests (run by Failsafe after
  `package`) are for tests that need the packaged jar or the Docker image, plus
  `OperationCoverageIT`, which needs the whole Surefire suite to have run. When running a subset
  of tests (`-Dtest=...`), pass `-DskipITs`.
- Implementing a GitHub endpoint starts with adding its `operationId` to `openapi/operations.txt`
  (or `openapi/operations-ghes.txt` for the GHES-only endpoints that aren't in api.github.com's
  description). The vendored specs under `openapi/github/` are never edited by hand.

## Git

Only create commits when a human explicitly asks for one. Commits must not mention any company
or private project (see above).
