---
title: Testing SLCORE
description: Which test level to choose, how to run tests and how to write integration tests with the shared harness.
---

# Testing SLCORE

## Choose a test level

- **Integration is the default.** Exercise a feature through the public RPC requests and notifications an IDE client uses. Let the backend invoke its internal collaborators and simulate external dependencies as needed.
- **Use a unit test as a last resort** when an integration test cannot easily observe or reliably reproduce the behavior. Examples include cache eviction, concurrent operations and timing-sensitive logic.
- **Use an end-to-end (E2E) test** when you need to verify a complete client workflow through JSON-RPC, from the initial request to the final result. SLCORE can run that workflow without an IDE.

[ADR 0003](adr/0003-prefer-feature-level-integration-tests.md) explains the trade-offs.

| Question | Level | Example |
| --- | --- | --- |
| Does changing a hotspot status send the expected HTTP request? | Integration | [HotspotStatusChangeIntegrationTests](../integration-tests/src/test/java/integrationtest/hotspots/HotspotStatusChangeIntegrationTests.java) with a fake server |
| Does the cache discard a load that overlaps an eviction? | Unit | [GenerationGuardedCacheTests](../backend/core/src/test/java/org/sonarsource/sonarlint/core/commons/GenerationGuardedCacheTests.java) controls the order of operations |
| Can a client request analysis and receive issues after SLCORE downloads the analyzer? | E2E | [StandaloneJavaScriptTests](../e2e/tests/src/test/java/e2e/StandaloneJavaScriptTests.java) through JSON-RPC |

The E2E module also contains narrower server integration and CLI compatibility checks.
A real server alone does not make a test E2E.

## Run tests

From the repository root, follow the [build prerequisites](../README.md#prerequisites).
Some analyzers require Node.js on your `PATH`.

```sh
# Unit and integration tests
mvn verify

# One integration test class and its required modules
mvn -pl integration-tests -am -Dtest=HotspotStatusChangeIntegrationTests -Dsurefire.failIfNoSpecifiedTests=false test
```

The focused command lets upstream modules run without a matching class. Check the
`integration-tests` Surefire summary to confirm that the selected tests ran.

For E2E tests, follow the [E2E setup and run instructions](../e2e/README.md).
They cover the Maven profile, analyzer fixtures, Orchestrator and Cloud credentials.

## Write an integration test

Group backend scenarios by feature under [integrationtest](../integration-tests/src/test/java/integrationtest).
Use `@SonarLintTest` to inject the [test harness](../test-utils/src/main/java/org/sonarsource/sonarlint/core/test/utils/junit5/SonarLintTestHarness.java).
It manages the lifecycle of the backend and test servers, including cleanup after each test.

Check one observable effect per test. When a developer marks a Security Hotspot as safe,
[HotspotStatusChangeIntegrationTests](../integration-tests/src/test/java/integrationtest/hotspots/HotspotStatusChangeIntegrationTests.java)
checks the outgoing HTTP request and the telemetry counter in separate tests.
The telemetry example below uses the class's `setStatusToSafe` helper to send the
`changeStatus` RPC request. It waits for completion before reading the counter.

```java
@SonarLintTest
void it_should_count_status_change_in_telemetry(SonarLintTestHarness harness) {
  var server = harness.newFakeSonarQubeServer().start();
  var backend = harness.newBackend()
    .withSonarQubeConnection("connectionId", server)
    .withBoundConfigScope("configScopeId", "connectionId", "projectKey")
    .withTelemetryEnabled()
    .start();

  var response = setStatusToSafe(backend, "configScopeId", "hotspotKey");

  assertThat(response).succeedsWithin(Duration.ofSeconds(2));
  assertThat(backend.telemetryFileContent().hotspotStatusChangedCount()).isEqualTo(1);
}
```

Choose fixtures according to what the scenario needs.

- **Backend** — Start with `harness.newBackend().start()`. Enable only the services and connections the test needs.
- **Server** — Use `newFakeSonarQubeServer()` or `newFakeSonarCloudServer()` on the harness. Verify the HTTP request when its contents are the behavior under test.
- **Client** — Use `harness.newFakeClient()` to observe client notifications.
- **Storage** — Seed the required state through the backend's connection builder when synchronization is outside the scenario. When testing synchronization itself, configure the fake server and let the backend populate storage.

Prefer the harness entry points. The underlying [fixture implementations](../test-utils/src/main/java/org/sonarsource/sonarlint/core/test/utils) are useful when extending the harness.

## Keep the behavior clear

- Use JUnit Jupiter, AssertJ for assertions and Awaitility for eventual effects. Wait for a specific condition with a timeout. Avoid fixed sleeps.
- Use `snake_case` method names that describe the expected outcome, such as `it_should_count_status_change_in_telemetry`.
- Separate setup, action and assertions with blank lines. Keep assertions about one outcome together.
- Leave meaningful inputs visible. Move unrelated defaults into fixtures or helpers.

## Avoid

- Mocking or calling internal services to test behavior a client can reach through RPC: the test would bypass the wiring it
  needs to verify.
- An E2E test for behavior an integration test can cover.

## Run one unit test

```sh
mvn -pl backend/core -am -Dtest=GenerationGuardedCacheTests -Dsurefire.failIfNoSpecifiedTests=false test
```
