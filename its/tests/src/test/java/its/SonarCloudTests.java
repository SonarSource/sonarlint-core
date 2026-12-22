/*
 * SonarLint Core - ITs - Tests
 * Copyright (C) SonarSource Sàrl
 * mailto:info AT sonarsource DOT com
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 3 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */
package its;

import its.utils.AnalysisUtils;
import its.utils.PluginLocator;
import java.io.File;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.sonarqube.ws.client.Http1WsConnector;
import org.apache.commons.exec.CommandLine;
import org.apache.commons.exec.DefaultExecutor;
import org.apache.commons.exec.ExecuteException;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.SystemUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.sonarqube.ws.MediaTypes;
import org.sonarqube.ws.client.GetRequest;
import org.sonarqube.ws.client.PostRequest;
import org.sonarqube.ws.client.WsClient;
import org.sonarqube.ws.client.WsClientFactories;
import org.sonarqube.ws.client.WsRequest;
import org.sonarqube.ws.client.WsResponse;
import org.sonarqube.ws.client.issues.DoTransitionRequest;
import org.sonarqube.ws.client.issues.SearchRequest;
import org.sonarqube.ws.client.settings.ResetRequest;
import org.sonarqube.ws.client.settings.SetRequest;
import org.sonarqube.ws.client.sources.RawRequest;
import org.sonarsource.sonarlint.core.rpc.client.ClientJsonRpcLauncher;
import org.sonarsource.sonarlint.core.rpc.client.ConnectionNotFoundException;
import org.sonarsource.sonarlint.core.rpc.impl.BackendJsonRpcLauncher;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcServer;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.ShouldUseEnterpriseCSharpAnalyzerParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.branch.GetMatchedSonarProjectBranchParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.DidUpdateBindingParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.ConfigurationScopeDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.DidAddConfigurationScopesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.DidRemoveConfigurationScopeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.common.TransientSonarCloudConnectionDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.SonarCloudConnectionConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.org.GetOrganizationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.org.ListUserOrganizationsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.org.OrganizationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.projects.GetAllProjectsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.projects.SonarProjectDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.validate.ValidateConnectionParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.HttpConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.CSharpRuntime;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.LanguageSpecificRequirements;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.SonarCloudAlternativeEnvironmentDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.SonarQubeCloudRegionDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ResolutionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.GetEffectiveRuleDetailsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.tracking.ListAllParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.tracking.TaintVulnerabilityDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.log.LogParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.CleanCodeAttribute;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Either;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ImpactSeverity;
import org.sonarsource.sonarlint.core.rpc.protocol.common.SoftwareQuality;
import org.sonarsource.sonarlint.core.rpc.protocol.common.SonarCloudRegion;
import org.sonarsource.sonarlint.core.rpc.protocol.common.TokenDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.UsernamePasswordDto;

import static its.utils.AnalysisUtils.analyzeAndAwaitIssues;
import static its.utils.AnalysisUtils.analyzeUntilIssuesAreRaised;
import static its.utils.AnalysisUtils.registerFiles;
import static java.util.Collections.emptyList;
import static java.util.Collections.emptyMap;
import static java.util.Collections.emptySet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.awaitility.Awaitility.waitAtMost;
import static org.junit.jupiter.api.Assertions.fail;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.C;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.CPP;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.CS;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.HTML;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.JAVA;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.JS;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.KOTLIN;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.PHP;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.PYTHON;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.RUBY;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.SCALA;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.XML;

@Tag("SonarCloud")
class SonarCloudTests extends AbstractConnectedTests {
  private static final String SONAR_JAVA_FILE_SUFFIXES = "sonar.java.file.suffixes";
  private static final Map<SonarCloudRegion, SonarQubeCloudRegionDto> SONARCLOUD_STAGING_URIS = new EnumMap<>(SonarCloudRegion.class);
  static {
    SONARCLOUD_STAGING_URIS.put(SonarCloudRegion.EU, new SonarQubeCloudRegionDto(URI.create("https://sc-staging.io"), URI.create("https://api.sc-staging.io"),
      URI.create("wss://events-api.sc-staging.io/")));
    SONARCLOUD_STAGING_URIS.put(SonarCloudRegion.US, new SonarQubeCloudRegionDto(URI.create("https://us-sc-staging.io"), URI.create("https://api.us-sc-staging.io"),
      URI.create("wss://events-api.us-sc-staging.io/")));
    SONARCLOUD_STAGING_URIS.put(SonarCloudRegion.AU, new SonarQubeCloudRegionDto(URI.create("https://au-sc-staging.io"), URI.create("https://api.au-sc-staging.io"),
      URI.create("wss://events-api.au-sc-staging.io/")));
  }
  private static final SonarCloudRegion region = StringUtils.isNotBlank(System.getenv("SONARCLOUD_REGION")) ? SonarCloudRegion.valueOf(System.getenv("SONARCLOUD_REGION"))
    : SonarCloudRegion.EU;
  private static final URI SONARCLOUD_STAGING_URL = SONARCLOUD_STAGING_URIS.get(region).getUri();
  private static final String SONARCLOUD_ORGANIZATION = "sonarlint-it";
  private static final String SONARCLOUD_TOKEN = System.getenv("SONARCLOUD_IT_TOKEN");

