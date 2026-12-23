# Roadmap

What hubstitute still needs for its two use cases ([README](README.md#why)), roughly in order.
How what exists behaves is in [DESIGN.md](DESIGN.md).

## Test control

- **executor-mock**: rules, gates and defaults over `/_hubstitute/executors/mock/...`, and
  `HUBSTITUTE_EXECUTOR=mock` in the image. Done when a test dispatches a workflow, holds the run at
  a gate, sees `in_progress`, releases it with `failure` and sees that through the runs API; with
  act and mock both on the classpath, startup fails.
- **Fault injection and rate limits**: failing or slowing the next N requests matching a method
  and path; setting `remaining` and `reset` per user or token, with GitHub's 403/429
  responses and headers once exhausted (today the limits never run out). Done when a client's
  retry and back-off behaviour can be driven deterministically from a test.
- **Reset**: wipe all state between test classes.
- **Request journal**: in or out? Asserting on state is preferred.
- **`hubstitute-junit`**: a JUnit 5 extension starting hubstitute in-process (probably in an
  isolated classloader) or as a container, with a typed admin API client.

## Local environments

- Drop the act workarounds once act releases the fixes: the artifact server proxy
  (nektos/act#6021, fix in #6099) and the `concurrency.queue` stripping (#6095, fix in #6096);
  `actions/upload-artifact@v7` needs nektos/act#6022.
- git and curl in jobs reach `server-host-alias` only on the host network; elsewhere workflows
  need `server-url`.
- A Kubernetes-native act executor (a Job per run), and choosing the executor per workflow.

## API, as consumers need it

- Pull requests: reviews, review comments, requested reviewers, auto-merge, the commits and files
  lists, the `diff`/`patch` media types; closing and marking merged on pushes to their branches.
- Issues: milestones, issue types, sub-issues, locking, reactions, events and the timeline.
- Commit statuses, check runs, outside collaborators, environments (with their secrets and
  variables), release notes generation, avatars (`/_hubstitute/avatars/...`).
- GHES's `/api/v3` prefix, which `gh` with a custom host and act assume: serve it too, or only the
  `api.github.com` layout?

## Web UI

Anonymous browsing of public repositories, code review (diffs, review comments), settings
(secrets, variables, labels, members).

## Project

- Licence: not chosen yet. Until then there's no licence file; the vendored OpenAPI description
  keeps its MIT notice.
- Contract tests running the same scenarios against github.com, if GitHub's terms allow it.
- Databases other than PostgreSQL, H2 first, with the suite run against each (the SQL is already
  database-independent).
- A dependency update bot (Renovate or Dependabot), and a policy for when a dependency doesn't
  support the newest Java yet: wait, or compile with `--release` at the previous version.

## Not planned

GraphQL, webhooks, GitHub App manifests and user-to-server tokens, SSH git, high availability, and
being a GitHub for people to work in.
