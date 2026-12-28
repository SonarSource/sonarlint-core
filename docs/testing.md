# Testing SLCORE

For a backend feature, start with an integration test through the service that clients call.
Choose a unit test for an isolated rule, or an end-to-end (E2E) test when the complete RPC workflow matters.
[ADR 0003](decisions/0003-prefer-feature-level-integration-tests.md) explains the trade-offs.

## Choose a test location

| Question | Level | Example |
| --- | --- | --- |
| Which hotspot statuses count as reviewed? | Unit | [HotspotReviewStatusTest](../backend/commons/src/test/java/org/sonarsource/sonarlint/core/commons/HotspotReviewStatusTest.java) in the owning module |
| Does changing a hotspot status send the expected HTTP request? | Integration | [HotspotStatusChangeIntegrationTests](../integration-tests/src/test/java/integrationtest/hotspots/HotspotStatusChangeIntegrationTests.java) with a fake server |
| Can a client request analysis and receive issues after SLCORE downloads the analyzer? | E2E | [StandaloneJavaScriptTests](../e2e/tests/src/test/java/e2e/StandaloneJavaScriptTests.java) through JSON-RPC |

SLCORE's public interface is JSON-RPC. A complete workflow can run without an IDE.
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

For example, to check telemetry when a user marks a hotspot as safe, bind a project to
a fake server and enable telemetry. This excerpt uses the helper in
[HotspotStatusChangeIntegrationTests](../integration-tests/src/test/java/integrationtest/hotspots/HotspotStatusChangeIntegrationTests.java).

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
- Use `snake_case` method names that describe the expected outcome, such as `should_be_reviewed_when_fixed_or_safe`.
- Separate setup, action and assertions with blank lines. Keep assertions about one outcome together.
- Leave meaningful inputs visible. Move unrelated defaults into fixtures or helpers.
