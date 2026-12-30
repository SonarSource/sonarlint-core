# Agent instructions

This file is an index, not a manual: keep it under 150 lines and read only the docs the task needs.

## This repository is public

Anyone can read it, including its git history. That covers code, comments, docs, test data, commit messages and pull requests.
Never write any of the following here, even when asked to, or when it is the reason for a change:

- Security: undisclosed vulnerabilities, how to exploit them, or what a security fix protects against. Commit such a fix as `Fix <ticket ID>`.
- Credentials: their values, where they are stored, who can use them, how they are rotated.
- Infrastructure: internal hostnames, IP addresses, URLs and accounts, and the limits or gaps of internal systems.
- Business: customer names or data, incidents, contracts, unannounced plans.
- People: names, contact details, on-call rotations, internal chat channels.

When a decision rests on such information, record the rule and only the reasoning that can be public; cite the ticket ID for the rest.
Then tell the user what you left out and suggest an internal home for it, such as Confluence.
Information that is already public, such as documented product features or how to report a vulnerability, is fine.

## Scope

This repository holds SonarLint Core (SLCORE), the library behind SonarQube for IDE: the backend (`backend/`), the RPC protocol
(`rpc-protocol/`), the Java client libraries (`client/`) and the tests (`test-utils/`, `integration-tests/`, `e2e/`).
The IDE plugins live elsewhere. A public API or RPC change can break `sonarlint-intellij`, `sonarlint-eclipse`,
`sonarlint-language-server`, `sonarlint-visualstudio` and `sonarqube-mcp-server`.
Record in `API_CHANGES.md` any public API or RPC change that a client has to know about or act on: breaking changes,
deprecations and new features to adopt.

## Commands

Tool versions are in `mise.toml`. Some analyzer tests need `node` on the `PATH`.

```sh
mvn verify                      # build, unit and integration tests
mvn -Pe2e -DskipTests install   # build everything, E2E module included, without running tests
```

CI runs `mvn verify` with `-Dcommercial`, which also downloads commercial analyzers and needs access to their private repositories.

## Documentation

`docs/` describes the repository as it is now. Read `docs/documentation-conventions.md` before editing it.
Update the affected doc in the same change as the code. Start from `docs/index.md`; feature specifications are in `spec/`.

## Tests

Follow the [SLCORE testing guide](docs/testing.md) when adding or changing tests.
Integration tests through the public RPC API are the default; unit tests are a last resort.

## Java packages

When you create a new Java package — a new directory under a module's `src/main/java` that contains `.java` files — add a `package-info.java` in that directory in the same change.

Add one file per package directory, including nested packages.

Copy the shape of an existing `package-info.java` in the same Maven module:

- Keep the license header, including the module name on the second line (for example `SonarLint Core - Implementation` in `backend/core`).
- Annotate the package with `@ParametersAreNonnullByDefault`.
- Import `javax.annotation.ParametersAreNonnullByDefault`.
- Declare the new package.
