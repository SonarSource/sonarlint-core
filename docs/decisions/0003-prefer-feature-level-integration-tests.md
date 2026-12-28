# Prefer feature-level integration tests for SLCORE backend behavior

**Status** — Accepted. This records the existing backend testing approach, previously called “medium tests”.

## Why

A single client action can involve several backend services. Tests for each class can
pass while the services fail to work together. Assertions about internal calls also
make refactoring expensive when the behavior visible to clients stays the same.

### Decision Drivers

- Catch errors at the boundaries between backend services.
- Keep routine feedback fast and independent of live SonarQube environments.
- Allow implementation changes without rewriting tests for unchanged behavior.

## What

### Considered Options

- **Unit tests for each class** give quick, precise feedback on isolated logic. They provide limited evidence that services work together.
- **Feature-level integration tests** exercise real backend services with controlled external dependencies. They require shared fixtures and more setup.
- **E2E tests for each scenario** cover the complete client workflow. Starting servers, downloading analyzers or accessing staging makes exhaustive coverage costly.

### Option Retained

Prefer integration tests through the backend service used by the client. Exercise real
internal collaborators and control external dependencies at their boundaries. Assert
observable results such as a service response, an outgoing request or a client notification.

### Consequences

The team maintains a shared harness so tests can create isolated backends and fake servers.
Use unit tests for self-contained rules. Keep E2E coverage for complete workflows through
SLCORE's JSON-RPC interface. Use real server checks where compatibility with the deployed
API is the question.

## How

When a client marks a Security Hotspot as safe, one test checks the outgoing status
change request. A separate test checks that telemetry counts the change once. Both
enter through the hotspot service and allow its internal implementation to evolve.

## More Information

- [SLCORE testing guide](../testing.md)
- [DEX testing guidelines on Xtranet](https://xtranet-sonarsource.atlassian.net/wiki/spaces/CodeRemedi/pages/5922816064) (internal)