  private static final String PROJECT_KEY_JAVA = "sample-java";
  private static final String PROJECT_KEY_MISRA = "sample-misra";

  public static final String CONNECTION_ID = "sonarcloud";

  private static WsClient adminWsClient;
  @TempDir
  private static Path sonarUserHome;

  private static int randomPositiveInt;

  private static SonarLintRpcServer backend;
  private static MockSonarLintRpcClientDelegate client;
  private static final Set<String> openedConfigurationScopeIds = new HashSet<>();
  private static final Map<String, Boolean> analysisReadinessByConfigScopeId = new ConcurrentHashMap<>();

  @BeforeAll
  static void prepare() throws Exception {
    var clientToServerOutputStream = new PipedOutputStream();
    var clientToServerInputStream = new PipedInputStream(clientToServerOutputStream);

    var serverToClientOutputStream = new PipedOutputStream();
    var serverToClientInputStream = new PipedInputStream(serverToClientOutputStream);

    new BackendJsonRpcLauncher(clientToServerInputStream, serverToClientOutputStream);
    client = newDummySonarLintClient();
    var clientLauncher = new ClientJsonRpcLauncher(serverToClientInputStream, clientToServerOutputStream, client);

    backend = clientLauncher.getServerProxy();
    var languages = Set.of(JAVA, PHP, JS, PYTHON, HTML, RUBY, KOTLIN, SCALA, XML, C, CPP, CS);
    backend.initialize(
      new InitializeParams(IT_CLIENT_INFO, IT_TELEMETRY_ATTRIBUTES, HttpConfigurationDto.defaultConfig(),
        new SonarCloudAlternativeEnvironmentDto(SONARCLOUD_STAGING_URIS),
        Set.of(BackendCapability.FULL_SYNCHRONIZATION, BackendCapability.PROJECT_SYNCHRONIZATION, BackendCapability.SECURITY_HOTSPOTS, BackendCapability.SERVER_SENT_EVENTS),
        sonarUserHome.resolve("storage"),
        sonarUserHome.resolve("work"), emptySet(), PluginLocator.getEmbeddedPluginsByKeyForTests(), languages, emptySet(), emptySet(), emptyList(),
        List.of(new SonarCloudConnectionConfigurationDto(CONNECTION_ID, SONARCLOUD_ORGANIZATION, SonarCloudRegion.valueOf(region.name()), true)), sonarUserHome.toString(),
        emptyMap(), false, new LanguageSpecificRequirements(null, CSharpRuntime.OMNISHARP), false, null));
    randomPositiveInt = new Random().nextInt() & Integer.MAX_VALUE;

    adminWsClient = newAdminWsClient();

    restoreProfile("java-sonarlint.xml");
    provisionProject(PROJECT_KEY_JAVA, "Sample Java");
    associateProjectToQualityProfile(PROJECT_KEY_JAVA, "java", "SonarLint IT Java");

    // Build project to have bytecode
    runMaven(Paths.get("projects/sample-java"), "clean", "compile");

    Map<String, String> globalProps = new HashMap<>();
    globalProps.put("sonar.global.label", "It works");
  }

  @AfterAll
  static void cleanup() throws Exception {
    var request = new PostRequest("api/projects/bulk_delete");
    request.setParam("q", "-" + randomPositiveInt);
    request.setParam("organization", SONARCLOUD_ORGANIZATION);
    try (var response = adminWsClient.wsConnector().call(request)) {
      assertIsOk(response);
    }
    client.clear();
    backend.shutdown().get();
  }

  private static void associateProjectToQualityProfile(String projectKey, String language, String profileName) {
    var request = new PostRequest("api/qualityprofiles/add_project");
    request.setParam("language", language);
    request.setParam("project", projectKey(projectKey));
    request.setParam("qualityProfile", profileName);
    request.setParam("organization", SONARCLOUD_ORGANIZATION);
    try (var response = adminWsClient.wsConnector().call(request)) {
      assertIsOk(response);
    }
  }

