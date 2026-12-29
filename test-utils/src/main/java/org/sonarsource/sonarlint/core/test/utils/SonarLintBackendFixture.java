/*
 * SonarLint Core - Test Utils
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
package org.sonarsource.sonarlint.core.test.utils;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.rpc.client.ConfigScopeNotFoundException;
import org.sonarsource.sonarlint.core.rpc.client.SonarLintCancelChecker;
import org.sonarsource.sonarlint.core.rpc.client.SonarLintRpcClientDelegate;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingSuggestionDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.ConfigurationScopeDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.DidAddConfigurationScopesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.SonarCloudConnectionConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.SonarQubeConnectionConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.CSharpRuntime;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.ClientConstantInfoDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.HttpConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStatusDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.JsTsRequirementsDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.LanguageSpecificRequirements;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.SonarCloudAlternativeEnvironmentDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.SonarQubeCloudRegionDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.SslConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.TelemetryClientConstantAttributesDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.TelemetryMigrationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.log.LogLevel;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.StandaloneRuleConfigDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.tracking.DependencyRiskDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.tracking.TaintVulnerabilityDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.binding.AssistBindingParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.binding.AssistBindingResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.binding.NoBindingSuggestionFoundParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.AssistCreatingConnectionParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.AssistCreatingConnectionResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.ConnectionSuggestionDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.embeddedserver.EmbeddedServerStartedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.event.DidReceiveServerHotspotEvent;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fix.FixSuggestionDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.ShowHotspotsMigrationMessageParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.HotspotDetailsDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.RaisedHotspotDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.GetProxyPasswordAuthenticationResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.ProxyDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.X509CertificateDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.IssueDetailsDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.log.LogParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.plugin.DidChangePluginStatusesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.message.MessageType;
import org.sonarsource.sonarlint.core.rpc.protocol.client.message.ShowSoonUnsupportedMessageParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.progress.ReportProgressParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.progress.StartProgressParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.sca.DidChangeDependencyRisksParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.smartnotification.ShowSmartNotificationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.taint.vulnerability.DidChangeTaintVulnerabilitiesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.TelemetryClientLiveAttributesResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Either;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.rpc.protocol.common.SonarCloudRegion;
import org.sonarsource.sonarlint.core.rpc.protocol.common.TokenDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.UsernamePasswordDto;
import org.sonarsource.sonarlint.core.test.utils.plugins.Plugin;
import org.sonarsource.sonarlint.core.test.utils.server.ServerFixture;
import org.sonarsource.sonarlint.core.test.utils.storage.ConfigurationScopeStorageFixture;
import org.sonarsource.sonarlint.core.test.utils.storage.StorageFixture;
import org.sonarsource.sonarlint.core.test.utils.storage.TestDatabase;

import static java.util.Collections.emptyMap;
import static java.util.Collections.emptySet;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.sonarsource.sonarlint.core.labs.IdeLabsSpringConfig.PROPERTY_IDE_LABS_SUBSCRIPTION_URL;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.GESSIE_TELEMETRY;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.TELEMETRY;
import static org.sonarsource.sonarlint.core.telemetry.TelemetrySpringConfig.PROPERTY_TELEMETRY_ENDPOINT;
import static org.sonarsource.sonarlint.core.telemetry.gessie.GessieSpringConfig.PROPERTY_GESSIE_ENDPOINT;
import static org.sonarsource.sonarlint.core.test.utils.storage.StorageFixture.newStorage;

public class SonarLintBackendFixture {

  public static final String USER_AGENT_FOR_TESTS = "SonarLintBackendFixture";

  private SonarLintBackendFixture() {
    // utility class
  }

  public static SonarLintBackendBuilder newBackend() {
    return newBackend(null);
  }

  public static SonarLintBackendBuilder newBackend(@Nullable Consumer<SonarLintTestRpcServer> afterStartCallback) {
    return new SonarLintBackendBuilder(afterStartCallback);
  }

  public static SonarLintClientBuilder newFakeClient() {
    return new SonarLintClientBuilder();
  }

  public static class SonarLintBackendBuilder {
    private final Consumer<SonarLintTestRpcServer> afterStartCallback;
    private final List<SonarQubeConnectionConfigurationDto> sonarQubeConnections = new ArrayList<>();
    private final List<SonarCloudConnectionConfigurationDto> sonarCloudConnections = new ArrayList<>();
    private final List<ConfigurationScopeDto> configurationScopes = new ArrayList<>();
    private final List<ConfigurationScopeStorageFixture.ConfigurationScopeStorageBuilder> configurationScopeStorages = new ArrayList<>();
    private final Set<Path> embeddedPluginPaths = new HashSet<>();
    private final Map<String, Path> connectedModeEmbeddedPluginPathsByKey = new HashMap<>();
    private final Set<Language> enabledLanguages = EnumSet.noneOf(Language.class);
    private final Set<Language> extraEnabledLanguagesInConnectedMode = EnumSet.noneOf(Language.class);
    @Nullable
    private Set<Language> standaloneEnabledLanguages;
    private final Set<String> disabledPluginKeysForAnalysis = new HashSet<>();
    private final Set<BackendCapability> backendCapabilities = EnumSet.noneOf(BackendCapability.class);
    private Path customStorageRoot;
    @Nullable
    private Path storageSnapshot;
    private Path customUserHome;
    private String userAgent = USER_AGENT_FOR_TESTS;
    private String clientName = "SonarLint Backend Fixture";

    private final Map<String, StandaloneRuleConfigDto> standaloneConfigByKey = new HashMap<>();
    private final List<StorageFixture.StorageBuilder> serverStorages = new ArrayList<>();
    private boolean isFocusOnNewCode;

    private final Map<SonarCloudRegion, RegionUris> regionUrisByRegion = new EnumMap<>(SonarCloudRegion.class);

    private Duration responseTimeout;
    private Path keyStorePath;
    private String keyStorePassword;
    private String keyStoreType;
    private boolean automaticAnalysisEnabled = true;
    private TelemetryMigrationDto telemetryMigration;
    private LanguageSpecificRequirements languageSpecificRequirements;
    private final List<Consumer<SonarLintTestRpcServer>> beforeInitializeCallbacks = new ArrayList<>();
    private LogLevel logLevel = LogLevel.DEBUG;
    private String productKey = "integrationTests";

    public SonarLintBackendBuilder(@Nullable Consumer<SonarLintTestRpcServer> afterStartCallback) {
      this.afterStartCallback = afterStartCallback;
    }

    public SonarLintBackendBuilder withSonarQubeConnection() {
      return withSonarQubeConnection("connectionId");
    }

    public SonarLintBackendBuilder withSonarQubeConnection(String connectionId) {
      return withSonarQubeConnection(connectionId, "http://not-used", true, null);
    }

    public SonarLintBackendBuilder withSonarQubeConnection(String connectionId, Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      return withSonarQubeConnection(connectionId, "http://not-used", true, storageBuilder);
    }

    public SonarLintBackendBuilder withSonarQubeConnection(String connectionId, String serverUrl) {
      return withSonarQubeConnection(connectionId, serverUrl, true, null);
    }

    public SonarLintBackendBuilder withSonarQubeConnection(String connectionId, String serverUrl, Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      return withSonarQubeConnection(connectionId, serverUrl, true, storageBuilder);
    }

    public SonarLintBackendBuilder withSonarQubeConnection(String connectionId, ServerFixture.Server server) {
      return withSonarQubeConnection(connectionId, server.baseUrl(), true, null);
    }

    public SonarLintBackendBuilder withSonarQubeConnection(String connectionId, ServerFixture.Server server, Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      return withSonarQubeConnection(connectionId, server.baseUrl(), true, storageBuilder);
    }

    public SonarLintBackendBuilder withSonarQubeConnectionAndNotifications(String connectionId, String serverUrl) {
      return withSonarQubeConnection(connectionId, serverUrl, false, null);
    }

    public SonarLintBackendBuilder withSonarQubeConnectionAndNotifications(String connectionId, String serverUrl, Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      return withSonarQubeConnection(connectionId, serverUrl, false, storageBuilder);
    }

    public SonarLintBackendBuilder withSonarCloudConnectionAndNotifications(String connectionId, String organisationKey, Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      return withSonarCloudConnection(connectionId, organisationKey, false, storageBuilder);
    }

    private SonarLintBackendBuilder withSonarQubeConnection(String connectionId, String serverUrl, boolean disableNotifications,
      @Nullable Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      if (storageBuilder != null) {
        var storage = newStorage(connectionId);
        storageBuilder.accept(storage);
        serverStorages.add(storage);
      }
      sonarQubeConnections.add(new SonarQubeConnectionConfigurationDto(connectionId, serverUrl, disableNotifications));
      return this;
    }

    // use only when the storage needs to be present but not the corresponding connection
    public SonarLintBackendBuilder withStorage(String connectionId, Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      var storage = newStorage(connectionId);
      storageBuilder.accept(storage);
      serverStorages.add(storage);
      return this;
    }

    public SonarLintBackendBuilder withSonarQubeCloudEuRegionUri(String uri) {
      return updateRegionUris(SonarCloudRegion.EU, uris -> uris.withUri(uri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudEuRegionApiUri(String apiUri) {
      return updateRegionUris(SonarCloudRegion.EU, uris -> uris.withApiUri(apiUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudEuRegionWebSocketUri(URI webSocketUri) {
      return updateRegionUris(SonarCloudRegion.EU, uris -> uris.withWebSocketUri(webSocketUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudEuRegionCdnUri(String cdnUri) {
      return updateRegionUris(SonarCloudRegion.EU, uris -> uris.withCdnUri(cdnUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudUsRegionUri(String uri) {
      return updateRegionUris(SonarCloudRegion.US, uris -> uris.withUri(uri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudUsRegionApiUri(String apiUri) {
      return updateRegionUris(SonarCloudRegion.US, uris -> uris.withApiUri(apiUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudUsRegionWebSocketUri(URI webSocketUri) {
      return updateRegionUris(SonarCloudRegion.US, uris -> uris.withWebSocketUri(webSocketUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudUsRegionCdnUri(String cdnUri) {
      return updateRegionUris(SonarCloudRegion.US, uris -> uris.withCdnUri(cdnUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudAuRegionUri(String uri) {
      return updateRegionUris(SonarCloudRegion.AU, uris -> uris.withUri(uri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudAuRegionApiUri(String apiUri) {
      return updateRegionUris(SonarCloudRegion.AU, uris -> uris.withApiUri(apiUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudAuRegionWebSocketUri(URI webSocketUri) {
      return updateRegionUris(SonarCloudRegion.AU, uris -> uris.withWebSocketUri(webSocketUri));
    }

    public SonarLintBackendBuilder withSonarQubeCloudAuRegionCdnUri(String cdnUri) {
      return updateRegionUris(SonarCloudRegion.AU, uris -> uris.withCdnUri(cdnUri));
    }

    private SonarLintBackendBuilder updateRegionUris(SonarCloudRegion region, UnaryOperator<RegionUris> update) {
      regionUrisByRegion.put(region, update.apply(regionUrisByRegion.getOrDefault(region, RegionUris.EMPTY)));
      return this;
    }

    public SonarLintBackendBuilder withSonarCloudConnection(String connectionId, String organizationKey, boolean disableNotifications,
      @Nullable Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      return withSonarCloudConnection(connectionId, organizationKey, SonarCloudRegion.EU.name(), disableNotifications, storageBuilder);
    }

    public SonarLintBackendBuilder withSonarCloudConnection(String connectionId, String organizationKey, String region, boolean disableNotifications,
      @Nullable Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      if (storageBuilder != null) {
        var storage = newStorage(connectionId);
        storageBuilder.accept(storage);
        serverStorages.add(storage);
      }
      sonarCloudConnections.add(new SonarCloudConnectionConfigurationDto(connectionId, organizationKey,
        SonarCloudRegion.valueOf(region), disableNotifications));
      return this;
    }

    public SonarLintBackendBuilder withSonarCloudConnection(String connectionId, String organizationKey, boolean disableNotifications,
      @Nullable Consumer<StorageFixture.StorageBuilder> storageBuilder, SonarCloudRegion region) {
      if (storageBuilder != null) {
        var storage = newStorage(connectionId);
        storageBuilder.accept(storage);
        serverStorages.add(storage);
      }
      sonarCloudConnections.add(new SonarCloudConnectionConfigurationDto(connectionId, organizationKey,
        region, disableNotifications));
      return this;
    }

    public SonarLintBackendBuilder withSonarCloudConnection(String connectionId) {
      return withSonarCloudConnection(connectionId, "orgKey");
    }

    public SonarLintBackendBuilder withSonarCloudConnection(String connectionId, Consumer<StorageFixture.StorageBuilder> storageBuilder) {
      return withSonarCloudConnection(connectionId, "orgKey", true, storageBuilder);
    }

    public SonarLintBackendBuilder withSonarCloudConnection(String connectionId, String organizationKey) {
      return withSonarCloudConnection(connectionId, organizationKey, true, null);
    }

    public SonarLintBackendBuilder withSonarCloudConnection(String connectionId, String organizationKey, String region) {
      return withSonarCloudConnection(connectionId, organizationKey, region, true, null);
    }

    public SonarLintBackendBuilder withUnboundConfigScope(String configurationScopeId) {
      return withUnboundConfigScope(configurationScopeId, configurationScopeId);
    }

    public SonarLintBackendBuilder withUnboundConfigScope(String configurationScopeId, String name) {
      return withUnboundConfigScope(configurationScopeId, name, null);
    }

    public SonarLintBackendBuilder withUnboundConfigScope(String configurationScopeId, String name, @Nullable String parentId) {
      return withConfigScope(configurationScopeId, name, parentId, new BindingConfigurationDto(null, null, false));
    }

    public SonarLintBackendBuilder withBoundConfigScope(String configurationScopeId, String connectionId, String projectKey) {
      return withConfigScope(configurationScopeId, configurationScopeId, null, new BindingConfigurationDto(connectionId, projectKey, false));
    }

    public SonarLintBackendBuilder withBoundConfigScope(String configurationScopeId, String connectionId, String projectKey,
      Consumer<ConfigurationScopeStorageFixture.ConfigurationScopeStorageBuilder> storageBuilder) {
      return withConfigScope(configurationScopeId, configurationScopeId, null, new BindingConfigurationDto(connectionId, projectKey, false), storageBuilder);
    }

    public SonarLintBackendBuilder withChildConfigScope(String configurationScopeId, @Nullable String parentScopeId) {
      return withConfigScope(configurationScopeId, configurationScopeId, parentScopeId, new BindingConfigurationDto(null, null, false));
    }

    public SonarLintBackendBuilder withConfigScope(String configurationScopeId, String name, @Nullable String parentScopeId, BindingConfigurationDto bindingConfiguration) {
      return withConfigScope(configurationScopeId, name, parentScopeId, bindingConfiguration, null);
    }

    public SonarLintBackendBuilder withConfigScope(String configurationScopeId, String name, @Nullable String parentScopeId, BindingConfigurationDto bindingConfiguration,
      @Nullable Consumer<ConfigurationScopeStorageFixture.ConfigurationScopeStorageBuilder> storageBuilder) {
      if (storageBuilder != null) {
        var builder = ConfigurationScopeStorageFixture.newBuilder(configurationScopeId);
        storageBuilder.accept(builder);
        configurationScopeStorages.add(builder);
      }
      configurationScopes.add(new ConfigurationScopeDto(configurationScopeId, parentScopeId, true, name, bindingConfiguration));
      return this;
    }

    public SonarLintBackendBuilder withStandaloneEmbeddedPluginAndEnabledLanguage(Plugin plugin) {
      var builder = withStandaloneEmbeddedPlugin(plugin);
      for (var language : plugin.getLanguages()) {
        builder = builder.withEnabledLanguageInStandaloneMode(language);
      }
      return builder;
    }

    public SonarLintBackendBuilder withStandaloneEmbeddedPlugin(Plugin plugin) {
      return withStandaloneEmbeddedPlugin(plugin.getPath());
    }

    public SonarLintBackendBuilder withStandaloneEmbeddedPlugin(Path pluginPath) {
      this.embeddedPluginPaths.add(pluginPath);
      return this;
    }

    public SonarLintBackendBuilder withConnectedEmbeddedPluginAndEnabledLanguage(Plugin plugin) {
      this.embeddedPluginPaths.add(plugin.getPath());
      this.connectedModeEmbeddedPluginPathsByKey.put(plugin.getPluginKey(), plugin.getPath());
      var builder = this;
      for (var language : plugin.getLanguages()) {
        builder = builder.withEnabledLanguageInStandaloneMode(language);
      }
      return builder;
    }

    public SonarLintBackendBuilder withEnabledLanguageInStandaloneMode(Language language) {
      this.enabledLanguages.add(language);
      return this;
    }

    /**
     * The standalone language selection sent as {@code InitializeParams.standaloneEnabledLanguages}. Not calling this method sends
     * {@code null}, which enables every language of the standalone catalog.
     */
    public SonarLintBackendBuilder withStandaloneEnabledLanguages(Language... languages) {
      this.standaloneEnabledLanguages = languages.length == 0 ? EnumSet.noneOf(Language.class) : EnumSet.copyOf(Set.of(languages));
      return this;
    }

    public SonarLintBackendBuilder withExtraEnabledLanguagesInConnectedMode(Language language) {
      this.extraEnabledLanguagesInConnectedMode.add(language);
      return this;
    }

    public SonarLintBackendBuilder withDisabledPluginsForAnalysis(String pluginKey) {
      this.disabledPluginKeysForAnalysis.add(pluginKey);
      return this;
    }

    public SonarLintBackendBuilder withBackendCapability(BackendCapability... capabilities) {
      this.backendCapabilities.addAll(Arrays.asList(capabilities));
      return this;
    }

    public SonarLintBackendBuilder withStandaloneRuleConfig(String ruleKey, boolean isActive, Map<String, String> params) {
      this.standaloneConfigByKey.put(ruleKey, new StandaloneRuleConfigDto(isActive, params));
      return this;
    }

    public SonarLintBackendBuilder withStorageRoot(Path storageRoot) {
      this.customStorageRoot = storageRoot;
      return this;
    }

    /**
     * Start the backend on a copy of a storage snapshot (a folder containing an {@code h2} subfolder), e.g. one written by a previous release.
     * The database is handed to the backend untouched: no test migration runs before startup, so it cannot be combined with storage builders that populate the database.
     */
    public SonarLintBackendBuilder withStorageSnapshot(Path snapshotDirectory) {
      this.storageSnapshot = snapshotDirectory;
      return this;
    }

    public SonarLintBackendBuilder withUserHome(Path userHome) {
      this.customUserHome = userHome;
      return this;
    }

    public SonarLintBackendBuilder withUserAgent(String userAgent) {
      this.userAgent = userAgent;
      return this;
    }

    public SonarLintBackendBuilder withClientName(String clientName) {
      this.clientName = clientName;
      return this;
    }

    public SonarLintBackendBuilder withFocusOnNewCode() {
      isFocusOnNewCode = true;
      return this;
    }

    public SonarLintBackendBuilder withClientNodeJsPath(Path clientNodeJsPath) {
      languageSpecificRequirements = new LanguageSpecificRequirements(new JsTsRequirementsDto(clientNodeJsPath, null), csharpRuntime());
      return this;
    }

    public SonarLintBackendBuilder withEslintBridgeServerBundlePath(Path eslintBridgeServerBundlePath) {
      languageSpecificRequirements = new LanguageSpecificRequirements(new JsTsRequirementsDto(null, eslintBridgeServerBundlePath), csharpRuntime());
      return this;
    }

    public SonarLintBackendBuilder withCSharpRuntime(CSharpRuntime csharpRuntime) {
      languageSpecificRequirements = new LanguageSpecificRequirements(
        languageSpecificRequirements == null ? null : languageSpecificRequirements.getJsTsRequirements(), csharpRuntime);
      return this;
    }

    private CSharpRuntime csharpRuntime() {
      return languageSpecificRequirements == null ? null : languageSpecificRequirements.getCsharpRuntime();
    }

    public SonarLintBackendBuilder withNoLanguageSpecificRequirements() {
      languageSpecificRequirements = null;
      return this;
    }

    public SonarLintBackendBuilder withHttpResponseTimeout(Duration responseTimeout) {
      this.responseTimeout = responseTimeout;
      return this;
    }

    public SonarLintBackendBuilder withKeyStore(Path keyStorePath, String password, String storeType) {
      this.keyStorePath = keyStorePath;
      this.keyStorePassword = password;
      this.keyStoreType = storeType;
      return this;
    }

    public SonarLintBackendBuilder withTelemetryEnabled() {
      return withTelemetryEnabled("http://telemetryEndpoint.sonarlint");
    }

    public SonarLintBackendBuilder withTelemetryEnabled(String endpointUrl) {
      this.backendCapabilities.add(TELEMETRY);
      System.setProperty(PROPERTY_TELEMETRY_ENDPOINT, endpointUrl);
      return this;
    }

    public SonarLintBackendBuilder withGessieTelemetryEnabled(String endpointUrl) {
      this.backendCapabilities.add(GESSIE_TELEMETRY);
      System.setProperty(PROPERTY_GESSIE_ENDPOINT, endpointUrl);
      return this;
    }

    public SonarLintBackendBuilder withIdeLabsSubscriptionUrl(String ideLabsSubscriptionUrl) {
      System.setProperty(PROPERTY_IDE_LABS_SUBSCRIPTION_URL, ideLabsSubscriptionUrl);
      return this;
    }

    public SonarLintBackendBuilder withAutomaticAnalysisEnabled(boolean enabled) {
      this.automaticAnalysisEnabled = enabled;
      return this;
    }

    public SonarLintBackendBuilder withTelemetryMigration(TelemetryMigrationDto telemetryMigration) {
      this.telemetryMigration = telemetryMigration;
      return this;
    }

    public SonarLintBackendBuilder withLogLevel(LogLevel logLevel) {
      this.logLevel = logLevel;
      return this;
    }

    public SonarLintBackendBuilder withProductKey(String productKey) {
      this.productKey = productKey;
      return this;
    }

    public SonarLintBackendBuilder beforeInitialize(Consumer<SonarLintTestRpcServer> backendConsumer) {
      this.beforeInitializeCallbacks.add(backendConsumer);
      return this;
    }

    public SonarLintTestRpcServer start(SonarLintRpcClientDelegate client) {
      var sonarlintUserHome = customUserHome == null ? tempDirectory("slUserHome") : customUserHome;
      var workDir = tempDirectory("work");
      var storageParentPath = customStorageRoot == null ? tempDirectory("storage") : customStorageRoot.getParent();
      var storageRoot = storageParentPath.resolve("storage");
      try {
        if (storageSnapshot != null) {
          copyStorageSnapshot(storageSnapshot, storageRoot);
        } else {
          var database = new TestDatabase(storageRoot);
          serverStorages.forEach(storage -> storage.populate(storageParentPath, database));
          if (!configurationScopeStorages.isEmpty()) {
            configurationScopeStorages.forEach(storage -> storage.populate(database));
          }
          database.shutdown();
        }
        var sonarLintBackend = new SonarLintTestRpcServer(client);
        beforeInitializeCallbacks.forEach(callback -> callback.accept(sonarLintBackend));
        var telemetryInitDto = new TelemetryClientConstantAttributesDto(productKey, productKey,
          "1.2.3", "4.5.6", emptyMap());
        var clientInfo = new ClientConstantInfoDto(clientName, userAgent);

        var alternativeRegions = new EnumMap<SonarCloudRegion, SonarQubeCloudRegionDto>(SonarCloudRegion.class);
        for (var region : SonarCloudRegion.values()) {
          var uris = regionUrisByRegion.getOrDefault(region, RegionUris.EMPTY);
          alternativeRegions.put(region, new SonarQubeCloudRegionDto(createUriFromString(uris.uri()), createUriFromString(uris.apiUri()), uris.webSocketUri(),
            createUriFromString(uris.cdnUri())));
        }
        var sonarCloudAlternativeEnvironment = new SonarCloudAlternativeEnvironmentDto(Map.copyOf(alternativeRegions));

        var sslConfiguration = new SslConfigurationDto(null, null, null, keyStorePath, keyStorePassword, keyStoreType);
        var httpConfiguration = new HttpConfigurationDto(sslConfiguration, null, null, null, responseTimeout);
        sonarLintBackend
          .initialize(new InitializeParams(clientInfo, telemetryInitDto, httpConfiguration,
            sonarCloudAlternativeEnvironment,
            backendCapabilities,
            storageRoot, workDir, embeddedPluginPaths, connectedModeEmbeddedPluginPathsByKey,
            enabledLanguages, extraEnabledLanguagesInConnectedMode, disabledPluginKeysForAnalysis, sonarQubeConnections, sonarCloudConnections, sonarlintUserHome.toString(),
            standaloneConfigByKey, isFocusOnNewCode, languageSpecificRequirements, automaticAnalysisEnabled, telemetryMigration, logLevel, standaloneEnabledLanguages))
          .get();
        sonarLintBackend.getConfigurationService().didAddConfigurationScopes(new DidAddConfigurationScopesParams(configurationScopes));
        if (afterStartCallback != null) {
          afterStartCallback.accept(sonarLintBackend);
        }
        return sonarLintBackend;
      } catch (Exception e) {
        throw new IllegalStateException("Cannot initialize the backend", e);
      }
    }

    private void copyStorageSnapshot(Path snapshotDirectory, Path storageRoot) throws IOException {
      if (!serverStorages.isEmpty() || !configurationScopeStorages.isEmpty()) {
        throw new IllegalStateException("A storage snapshot cannot be combined with storage builders, as populating them would migrate the snapshot before the backend starts");
      }
      var snapshotH2 = snapshotDirectory.resolve("h2");
      if (!Files.isDirectory(snapshotH2)) {
        throw new IllegalArgumentException("No 'h2' folder in storage snapshot " + snapshotDirectory);
      }
      org.apache.commons.io.FileUtils.copyDirectory(snapshotH2.toFile(), storageRoot.resolve("h2").toFile());
    }

    private record RegionUris(@Nullable String uri, @Nullable String apiUri, @Nullable URI webSocketUri, @Nullable String cdnUri) {
      private static final RegionUris EMPTY = new RegionUris(null, null, null, null);

      private RegionUris withUri(String uri) {
        return new RegionUris(uri, apiUri, webSocketUri, cdnUri);
      }

      private RegionUris withApiUri(String apiUri) {
        return new RegionUris(uri, apiUri, webSocketUri, cdnUri);
      }

      private RegionUris withWebSocketUri(URI webSocketUri) {
        return new RegionUris(uri, apiUri, webSocketUri, cdnUri);
      }

      private RegionUris withCdnUri(String cdnUri) {
        return new RegionUris(uri, apiUri, webSocketUri, cdnUri);
      }
    }

    private static URI createUriFromString(@Nullable String uri) {
      return uri == null ? null : URI.create(uri);
    }

    private static Path tempDirectory(String prefix) {
      try {
        return Files.createTempDirectory(prefix);
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    }

    public SonarLintTestRpcServer start() {
      return start(newFakeClient().build());
    }
  }

  public static class SonarLintClientBuilder {
    private final Map<String, Either<TokenDto, UsernamePasswordDto>> credentialsByConnectionId = new HashMap<>();
    private boolean printLogsToStdOut;
    private final Map<String, Path> baseDirsByConfigScope = new HashMap<>();
    private final Map<String, List<ClientFileDto>> initialFilesByConfigScope = new HashMap<>();
    private final Map<String, String> matchedBranchPerScopeId = new HashMap<>();
    private final Map<String, Set<String>> fileExclusionsByConfigScope = new HashMap<>();

    public SonarLintClientBuilder withCredentials(String connectionId, String user, String password) {
      credentialsByConnectionId.put(connectionId, Either.forRight(new UsernamePasswordDto(user, password)));
      return this;
    }

    public SonarLintClientBuilder withToken(String connectionId, String token) {
      credentialsByConnectionId.put(connectionId, Either.forLeft(new TokenDto(token)));
      return this;
    }

    public SonarLintClientBuilder withFileExclusions(String connectionId, Set<String> fileExclusions) {
      fileExclusionsByConfigScope.put(connectionId, fileExclusions);
      return this;
    }

    public FakeSonarLintRpcClient build() {
      return spy(new FakeSonarLintRpcClient(credentialsByConnectionId, printLogsToStdOut, matchedBranchPerScopeId, baseDirsByConfigScope, initialFilesByConfigScope,
        fileExclusionsByConfigScope));
    }

    public SonarLintClientBuilder printLogsToStdOut() {
      this.printLogsToStdOut = true;
      return this;
    }

    public SonarLintClientBuilder withMatchedBranch(String configurationScopeId, String matchedBranchName) {
      matchedBranchPerScopeId.put(configurationScopeId, matchedBranchName);
      return this;
    }

    public SonarLintClientBuilder withInitialFs(String configScopeId, List<ClientFileDto> clientFileDtos) {
      initialFilesByConfigScope.put(configScopeId, clientFileDtos);
      return this;
    }

    public SonarLintClientBuilder withInitialFs(String configScopeId, Path baseDir, List<ClientFileDto> clientFileDtos) {
      initialFilesByConfigScope.put(configScopeId, clientFileDtos);
      baseDirsByConfigScope.put(configScopeId, baseDir);
      return this;
    }
  }

  public static class FakeSonarLintRpcClient implements SonarLintRpcClientDelegate {
    private final Queue<ShowSoonUnsupportedMessageParams> soonUnsupportedMessagesToShow = new ConcurrentLinkedQueue<>();
    private final Queue<ShowSmartNotificationParams> smartNotificationsToShow = new ConcurrentLinkedQueue<>();
    private final Map<String, ProgressReport> progressReportsByTaskId = new ConcurrentHashMap<>();
    private final Set<String> synchronizedConfigScopeIds = new HashSet<>();
    private final Map<String, List<ConnectionSuggestionDto>> suggestionsByConfigScope = new HashMap<>();
    private final Map<String, Either<TokenDto, UsernamePasswordDto>> credentialsByConnectionId;
    private final boolean printLogsToStdOut;
    private final Queue<LogParams> logs = new ConcurrentLinkedQueue<>();
    private final List<DidChangeTaintVulnerabilitiesParams> taintVulnerabilityChanges = new CopyOnWriteArrayList<>();
    private final List<DidChangeDependencyRisksParams> dependencyRiskChanges = new CopyOnWriteArrayList<>();
    private final List<DidChangePluginStatusesParams> pluginStatusChanges = new CopyOnWriteArrayList<>();
    private final Map<String, String> matchedBranchPerScopeId;
    private final Map<String, Path> baseDirsByConfigScope;
    private final Map<String, Set<String>> fileExclusionsByConfigScope;
    private final Map<String, List<ClientFileDto>> initialFilesByConfigScope;
    Map<String, Map<URI, List<RaisedIssueDto>>> raisedIssuesByScopeId = new HashMap<>();
    Map<String, Map<URI, List<RaisedHotspotDto>>> raisedHotspotsByScopeId = new HashMap<>();
    Map<String, Map<String, String>> inferredAnalysisPropertiesByScopeId = new HashMap<>();
    Map<String, Boolean> analysisReadinessPerScopeId = new HashMap<>();
    Map<String, List<Boolean>> hotspotsAvailabilityHistoryByScopeId = new ConcurrentHashMap<>();
    Map<String, List<ShowHotspotsMigrationMessageParams>> hotspotsMigrationMessagesByScopeId = new ConcurrentHashMap<>();
    Map<String, Integer> invalidTokenNotificationsCountPerConnectionId = new HashMap<>();
    int embeddedServerStartedPort = -1;

    public FakeSonarLintRpcClient(Map<String, Either<TokenDto, UsernamePasswordDto>> credentialsByConnectionId, boolean printLogsToStdOut,
      Map<String, String> matchedBranchPerScopeId, Map<String, Path> baseDirsByConfigScope, Map<String, List<ClientFileDto>> initialFilesByConfigScope,
      Map<String, Set<String>> fileExclusionsByConfigScope) {
      this.credentialsByConnectionId = credentialsByConnectionId;
      this.printLogsToStdOut = printLogsToStdOut;
      this.matchedBranchPerScopeId = matchedBranchPerScopeId;
      this.baseDirsByConfigScope = baseDirsByConfigScope;
      this.initialFilesByConfigScope = initialFilesByConfigScope;
      this.fileExclusionsByConfigScope = fileExclusionsByConfigScope;
    }

    @Override
    public void showSoonUnsupportedMessage(ShowSoonUnsupportedMessageParams params) {
      soonUnsupportedMessagesToShow.add(params);
    }

    @Override
    public void showSmartNotification(ShowSmartNotificationParams params) {
      smartNotificationsToShow.add(params);
    }

    @Override
    public String getClientLiveDescription() {
      return "";
    }

    @Override
    public void showHotspot(String configurationScopeId, HotspotDetailsDto hotspotDetails) {
      // no-op
    }

    @Override
    public void showIssue(String configurationScopeId, IssueDetailsDto issueDetails) {
      // no-op
    }

    @Override
    public void showFixSuggestion(String configurationScopeId, String issueKey, FixSuggestionDto fixSuggestion) {
      // no-op
    }

    @Override
    public AssistCreatingConnectionResponse assistCreatingConnection(AssistCreatingConnectionParams params, SonarLintCancelChecker cancelChecker) {
      throw new CancellationException("Not stubbed in integration tests");
    }

    @Override
    public AssistBindingResponse assistBinding(AssistBindingParams params, SonarLintCancelChecker cancelChecker) {
      throw new CancellationException("Not stubbed in integration tests");
    }

    @Override
    public void startProgress(StartProgressParams params) throws UnsupportedOperationException {
      progressReportsByTaskId.put(params.getTaskId(),
        new ProgressReport(params.getConfigurationScopeId(), params.getTitle(), params.getMessage(), params.isIndeterminate(), params.isCancellable()));
    }

    @Override
    public void reportProgress(ReportProgressParams params) {
      var progressReport = progressReportsByTaskId.computeIfAbsent(params.getTaskId(), k -> {
        throw new IllegalStateException("Cannot update a progress that has not been started before");
      });
      var notification = params.getNotification();
      if (notification.isLeft()) {
        var updateNotification = notification.getLeft();
        progressReport.addStep(new ProgressStep(updateNotification.getMessage(), updateNotification.getPercentage()));
      } else {
        progressReport.complete();
      }
    }

    @Override
    public void invalidToken(String connectionId) {
      invalidTokenNotificationsCountPerConnectionId.merge(connectionId, 1, Integer::sum);
    }

    public Map<String, ProgressReport> getProgressReportsByTaskId() {
      return progressReportsByTaskId;
    }

    @Override
    public void didSynchronizeConfigurationScopes(Set<String> configurationScopeIds) {
      synchronizedConfigScopeIds.addAll(configurationScopeIds);
    }

    public Set<String> getSynchronizedConfigScopeIds() {
      return synchronizedConfigScopeIds;
    }

    public Map<String, List<ConnectionSuggestionDto>> getSuggestionsByConfigScope() {
      return suggestionsByConfigScope;
    }

    @Override
    public Either<TokenDto, UsernamePasswordDto> getCredentials(String connectionId) {
      return credentialsByConnectionId.getOrDefault(connectionId, Either.forLeft(new TokenDto("token")));
    }

    @Override
    public List<ProxyDto> selectProxies(URI uri) {
      return List.of();
    }

    @Override
    public GetProxyPasswordAuthenticationResponse getProxyPasswordAuthentication(String host, int port, String protocol, String prompt, String scheme, URL targetHost) {
      return null;
    }

    @Override
    public boolean checkServerTrusted(List<X509CertificateDto> chain, String authType) {
      return false;
    }

    public void setToken(String connectionId, String token) {
      credentialsByConnectionId.put(connectionId, Either.forLeft(new TokenDto(token)));
    }

    @Override
    public void didReceiveServerHotspotEvent(DidReceiveServerHotspotEvent params) {
      // no-op
    }

    @Override
    public String matchSonarProjectBranch(String configurationScopeId, String mainBranchName, Set<String> allBranchesNames, SonarLintCancelChecker cancelChecker) {
      if (matchedBranchPerScopeId.containsKey(configurationScopeId)) {
        return matchedBranchPerScopeId.get(configurationScopeId);
      }
      return mainBranchName;
    }

    @Override
    public void didChangeMatchedSonarProjectBranch(String configScopeId, String newMatchedBranchName) {
      // no-op

    }

    @Override
    public void suggestBinding(Map<String, List<BindingSuggestionDto>> suggestionsByConfigScope) {
      // no-op

    }

    @Override
    public void suggestConnection(Map<String, List<ConnectionSuggestionDto>> suggestionsByConfigScope) {
      this.suggestionsByConfigScope.putAll(suggestionsByConfigScope);
    }

    @Override
    public void openUrlInBrowser(URL url) {
      // no-op

    }

    @Override
    public void showMessage(MessageType type, String text) {
      // no-op

    }

    @Override
    public TelemetryClientLiveAttributesResponse getTelemetryLiveAttributes() {
      return new TelemetryClientLiveAttributesResponse(emptyMap());
    }

    @Override
    public void didChangeTaintVulnerabilities(String configurationScopeId, Set<UUID> closedTaintVulnerabilityIds, List<TaintVulnerabilityDto> addedTaintVulnerabilities,
      List<TaintVulnerabilityDto> updatedTaintVulnerabilities) {
      this.taintVulnerabilityChanges
        .add(new DidChangeTaintVulnerabilitiesParams(configurationScopeId, closedTaintVulnerabilityIds, addedTaintVulnerabilities, updatedTaintVulnerabilities));
    }

    @Override
    public void didChangeDependencyRisks(String configurationScopeId, Set<UUID> closedDependencyRiskIds, List<DependencyRiskDto> addedDependencyRisks,
      List<DependencyRiskDto> updatedDependencyRisks) {
      this.dependencyRiskChanges
        .add(new DidChangeDependencyRisksParams(configurationScopeId, closedDependencyRiskIds, addedDependencyRisks, updatedDependencyRisks));
    }

    @Override
    public void log(LogParams params) {
      this.logs.add(params);
      if (printLogsToStdOut) {
        System.out.println((params.getThreadName() != null ? ("[" + params.getThreadName() + "] ") : "") + params.getLevel() + " "
          + (params.getConfigScopeId() != null ? ("[" + params.getConfigScopeId() + "] ") : "") + params.getMessage());
      }
    }

    @Override
    public Set<String> getFileExclusions(String configurationScopeId) {
      return fileExclusionsByConfigScope.getOrDefault(configurationScopeId, emptySet());
    }

    @Override
    public Path getBaseDir(String configurationScopeId) {
      return baseDirsByConfigScope.get(configurationScopeId);
    }

    @Override
    public List<ClientFileDto> listFiles(String configScopeId) {
      return initialFilesByConfigScope.getOrDefault(configScopeId, List.of());
    }

    @Override
    public void didChangeAnalysisReadiness(Set<String> configurationScopeIds, boolean areReadyForAnalysis) {
      configurationScopeIds.forEach(scopeId -> analysisReadinessPerScopeId.put(scopeId, areReadyForAnalysis));
    }

    public boolean isAnalysisReadyForScope(String configurationScopeId) {
      return analysisReadinessPerScopeId.getOrDefault(configurationScopeId, false);
    }

    @Override
    public void didChangeHotspotsAvailability(String configurationScopeId, boolean available) {
      hotspotsAvailabilityHistoryByScopeId.computeIfAbsent(configurationScopeId, k -> new CopyOnWriteArrayList<>()).add(available);
    }

    public List<Boolean> getHotspotsAvailabilityHistoryForScope(String configurationScopeId) {
      return hotspotsAvailabilityHistoryByScopeId.getOrDefault(configurationScopeId, List.of());
    }

    @Override
    public void showHotspotsMigrationMessage(ShowHotspotsMigrationMessageParams params) {
      hotspotsMigrationMessagesByScopeId.computeIfAbsent(params.getConfigurationScopeId(), k -> new CopyOnWriteArrayList<>()).add(params);
    }

    public List<ShowHotspotsMigrationMessageParams> getHotspotsMigrationMessagesForScope(String configurationScopeId) {
      return hotspotsMigrationMessagesByScopeId.getOrDefault(configurationScopeId, List.of());
    }

    @Override
    public void raiseIssues(String configurationScopeId, Map<URI, List<RaisedIssueDto>> issuesByFileUri, boolean isIntermediatePublication, @Nullable UUID analysisId) {
      raisedIssuesByScopeId.put(configurationScopeId, issuesByFileUri);
    }

    @Override
    public void raiseHotspots(String configurationScopeId, Map<URI, List<RaisedHotspotDto>> hotspotsByFileUri, boolean isIntermediatePublication,
      @Nullable UUID analysisId) {
      raisedHotspotsByScopeId.put(configurationScopeId, hotspotsByFileUri);
    }

    @Override
    public Map<String, String> getInferredAnalysisProperties(String configurationScopeId, List<URI> filePathsToAnalyze) throws ConfigScopeNotFoundException {
      return inferredAnalysisPropertiesByScopeId.getOrDefault(configurationScopeId, new HashMap<>());
    }

    @Override
    public void embeddedServerStarted(EmbeddedServerStartedParams params) {
      this.embeddedServerStartedPort = params.getPort();
    }

    public void setInferredAnalysisProperties(String configurationScopeId, Map<String, String> inferredAnalysisProperties) {
      inferredAnalysisPropertiesByScopeId.put(configurationScopeId, inferredAnalysisProperties);
    }

    public Map<URI, List<RaisedIssueDto>> getRaisedIssuesForScopeId(String configurationScopeId) {
      return raisedIssuesByScopeId.getOrDefault(configurationScopeId, Map.of());
    }

    public List<RaisedIssueDto> getRaisedIssuesForScopeIdAsList(String configurationScopeId) {
      return raisedIssuesByScopeId.getOrDefault(configurationScopeId, Map.of()).values().stream().flatMap(Collection::stream)
        .toList();
    }

    public Map<URI, List<RaisedHotspotDto>> getRaisedHotspotsForScopeId(String configurationScopeId) {
      return raisedHotspotsByScopeId.getOrDefault(configurationScopeId, Map.of());
    }

    public List<RaisedHotspotDto> getRaisedHotspotsForScopeIdAsList(String configurationScopeId) {
      return raisedHotspotsByScopeId.getOrDefault(configurationScopeId, Map.of()).values().stream().flatMap(Collection::stream)
        .toList();
    }

    public void cleanRaisedIssues() {
      raisedIssuesByScopeId.clear();
      raisedHotspotsByScopeId.clear();
    }

    public void cleanRaisedHotspots() {
      raisedHotspotsByScopeId.clear();
    }

    public Queue<ShowSmartNotificationParams> getSmartNotificationsToShow() {
      return smartNotificationsToShow;
    }

    @Override
    public void didChangePluginStatuses(String configScopeId, List<PluginStatusDto> pluginStatuses) {
      pluginStatusChanges.add(new DidChangePluginStatusesParams(configScopeId, pluginStatuses));
    }

    public List<DidChangePluginStatusesParams> getPluginStatusChanges() {
      return pluginStatusChanges;
    }

    public Queue<LogParams> getLogs() {
      return logs;
    }

    public List<String> getLogMessages() {
      return logs.stream().map(LogParams::getMessage).toList();
    }

    @Override
    public void noBindingSuggestionFound(NoBindingSuggestionFoundParams params) {
    }

    public List<DidChangeTaintVulnerabilitiesParams> getTaintVulnerabilityChanges() {
      return taintVulnerabilityChanges;
    }

    public List<DidChangeDependencyRisksParams> getDependencyRiskChanges() {
      return dependencyRiskChanges;
    }

    public void clearLogs() {
      logs.clear();
    }

    public void waitForSynchronization() {
      verify(this, timeout(10000)).didSynchronizeConfigurationScopes(any());
    }

    public Integer getConnectionIdsWithInvalidToken(String connectionId) {
      return invalidTokenNotificationsCountPerConnectionId.getOrDefault(connectionId, 0);
    }

    public int getEmbeddedServerPort() {
      return embeddedServerStartedPort;
    }

    public static class ProgressReport {
      @CheckForNull
      private final String configurationScopeId;
      private final String title;
      @CheckForNull
      private final String startingMessage;
      private final boolean indeterminate;
      private final boolean cancellable;
      private final Collection<ProgressStep> steps;
      private boolean complete;

      private ProgressReport(@Nullable String configurationScopeId, String title, @Nullable String startingMessage, boolean indeterminate, boolean cancellable) {
        this(configurationScopeId, title, startingMessage, indeterminate, cancellable, new ArrayList<>(), false);
      }

      public ProgressReport(@Nullable String configurationScopeId, String title, @Nullable String startingMessage, boolean indeterminate, boolean cancellable,
        Collection<ProgressStep> steps, boolean complete) {
        this.configurationScopeId = configurationScopeId;
        this.title = title;
        this.startingMessage = startingMessage;
        this.indeterminate = indeterminate;
        this.cancellable = cancellable;
        this.steps = steps;
        this.complete = complete;
      }

      private void addStep(ProgressStep step) {
        steps.add(step);
      }

      @CheckForNull
      public String getConfigurationScopeId() {
        return configurationScopeId;
      }

      public String getTitle() {
        return title;
      }

      @CheckForNull
      public String getStartingMessage() {
        return startingMessage;
      }

      public boolean isIndeterminate() {
        return indeterminate;
      }

      public boolean isCancellable() {
        return cancellable;
      }

      public Collection<ProgressStep> getSteps() {
        return steps;
      }

      public void complete() {
        this.complete = true;
      }

      public boolean isComplete() {
        return complete;
      }

      @Override
      public boolean equals(Object o) {
        if (this == o)
          return true;
        if (o == null || getClass() != o.getClass())
          return false;
        ProgressReport that = (ProgressReport) o;
        return indeterminate == that.indeterminate && cancellable == that.cancellable && complete == that.complete
          && Objects.equals(configurationScopeId, that.configurationScopeId) && title.equals(that.title) && Objects.equals(startingMessage, that.startingMessage)
          && steps.equals(that.steps);
      }

      @Override
      public int hashCode() {
        return Objects.hash(configurationScopeId, title, startingMessage, indeterminate, cancellable, steps, complete);
      }

      @Override
      public String toString() {
        return "ProgressReport{" +
          "configurationScopeId='" + configurationScopeId + '\'' +
          ", title='" + title + '\'' +
          ", startingMessage='" + startingMessage + '\'' +
          ", indeterminate=" + indeterminate +
          ", cancellable=" + cancellable +
          ", steps=" + steps +
          ", complete=" + complete +
          '}';
      }
    }

    public record ProgressStep(@Nullable String message, @Nullable Integer percentage) {
    }
  }
}
