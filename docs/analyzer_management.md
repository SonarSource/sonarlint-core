---
title: Artifact management
description: Where analyzers and their dependencies come from and how they are loaded in standalone and connected mode.
---

# Artifact Management in SonarLint Core

This document explains how SQ:IDE manages the artifacts (plugins and plugin dependencies) required
to analyze code. It covers where artifacts come from, how they are loaded, and how the loading
strategy adapts to standalone vs. connected mode.

---

## Glossary

| Term | Meaning |
|------|---------|
| **Plugin** | A standard SonarSource analyzer packaged as a JAR. Loaded by the analysis engine via the plugin API. |
| **Artifact** | A plugin. Some plugins are published as an exploded ZIP and fetch their static resources (e.g. the OmniSharp distributions) on demand. |
| **Artifact origin** | Where an artifact physically came from: `EMBEDDED`, `ON_DEMAND`, `SONARQUBE_SERVER`, `SONARQUBE_CLOUD`. Represented by the `ArtifactOrigin` enum. |

---

## Motivation

Historically SQ:IDE shipped every language analyzer bundled inside the IDE extension. This made
the extension large and required a release each time a new analyzer version was needed.

Two changes were made to address this:

1. **On-demand source.** A curated set of artifacts (e.g. CFamily, C# OSS, OmniSharp) can be
   downloaded at runtime from `binaries.sonarsource.com`, reducing the size of the shipped
   extension.

2. **Policy-based loading.** Rather than having a single monolithic resolver, artifact loading is
   now split between *where artifacts come from* (`ArtifactSource`) and *how sources are
   combined* (`ArtifactsLoadingStrategy`).

---

## Core Abstractions

### `ArtifactSource`

Represents **one place where artifacts can be obtained**. Every source exposes two methods:

```
listAvailableArtifacts(Set<SonarLanguage> enabledLanguages) → List<AvailableArtifact>
   Returns all artifacts known to this source for the given set of enabled languages, without triggering any downloads. This is a pure query.
   Implementations should return artifacts corresponding to enabled languages, and artifacts that are not tied to a specific language.

load(Set<String> artifactKeys) → LoadResult
    Resolves the selected artifacts and plans downloads for missing files.
    Returns the resolved artifact map and a list of PendingDownload suppliers.
    Omits keys that this source does not handle. Does not start downloads.
    Missing artifacts have the DOWNLOADING state.
```

`ResolvedArtifact` captures the outcome: `(ArtifactState state, Path path, ArtifactOrigin source,
Version version)`. It contains no download future. Each `PendingDownload` holds an artifact key
and a supplier that starts its download when called. The state is one of: `ACTIVE`, `SYNCED`,
`DOWNLOADING`, `FAILED`, `PREMIUM`, `UNSUPPORTED`.

There are three concrete implementations:

#### `EmbeddedPluginSource`

Backed by JARs physically bundled in the IDE extension. Never triggers downloads. Covers both
language plugins (e.g. `sonar-java-plugin.jar`) and companion plugins embedded by the client.

Two factory methods select the right set of paths:
- `EmbeddedPluginSource.forStandalone(params)` — standalone embedded paths + optional C# OSS standalone JAR
- `EmbeddedPluginSource.forConnected(params)` — connected-mode embedded paths only

#### `BinariesArtifactSource`

Backed by `binaries.sonarsource.com`. Artifacts are cached under `<storage-root>/ondemand-plugins/`.

The SonarLint OmniSharp plugin (`omnisharp`) extends the C# plugins: it owns no language, so it reports no language status,
and it is only offered to clients that declare `CSharpRuntime.OMNISHARP` in their `LanguageSpecificRequirements`. It is published as an
exploded ZIP and fetches the OmniSharp distribution it needs as a resource. It does not embed the C# analyzer: SLCore passes
its path in `sonar.cs.internal.analyzerPath` (the C# OSS plugin it downloads, or the enterprise one of the connection). It is
only loaded once that C# plugin is available, so an analyzer bump does not require a new release of the OmniSharp plugin.

- `listAvailableArtifacts(Set<SonarLanguage> enabledLanguages)` lists artifacts available on Binaries.
- `load(keys)` checks the cache first. For each missing artifact, it returns a
  `DOWNLOADING` result and a pending supplier. The supplier starts the download after the
  caller caches the configuration. A `PluginStatusUpdateEvent` is published when the download finishes
  (with `ACTIVE` or `FAILED`).
- Integrity is verified after every download, and again when a cached JAR is reused. A plugin published as a JAR is checked
  against the PGP signature bundled in SonarLint Core. A plugin published as an exploded ZIP (JavaScript, OmniSharp) is checked against the
  SHA-256 and size listed in its `ondemand/<pluginKey>.resources.json`, see below.
- Concurrent duplicate downloads for the same artifact are deduplicated (`UniqueTaskExecutor`).
- `PublishedArtifactsTest` downloads the pinned version of every artifact and verifies it like SLCORE does. It is skipped by
  default: the `Verify published analyzers` workflow runs it when the pinned versions or the verification change.

#### `ServerPluginSource`

Backed by a specific SonarQube Server or SonarQube Cloud connection. One instance per connection,
cached by `ConnectedArtifactsLoadingStrategyFactory`.

- `listAvailableArtifacts(Set<SonarLanguage> enabledLanguages)` returns what the server currently exposes (converted from the server
  plugin list). Falls back to an empty list if the server is unreachable.
- `listServerPlugins()` returns the raw `ServerPlugin` list (richer metadata, used by the loading
  policy for skip-list and companion decisions).
- `load(keys)` returns `SYNCED` for artifacts on disk with a matching hash. For each missing
  artifact, it returns `DOWNLOADING` and a pending supplier that calls `ServerPluginDownloader`.
  It does not start downloads. Enterprise-variant selection belongs to the loading strategy.
- `isAnyDownloadInProgress()` delegates to `ServerPluginDownloader`.

---

### `ArtifactsLoadingStrategy`

Represents **how sources are combined** to produce the full set of resolved artifacts for a given
context (standalone or connected). The interface exposes:

```
resolveArtifacts() → ResolutionPlan
    Resolves all artifacts from all managed sources, applying priority and
    policy rules. The plan contains an ArtifactsLoadingResult with the resolved
    artifact map and the pending downloads collected from all sources.
    Does not start downloads. PluginsService selects enabled languages.
```

There are two implementations:

#### `StandaloneArtifactsLoadingStrategy`

Used when the user has no server connection. Sources (in ascending priority):

| Priority | Source                                    | Why                                          |
|----------|-------------------------------------------|----------------------------------------------|
| Lowest   | `BinariesArtifactSource`       | Fallback for on-demand artifacts             |
| Highest  | `EmbeddedPluginSource` (standalone paths) | Overrides on-demand when embedded is present |

Languages available only in connected mode are reported as `PREMIUM` (no artifact path, just a
status indicating the language requires a server connection).

Resolution uses a winner-map (ascending priority, last writer wins per key), then one post-processing pass:
- For each `SonarLanguage` whose plugin key is still unresolved and is connected-only: mark as `PREMIUM`.

#### `ConnectedArtifactsLoadingStrategy`

Used when the user has a server connection. One instance per connection, cached by
`ConnectedArtifactsLoadingStrategyFactory`. Sources (in ascending priority):

| Priority | Source | Why |
|----------|--------|-----|
| Lowest | `BinariesArtifactSource` | Fallback for on-demand artifacts |
| Middle | `ServerPluginSource` | Server-specific analyzers override binaries |
| Highest | `EmbeddedPluginSource` (connected paths) | JARs the client always carries (normally win) |

Resolution uses a winner-map (ascending priority, last writer wins per key), then two post-processing passes:
1. **Enterprise-variant deduplication**: when a different-key enterprise variant (e.g. `csharpenterprise`) is present, the base key is removed so both are not loaded simultaneously.
2. **Enterprise priority override**: when the server reports a plugin as enterprise (same-key enterprise editions such as Go or IaC), the server source is forced for that key even if the embedded source would normally win.

---

## Artifact State Machine

```
           load() called
               │
               ▼
       ┌───────────────┐
       │  On disk?     │──── Yes ──► ACTIVE / SYNCED
       └───────────────┘
               │ No
               ▼
       ┌───────────────┐
       │  Plan         │
       │  download     │──────────► DOWNLOADING
       └───────────────┘
               │ cache configuration, publish statuses, start batch
               │ (async)
        ┌──────┴──────┐
        ▼             ▼
      ACTIVE        FAILED
  (event fired)  (event fired)
```

`PluginStatusUpdateEvent` is published on every transition out of `DOWNLOADING`. The IDE listens
to these events to update the status bar.

---

## Step-by-Step Flow

### 1. Initialization

When `SonarLintBackendImpl.initialize()` is called by the IDE extension, the Spring context boots.
`PluginsService`, `BinariesArtifactSource`, and the connected-mode factory are
instantiated as singletons. No artifacts are loaded yet.

### 2. Connection Sync (connected mode only)

If the workspace has bound projects, `PluginsSynchronizer` hits `api/plugins/installed` to learn
what the server exposes. This updates the local storage with expected plugin paths and hashes.

### 3. Artifact Resolution

When analysis is requested (or when the IDE requests plugin statuses), `PluginsService` calls
`resolveArtifacts()` on the appropriate `ArtifactsLoadingStrategy`. The strategy runs its
resolution passes and returns a `ResolutionPlan`. Its `ArtifactsLoadingResult` contains plain
artifact data. Its pending downloads have not started.

`PluginsService` creates a `DownloadBatch` from the pending suppliers and stores it on the
`PluginsConfiguration`. In both modes, the service then:

1. Caches the configuration in `PluginsRepository`.
2. Publishes `PluginStatusesChangedEvent` with the initial statuses.
3. Calls `DownloadBatch.start()` in a `finally` block, so downloads start even if status
   publication throws.

This order ensures that a completed download can invalidate the cached configuration. It also
ensures that the initial `DOWNLOADING` statuses are published before completion can cause a reload.

#### Resources of a ZIP plugin

A ZIP plugin is exploded on binaries as `<aid>-<version>/plugin/<aid>-<version>.jar` next to `<aid>-<version>/resources/...`.
The JAR and each resource are verified with the SHA-256 and the size listed in
`backend/core/src/main/resources/ondemand/<pluginKey>.resources.json` (`ResourcesManifest`). The file is committed and generated by

```
scripts/update-ondemand-resources.sh <pluginKey> <version> [<artifactId>]
scripts/update-ondemand-resources.sh omnisharp 1.52.0.102286 sonarlint-omnisharp-plugin-zip
```

which downloads the ZIP and its `.asc`, verifies the signature with the keys bundled in `ondemand/`, and hashes the content.
`<artifactId>` defaults to `sonar-<pluginKey>-plugin-zip`. Run it every time the version of a ZIP plugin is bumped: a unit test
fails when the `version` of the file and the plugin version property differ.

`StandaloneResourceFetcher` refuses a path that is not listed (without any request), and a file that does not match its hash or
size is deleted and not cached. Like in connected mode, a resource is stored under the version directory of the plugin, in a
directory named after its bundled SHA-256 (`resources/<sha256>/<filename>`, its extraction being `resources/<sha256>/extracted`).
Whatever is in that directory was therefore made from the verified archive: nothing already in place is deleted or replaced, and
an extraction from an earlier layout is never reused. A cached file is verified before being reused, and downloaded again when it
does not match or cannot be read. A new ZIP plugin needs its file generated once with the script, otherwise its resources cannot
be fetched.

### 4. Background Download

`PluginsService` starts each `DownloadBatch` once:
- `BinariesArtifactSource` uses `UniqueTaskExecutor` + HTTP fetch from
  `binaries.sonarsource.com`, followed by signature or bundled hash verification.
- `ServerPluginSource` delegates to `ServerPluginDownloader`, which deduplicates concurrent
  downloads for the same connection.

The batch dispatches one `PluginsSynchronizedEvent` on the plugin download executor after all
downloads end, if at least one succeeds. The callback does not run on the calling thread. Empty
batches and batches where every download fails emit no completion event.

`DownloadBatch.completion()` completes normally after all downloads end, including failures.
`SynchronizationService` waits on this future. The `PluginsSynchronizedEvent` is published on the
plugin download executor after the downloads end. There is no ordering guarantee between future
completion and event publication. An empty batch completes at once.

### 5. Class Loading

Once all required artifacts are in `ACTIVE` or `SYNCED` state, `PluginsService` passes the
resolved JAR paths to the core `PluginsLoader`, creating isolated `ClassLoader` instances per
plugin. Analysis can then run.

---