  private static void restoreProfile(String profile) {
    var backupFile = new File("src/test/resources/" + profile);
    // XXX can't use RestoreRequest because of a bug
    var request = new PostRequest("api/qualityprofiles/restore");
    request.setParam("organization", SONARCLOUD_ORGANIZATION);
    request.setPart("backup", new PostRequest.Part(MediaTypes.XML, backupFile));
    try (var response = adminWsClient.wsConnector().call(request)) {
      assertIsOk(response);
    }
  }

  private static String provisionProject(String key, String name) {
    var projectKey = projectKey(key);
    var request = new PostRequest("api/projects/create");
    request.setParam("name", name);
    request.setParam("project", projectKey);
    request.setParam("organization", SONARCLOUD_ORGANIZATION);
    try (var response = adminWsClient.wsConnector().call(request)) {
      assertIsOk(response);
    }
    return projectKey;
  }

  private static String projectKey(String key) {
    return "sonarlint-its-" + key + "-" + randomPositiveInt;
  }

  @AfterEach
  void cleanup_after_each() {
    openedConfigurationScopeIds.forEach(configScopeId -> backend.getConfigurationService().didRemoveConfigurationScope(new DidRemoveConfigurationScopeParams(configScopeId)));
    openedConfigurationScopeIds.clear();
    analysisReadinessByConfigScopeId.clear();
    rpcClientLogs.clear();
  }

  @Test
  void match_main_branch_by_default() throws ExecutionException, InterruptedException {
    var configScopeId = "match_main_branch_by_default";
    openBoundConfigurationScope(configScopeId, PROJECT_KEY_JAVA);
    waitForAnalysisToBeReady(configScopeId);

    var sonarProjectBranch = backend.getSonarProjectBranchService().getMatchedSonarProjectBranch(new GetMatchedSonarProjectBranchParams(configScopeId)).get();

    await().untilAsserted(() -> assertThat(sonarProjectBranch.getMatchedSonarProjectBranch()).isEqualTo(MAIN_BRANCH_NAME));
  }

  @Test
  void should_use_enterprise_csharp_analyzer_with_sonarcloud() {
    // the project and config scope names do not matter
    var configScopeId = "match_main_branch_by_default";
    openBoundConfigurationScope(configScopeId, PROJECT_KEY_JAVA);
    waitForAnalysisToBeReady(configScopeId);

    var shouldUseEnterpriseAnalyzer = backend.getAnalysisService().shouldUseEnterpriseCSharpAnalyzer(new ShouldUseEnterpriseCSharpAnalyzerParams(configScopeId)).join();

    await().untilAsserted(() -> assertThat(shouldUseEnterpriseAnalyzer.shouldUseEnterpriseAnalyzer()).isTrue());
  }

  @Test
  void getAllProjects() {
    provisionProject("foo-bar", "Foo");
    var getAllProjectsParams = new GetAllProjectsParams(new TransientSonarCloudConnectionDto(SONARCLOUD_ORGANIZATION,
      Either.forLeft(new TokenDto(SONARCLOUD_TOKEN)), region));

    waitAtMost(1, TimeUnit.MINUTES).untilAsserted(() -> assertThat(backend.getConnectionService().getAllProjects(getAllProjectsParams).get().getSonarProjects())
      .extracting(SonarProjectDto::getKey)
      .contains(projectKey("foo-bar")));
  }

  @Test
  void testRuleDescription() throws Exception {
    openBoundConfigurationScope("testRuleDescription", PROJECT_KEY_JAVA);
    waitForAnalysisToBeReady("testRuleDescription");

    var ruleDetails = backend.getRulesService().getEffectiveRuleDetails(new GetEffectiveRuleDetailsParams("testRuleDescription", "java:S106", null)).get();

    assertThat(ruleDetails.details().getDescription().getRight().getTabs().get(0).getContent().getLeft().getHtmlContent())
      .contains("logs serve as a record of events within an application");
  }

  @Test
  void verifyExtendedDescription() throws Exception {
    var configScopeId = "verifyExtendedDescription";
    var ruleKey = "java:S106";

    var extendedDescription = "my dummy extended description";

    WsRequest request = new PostRequest("/api/rules/update")
      .setParam("key", ruleKey)
      .setParam("organization", SONARCLOUD_ORGANIZATION)
      .setParam("markdown_note", extendedDescription);
    try (var response = adminWsClient.wsConnector().call(request)) {
      assertThat(response.code()).isEqualTo(200);
    }

    openBoundConfigurationScope(configScopeId, PROJECT_KEY_JAVA);
    waitForAnalysisToBeReady(configScopeId);
    var ruleDetails = backend.getRulesService().getEffectiveRuleDetails(new GetEffectiveRuleDetailsParams(configScopeId, "java" +
      ":S106", null)).get();
    assertThat(ruleDetails.details().getDescription().getRight().getTabs().get(1).getContent().getLeft().getHtmlContent()).contains(extendedDescription);
  }

