---
title: Prefer feature-level integration tests for SLCORE backend behavior
description: Decision to test backend behavior through the public RPC API by default.
---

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

Use feature-level integration tests by default. Exercise SLCORE through the same public
RPC requests and notifications that IDE clients use. Let the backend call its internal
collaborators. Calling those collaborators directly would bypass the wiring that the
test needs to verify.

Use controlled substitutes at external boundaries. For example, a local HTTP server
lets the real client build and send requests without depending on a live environment.
This keeps feedback fast while allowing us to refactor the backend behind a stable API.

### Consequences

- Check one observable effect per test, such as a response, a client notification, a persisted change or a telemetry event. A failure then identifies which part of the contract broke.
- Maintain a shared harness to isolate backend state and keep setup short.
- Use unit tests as a last resort when the public API makes a behavior difficult to observe or reproduce reliably. Cache invalidation, races and time-sensitive operations may require direct control over timing or execution order.
- Reserve E2E tests for complete client workflows. Simulated dependencies cannot establish compatibility with a deployed API, so keep targeted checks against real servers where that matters.

See the [SLCORE testing guide](../testing.md) for the harness, fixtures and examples.
