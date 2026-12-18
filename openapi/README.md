# Vendored GitHub OpenAPI description

`github/` holds a pinned, unmodified copy of GitHub's OpenAPI description of the REST API, from
[`github/rest-api-description`](https://github.com/github/rest-api-description). It's MIT
licensed (© 2020 GitHub); its licence notice is kept next to it in
[`github/LICENSE.md`](github/LICENSE.md). See DESIGN.md §2 and §4.

| | |
|---|---|
| Files | `descriptions/api.github.com/api.github.com.2026-03-10.json`, `descriptions/ghes-3.23/ghes-3.23.2026-03-10.json` |
| Commit | [`bd0b533c639fd330e15e1dfe455ca3d80c26ef98`](https://github.com/github/rest-api-description/tree/bd0b533c639fd330e15e1dfe455ca3d80c26ef98) (2026-12-18) |
| API version | `2026-03-10` |
| GHES release | `3.23`, the newest at that commit |

GitHub Enterprise Server's description is only there for the GHES-only endpoints hubstitute uses
for bootstrapping (site-admin users, organisations and tokens, the OAuth Authorizations API).
Those are listed in [`operations-ghes.txt`](operations-ghes.txt); everything else comes from
api.github.com's description, listed in [`operations.txt`](operations.txt). See DESIGN.md §4.

The build never uses the whole file. `hubstitute-openapi-trimmer` cuts it down to the operations
listed in [`operations.txt`](operations.txt), plus every component they reference, and code is
generated from that trimmed description.

## Updating

1. Download the new files from a pinned commit (not from `main`). Take the newest GHES release
   that has a description of the same API version:

   ```bash
   COMMIT=<sha>
   VERSION=<api version, e.g. 2026-03-10>
   GHES=<release, e.g. 3.23>
   BASE=https://raw.githubusercontent.com/github/rest-api-description/$COMMIT
   curl -fL -o openapi/github/api.github.com.$VERSION.json \
     $BASE/descriptions/api.github.com/api.github.com.$VERSION.json
   curl -fL -o openapi/github/ghes-$GHES.$VERSION.json \
     $BASE/descriptions/ghes-$GHES/ghes-$GHES.$VERSION.json
   curl -fL -o openapi/github/LICENSE.md $BASE/LICENSE.md
   ```

2. Delete the files they replace, and update `hubstitute.openapi.spec` and
   `hubstitute.openapi.ghes.spec` in the root `pom.xml`.
3. Update the table above.
4. Run the full build: generated DTOs and response validation pick up the change.