  @Test
  void analysisJavascript() {
    var configScopeId = "analysisJavascript";
    restoreProfile("javascript-sonarlint.xml");
    var projectKeyJs = "sample-javascript";
    provisionProject(projectKeyJs, "Sample Javascript");
    associateProjectToQualityProfile(projectKeyJs, "js", "SonarLint IT Javascript");

    openBoundConfigurationScope(configScopeId, projectKeyJs);
    waitForAnalysisToBeReady(configScopeId);
    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKeyJs), "src/Person.js");
    assertThat(issues).hasSize(1);
  }

  @Test
  void analysisPHP() {
    var configScopeId = "analysisPHP";
    restoreProfile("php-sonarlint.xml");
    var projectKeyPhp = "sample-php";
    provisionProject(projectKeyPhp, "Sample PHP");
    associateProjectToQualityProfile(projectKeyPhp, "php", "SonarLint IT PHP");

    openBoundConfigurationScope(configScopeId, projectKeyPhp);
    waitForAnalysisToBeReady(configScopeId);

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKeyPhp), "src/Math.php");
    assertThat(issues).hasSize(1);
  }

  @Test
  void analysisPython() {
    var configScopeId = "analysisPython";
    restoreProfile("python-sonarlint.xml");
    var projectKeyPython = "sample-python";
    provisionProject(projectKeyPython, "Sample Python");
    associateProjectToQualityProfile(projectKeyPython, "py", "SonarLint IT Python");

    openBoundConfigurationScope(configScopeId, projectKeyPython);
    waitForAnalysisToBeReady(configScopeId);

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKeyPython), "src/hello.py");
    assertThat(issues).hasSize(1);
  }

  @Test
  void analysisWeb() {
    var configScopeId = "analysisWeb";
    restoreProfile("web-sonarlint.xml");
    var projectKey = "sample-web";
    provisionProject(projectKey, "Sample Web");
    associateProjectToQualityProfile(projectKey, "web", "SonarLint IT Web");

    openBoundConfigurationScope(configScopeId, projectKey);
    waitForAnalysisToBeReady(configScopeId);

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKey), "src/file.html");

    assertThat(issues).hasSize(1);
  }

  @Test
  @Disabled("Reaction to settings changes is not fully implemented in the new backend, see SLCORE-650")
  void analysisUseConfiguration() {
    var configScopeId = "analysisUseConfiguration";
    openUnboundConfigurationScope(configScopeId);
    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", PROJECT_KEY_JAVA), "src/main/java/foo/Foo.java",
      "sonar.java.binaries", new File("projects/sample-java/target/classes").getAbsolutePath());
    assertThat(issues).hasSize(2);

    try {
      // Override default file suffixes in project props so that input file is not considered as a Java file
      setSettingsMultiValue(projectKey(PROJECT_KEY_JAVA), SONAR_JAVA_FILE_SUFFIXES, ".foo");

      backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams(configScopeId, new BindingConfigurationDto(CONNECTION_ID, projectKey(PROJECT_KEY_JAVA), true)));
      waitForAnalysisToBeReady(configScopeId);

      issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", PROJECT_KEY_JAVA), "src/main/java/foo/Foo.java",
        "sonar.java.binaries", new File("projects/sample-java/target/classes").getAbsolutePath());
      assertThat(issues).isEmpty();
    } finally {
      adminWsClient.settings().reset(new ResetRequest()
        .setKeys(Collections.singletonList(SONAR_JAVA_FILE_SUFFIXES))
        .setComponent(projectKey(PROJECT_KEY_JAVA)));
    }
  }

  @Test
  void downloadUserOrganizations() throws ExecutionException, InterruptedException {
    var response = backend.getConnectionService()
      .listUserOrganizations(new ListUserOrganizationsParams(Either.forLeft(new TokenDto(SONARCLOUD_TOKEN)), region)).get();
    assertThat(response.getUserOrganizations())
      .extracting(OrganizationDto::getKey)
      .contains(SONARCLOUD_ORGANIZATION);
  }

  @Test
  void getOrganization() throws ExecutionException, InterruptedException {
    var response = backend.getConnectionService()
      .getOrganization(new GetOrganizationParams(Either.forLeft(new TokenDto(SONARCLOUD_TOKEN)), SONARCLOUD_ORGANIZATION, region)).get();
    var org = response.getOrganization();
    assertThat(org).isNotNull();
    assertThat(org.getKey()).isEqualTo(SONARCLOUD_ORGANIZATION);
    assertThat(org.getName()).isEqualTo("SonarLint IT Tests");
  }

  @Test
  void analysisRuby() {
    var configScopeId = "analysisRuby";
    restoreProfile("ruby-sonarlint.xml");
    var projectKeyRuby = "sample-ruby";
    provisionProject(projectKeyRuby, "Sample Ruby");
    associateProjectToQualityProfile(projectKeyRuby, "ruby", "SonarLint IT Ruby");

    openBoundConfigurationScope(configScopeId, projectKeyRuby);
    waitForAnalysisToBeReady(configScopeId);

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKeyRuby), "src/hello.rb");
    assertThat(issues).hasSize(1);
  }

  @Test
  void analysisKotlin() {
    var configScopeId = "analysisKotlin";
    restoreProfile("kotlin-sonarlint.xml");
    var projectKeyKotlin = "sample-kotlin";
    provisionProject(projectKeyKotlin, "Sample Kotlin");
    associateProjectToQualityProfile(projectKeyKotlin, "kotlin", "SonarLint IT Kotlin");

    openBoundConfigurationScope(configScopeId, projectKeyKotlin);
    waitForAnalysisToBeReady(configScopeId);

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKeyKotlin), "src/hello.kt");
    assertThat(issues).hasSize(1);
  }

  @Test
  void analysisScala() {
    var configScopeId = "analysisScala";
    restoreProfile("scala-sonarlint.xml");
    var projectKeyScala = "sample-scala";
    provisionProject(projectKeyScala, "Sample Scala");
    associateProjectToQualityProfile(projectKeyScala, "scala", "SonarLint IT Scala");

    openBoundConfigurationScope(configScopeId, projectKeyScala);
    waitForAnalysisToBeReady(configScopeId);

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKeyScala), "src/Hello.scala");
    assertThat(issues).hasSize(1);
  }

  @Test
  void analysisXml() {
    var configScopeId = "analysisXml";
    restoreProfile("xml-sonarlint.xml");
    var projectKeyXml = "sample-xml";
    provisionProject(projectKeyXml, "Sample XML");
    associateProjectToQualityProfile(projectKeyXml, "xml", "SonarLint IT XML");

    openBoundConfigurationScope(configScopeId, projectKeyXml);
    waitForAnalysisToBeReady(configScopeId);

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId, Path.of("projects", projectKeyXml), "src/foo.xml");
    assertThat(issues).hasSize(1);
  }

  @Test
  void analysisCSharp() throws IOException {
    var configScopeId = "analysisCSharp";
    restoreProfile("csharp-sonarlint.xml");
    var projectKeyCSharp = "sample-csharp";
    provisionProject(projectKeyCSharp, "Sample C#");
    associateProjectToQualityProfile(projectKeyCSharp, "cs", "SonarLint IT C#");

    openBoundConfigurationScope(configScopeId, projectKeyCSharp);
    waitForAnalysisToBeReady(configScopeId);

    var baseDir = Path.of("projects", projectKeyCSharp).toRealPath();
    registerFiles(backend, configScopeId, baseDir, "Foo.cs", "Enterprise.cs", "Foo.csproj", "Foo.sln");

    var fooIssues = analyzeUntilIssuesAreRaised(backend, client, configScopeId, baseDir.resolve("Foo.cs"));
    var enterpriseIssues = analyzeUntilIssuesAreRaised(backend, client, configScopeId, baseDir.resolve("Enterprise.cs"));

    assertThat(fooIssues)
      .extracting(RaisedIssueDto::getRuleKey, AnalysisUtils::startLine)
      .containsOnly(
        tuple("csharpsquid:S3903", 1),
        tuple("csharpsquid:S2325", 2),
        tuple("csharpsquid:S1481", 3));
    assertThat(enterpriseIssues)
      .extracting(RaisedIssueDto::getRuleKey, AnalysisUtils::startLine)
      .containsOnly(tuple("csharpsquid:S2259", 5));
  }

  @Test
  // the compile commands file is specific to Unix-like platforms, so skip on Windows
  @DisabledOnOs(OS.WINDOWS)
  void analysisMisraRules(@TempDir Path tmpDir) throws IOException {
    restoreProfile("cpp-misra-sonarlint.xml");
    provisionProject(PROJECT_KEY_MISRA, "Sample MISRA");
    // MISRA rules require Enterprise Cloud org or trying to include them will return 403!
    associateProjectToQualityProfile(PROJECT_KEY_MISRA, "cpp", "SonarLint IT MISRA");

    var configScopeId = "analysisMisraRules";
    openBoundConfigurationScope(configScopeId, PROJECT_KEY_MISRA);
    waitForAnalysisToBeReady(configScopeId);

    var projectDir = Path.of("projects").resolve(PROJECT_KEY_MISRA);
    var filePath = projectDir.resolve("foo.cpp").toAbsolutePath().toString();
    var compileCommandsFilePath = tmpDir.resolve("compile_commands.json");
    Files.writeString(compileCommandsFilePath, """
      [
      {
        "directory": "%s",
        "command": "/usr/bin/c++ -g -std=gnu++20 -fdiagnostics-color=always -o CMakeFiles/untitled.dir/foo.cpp.o -c %s",
        "file": "%s",
        "output": "CMakeFiles/untitled.dir/foo.cpp.o"
      }
      ]""".formatted(projectDir.toAbsolutePath().toString(), filePath, filePath));

    var issues = analyzeAndAwaitIssues(backend, client, configScopeId,
      Path.of("projects", PROJECT_KEY_MISRA), "foo.cpp",
      "sonar.cfamily.compile-commands", compileCommandsFilePath.toAbsolutePath().toString());

    assertThat(issues)
      .extracting(RaisedIssueDto::getRuleKey, RaisedIssueDto::getPrimaryMessage)
      .containsOnly(tuple("cpp:M23_151", "Either add a parameter list or the \"&\" operator to this use of \"f\"."));
  }

  @Test
  void testConnection() throws ExecutionException, InterruptedException {
    var successResponse = backend.getConnectionService()
      .validateConnection(
        new ValidateConnectionParams(new TransientSonarCloudConnectionDto(SONARCLOUD_ORGANIZATION, Either.forLeft(new TokenDto(SONARCLOUD_TOKEN)), region)))
      .get();
    assertThat(successResponse.isSuccess()).isTrue();
    assertThat(successResponse.getMessage()).isEqualTo("Authentication successful");

    var failIfWrongOrg = backend.getConnectionService().validateConnection(
      new ValidateConnectionParams(new TransientSonarCloudConnectionDto("not-exists", Either.forLeft(new TokenDto(SONARCLOUD_TOKEN)), region))).get();
    assertThat(failIfWrongOrg.isSuccess()).isFalse();
    assertThat(failIfWrongOrg.getMessage()).isEqualTo("No organizations found for key: not-exists");

    var failIfWrongCredentials = backend.getConnectionService()
      .validateConnection(new ValidateConnectionParams(new TransientSonarCloudConnectionDto(SONARCLOUD_ORGANIZATION, Either.forLeft(new TokenDto("foo")), region))).get();
    assertThat(failIfWrongCredentials.isSuccess()).isFalse();
    assertThat(failIfWrongCredentials.getMessage()).isEqualTo("Authentication failed");
  }

  private static void openBoundConfigurationScope(String configScopeId, String projectKey) {
    openedConfigurationScopeIds.add(configScopeId);
    backend.getConfigurationService().didAddConfigurationScopes(new DidAddConfigurationScopesParams(
      List.of(new ConfigurationScopeDto(configScopeId, null, true, "My " + configScopeId, new BindingConfigurationDto(CONNECTION_ID, projectKey(projectKey), true)))));
  }

  private static void openUnboundConfigurationScope(String configScopeId) {
    backend.getConfigurationService().didAddConfigurationScopes(new DidAddConfigurationScopesParams(
      List.of(new ConfigurationScopeDto(configScopeId, null, true, "My " + configScopeId, new BindingConfigurationDto(null, null, true)))));
  }

  @Nested
  // TODO Can be removed when switching to Java 16+ and changing prepare() to static
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  class TaintVulnerabilities {
    private static final String PROJECT_KEY_JAVA_TAINT = "sample-java-taint";
    private String projectKey;

    @BeforeAll
    void prepare() throws Exception {
      restoreProfile("java-sonarlint-with-taint.xml");
      this.projectKey = provisionProject(PROJECT_KEY_JAVA_TAINT, "Java With Taint Vulnerabilities");
      associateProjectToQualityProfile(PROJECT_KEY_JAVA_TAINT, "java", "SonarLint Taint Java");
      analyzeMavenProject(projectKey(PROJECT_KEY_JAVA_TAINT), PROJECT_KEY_JAVA_TAINT);
    }

    @Test
    void download_taint_vulnerabilities_for_project() throws ExecutionException, InterruptedException {
      var configScopeId = "download_taint_vulnerabilities_for_project";
      openBoundConfigurationScope(configScopeId, PROJECT_KEY_JAVA_TAINT);
      waitForAnalysisToBeReady(configScopeId);

      // Ensure a vulnerability has been reported on server side. On SonarCloud the taint vulnerability is produced by an
      // asynchronous pipeline that is NOT gated by analysis_reports/is_queue_empty, and on the under-used staging
      // environment the backing services are slow to warm, so the vulnerability and even this search call can take well
      // over the default 10s to settle. Use a generous ceiling - it has no happy-path cost as await() returns as soon as
      // the condition holds.
      var taints = await().atMost(2, TimeUnit.MINUTES).until(
        () -> adminWsClient.issues().search(new SearchRequest().setTypes(List.of("VULNERABILITY")).setComponentKeys(List.of(projectKey(PROJECT_KEY_JAVA_TAINT)))).getIssuesList(),
        issues -> issues.size() == 1);
      // Ensure the source is available, it can take some time to propagate after the analysis, especially on SQC US
      await().atMost(2, TimeUnit.MINUTES).untilAsserted(() -> {
        try {
          var rawSource = adminWsClient.sources().raw(new RawRequest().setKey(projectKey + ":src/main/java/foo/DbHelper.java"));
          assertThat(rawSource).isNotEmpty();
        } catch (Exception e) {
          fail("The source is not yet available", e);
        }
      });

      var issueKey = taints.getFirst().getKey();

      var taintVulnerabilities = backend.getTaintVulnerabilityTrackingService().listAll(new ListAllParams(configScopeId, true)).get().getTaintVulnerabilities();

      assertThat(taintVulnerabilities).hasSize(1);
      var taintVulnerability = taintVulnerabilities.getFirst();
      assertThat(taintVulnerability.getSonarServerKey()).isEqualTo(issueKey);
      assertThat(taintVulnerability.getRuleKey()).isEqualTo("javasecurity:S3649");
      assertThat(taintVulnerability.getTextRange().getHash()).isEqualTo(hash("statement.executeQuery(query)"));
      assertThat(taintVulnerability.getRuleDescriptionContextKey()).isNull();
      assertThat(taintVulnerability.getSeverityMode().isRight()).isTrue();
      assertThat(taintVulnerability.getSeverityMode().getRight().getCleanCodeAttribute()).isEqualTo(CleanCodeAttribute.COMPLETE);
      assertThat(taintVulnerability.getSeverityMode().getRight().getImpacts().getFirst()).extracting("softwareQuality", "impactSeverity").containsExactly(SoftwareQuality.SECURITY,
        ImpactSeverity.MEDIUM);
      assertThat(taintVulnerability.getFlows()).isNotEmpty();
      assertThat(taintVulnerability.isOnNewCode()).isTrue();
      // the feature is not enabled for our org
      assertThat(taintVulnerability.isAiCodeFixable()).isFalse();
      var flow = taintVulnerability.getFlows().getFirst();
      assertThat(flow.getLocations()).isNotEmpty();
      assertThat(flow.getLocations().getFirst().getTextRange().getHash()).isEqualTo(hash("statement.executeQuery(query)"));
      assertThat(flow.getLocations().getLast().getTextRange().getHash()).isIn(hash("request.getParameter(\"user\")"),
        hash("request.getParameter(\"pass\")"));
    }

    @Test
    void taint_vulnerability_marked_as_false_positive_on_server_is_resolved() {
      var configScopeId = "taint_vulnerability_marked_as_false_positive_on_server_is_resolved";
      var taints = await().atMost(2, TimeUnit.MINUTES).until(
        () -> adminWsClient.issues().search(new SearchRequest().setTypes(List.of("VULNERABILITY")).setComponentKeys(List.of(projectKey(PROJECT_KEY_JAVA_TAINT)))).getIssuesList(),
        issues -> issues.size() == 1);
      var issueKey = taints.getFirst().getKey();

      // The tests of this class share the same project, so the taint vulnerability is only resolved for the duration of this test
      adminWsClient.issues().doTransition(new DoTransitionRequest().setIssue(issueKey).setTransition("falsepositive"));
      try {
        openBoundConfigurationScope(configScopeId, PROJECT_KEY_JAVA_TAINT);
        waitForAnalysisToBeReady(configScopeId);

        // the taint search request of SonarQube Cloud returns the resolution in the issueStatus field
        await().atMost(1, TimeUnit.MINUTES).untilAsserted(() -> assertThat(
          backend.getTaintVulnerabilityTrackingService().listAll(new ListAllParams(configScopeId, true)).get().getTaintVulnerabilities())
          .extracting(TaintVulnerabilityDto::getSonarServerKey, TaintVulnerabilityDto::isResolved, TaintVulnerabilityDto::getResolutionStatus)
          .containsExactly(tuple(issueKey, true, ResolutionStatus.FALSE_POSITIVE)));
      } finally {
        adminWsClient.issues().doTransition(new DoTransitionRequest().setIssue(issueKey).setTransition("reopen"));
      }
    }
  }

  private static void waitForAnalysisToBeReady(String configScopeId) {
    await().atMost(1, TimeUnit.MINUTES).untilAsserted(() -> assertThat(analysisReadinessByConfigScopeId).containsEntry(configScopeId, true));
  }

  private void setSettingsMultiValue(@Nullable String moduleKey, String key, String value) {
    adminWsClient.settings().set(new SetRequest()
      .setKey(key)
      .setValues(Collections.singletonList(value))
      .setComponent(moduleKey));
  }

  public static WsClient newAdminWsClient() {
    return WsClientFactories.getDefault().newClient(Http1WsConnector.newBuilder()
      .url(SONARCLOUD_STAGING_URL.toString())
      .token(SONARCLOUD_TOKEN)
      .build());
  }

  /**
   * Triggers a cold start of the file-sources Lambda by issuing a blocking request to it, so a subsequent analysis hits
   * a warm instance. Best-effort: any response (incl. an error) means the Lambda is up, so we ignore the outcome and
   * never fail on it. See {@link #analyzeMavenProject} for why this is needed.
   */
  private static void warmUpFileSourcesLambda() {
    try (var response = adminWsClient.wsConnector().call(new GetRequest("private/source-files"))) {
      response.content();
    } catch (Exception e) {
      // ignored on purpose - the request only needs to reach the lambda to trigger its cold start
    }
  }

  private static final int ANALYSIS_MAX_ATTEMPTS = 3;

  private static void analyzeMavenProject(String projectKey, String projectDirName) throws IOException {
    var projectDir = Paths.get("projects/" + projectDirName).toAbsolutePath();
    // The file-sources Lambda backing batch/project can be cold on the under-used staging environment; its first call
    // may time out server-side and surface as a transient 500 on batch/project that crashes the scanner. Issuing a
    // blocking warmup request right before the scan keeps the analysis deterministic. As a safety net for the same
    // kind of transient staging 500, the analysis itself is retried a few times before giving up.
    warmUpFileSourcesLambda();
    for (var attempt = 1; attempt <= ANALYSIS_MAX_ATTEMPTS; attempt++) {
      try {
        runMaven(projectDir, "clean", "package", "sonar:sonar",
          "-Dsonar.projectKey=" + projectKey,
          "-Dsonar.host.url=" + SONARCLOUD_STAGING_URL,
          "-Dsonar.organization=" + SONARCLOUD_ORGANIZATION,
          "-Dsonar.token=" + SONARCLOUD_TOKEN,
          "-Dsonar.scm.disabled=true",
          "-Dsonar.branch.autoconfig.disabled=true");
        break;
      } catch (ExecuteException e) {
        if (attempt == ANALYSIS_MAX_ATTEMPTS) {
          throw e;
        }
        System.out.println("Analysis of " + projectKey + " failed on attempt " + attempt + "/" + ANALYSIS_MAX_ATTEMPTS + ", retrying: " + e.getMessage());
      }
    }

    waitAtMost(1, TimeUnit.MINUTES).until(() -> {
      var request = new GetRequest("api/analysis_reports/is_queue_empty");
      try (var response = adminWsClient.wsConnector().call(request)) {
        return "true".equals(response.content());
      }
    });
  }

  private static void runMaven(Path workDir, String... args) throws IOException {
    CommandLine cmdLine;
    if (SystemUtils.IS_OS_WINDOWS) {
      cmdLine = CommandLine.parse("cmd.exe");
      cmdLine.addArguments("/c");
      cmdLine.addArguments("mvn");
    } else {
      cmdLine = CommandLine.parse("mvn");
    }

    cmdLine.addArguments(new String[] {"--batch-mode", "--show-version", "--errors"});
    cmdLine.addArguments(args);
    var executor = new DefaultExecutor();
    executor.setWorkingDirectory(workDir.toFile());
    var exitValue = executor.execute(cmdLine);
    assertThat(exitValue).isZero();
  }

  private static void assertIsOk(WsResponse response) {
    var code = response.code();
    assertThat(code)
      .withFailMessage(() -> "Expected an HTTP call to have an OK code, got: " + code)
      // This is an approximation for "non error codes" - 200, 201, 204... + possible redirects
      .isBetween(200, 399);
  }

  private static MockSonarLintRpcClientDelegate newDummySonarLintClient() {
    return new MockSonarLintRpcClientDelegate() {

      @Override
      public Either<TokenDto, UsernamePasswordDto> getCredentials(String connectionId) throws ConnectionNotFoundException {
        if (connectionId.equals(CONNECTION_ID)) {
          return Either.forLeft(new TokenDto(SONARCLOUD_TOKEN));
        }
        return super.getCredentials(connectionId);
      }

      @Override
      public void didChangeAnalysisReadiness(Set<String> configurationScopeIds, boolean areReadyForAnalysis) {
        analysisReadinessByConfigScopeId.putAll(configurationScopeIds.stream().collect(Collectors.toMap(Function.identity(), k -> areReadyForAnalysis)));
      }

      @Override
      public void log(LogParams params) {
        System.out.println(params);
        rpcClientLogs.add(params);
      }
    };
  }

}
