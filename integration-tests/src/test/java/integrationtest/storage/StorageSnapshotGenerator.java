/*
 * SonarLint Core - Integration Tests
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
package integrationtest.storage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.io.FileUtils;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.sonarsource.sonarlint.core.commons.IssueStatus;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.LineWithHash;
import org.sonarsource.sonarlint.core.commons.LocalOnlyIssue;
import org.sonarsource.sonarlint.core.commons.LocalOnlyIssueResolution;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerDependencyRisk;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;

import static integrationtest.storage.StorageSnapshot.AI_CODEFIX_RULE;
import static integrationtest.storage.StorageSnapshot.BRANCH_NAME;
import static integrationtest.storage.StorageSnapshot.CONFIG_SCOPE_ID;
import static integrationtest.storage.StorageSnapshot.CONNECTION_ID;
import static integrationtest.storage.StorageSnapshot.CREATION_DATE;
import static integrationtest.storage.StorageSnapshot.DEPENDENCY_RISK_KEY;
import static integrationtest.storage.StorageSnapshot.KNOWN_FINDINGS_FILE;
import static integrationtest.storage.StorageSnapshot.PROJECT_KEY;
import static integrationtest.storage.StorageSnapshot.SERVER_FINDINGS_FILE;
import static integrationtest.storage.StorageSnapshot.TEXT_RANGE;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerDependencyRiskFixtures.aServerDependencyRisk;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.aServerIssue;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerSecurityHotspotFixture.aServerHotspot;

/**
 * Writes a storage snapshot for {@link StorageUpgradeIntegrationTests}, from a checkout of a release tag. See storage-snapshots/README.md for how to run it.
 * <p>
 * Arguments: the release tag, and the snapshot directory to (re)create.
 */
public class StorageSnapshotGenerator {

  // Resolved local-only issues are purged one week after their resolution at every startup
  private static final Instant FAR_FUTURE = Instant.parse("2100-01-01T00:00:00Z");

  private StorageSnapshotGenerator() {
    // only used through main()
  }

  public static void main(String[] args) throws Exception {
    if (args.length != 2) {
      throw new IllegalArgumentException("Usage: StorageSnapshotGenerator <release tag> <snapshot directory>");
    }
    generate(args[0], Path.of(args[1]));
  }

  private static void generate(String release, Path outputDir) throws Exception {
    var storageRoot = Files.createTempDirectory("storageSnapshot").resolve("storage");

    var backend = startBackendWithSnapshotData(storageRoot);
    var database = backend.getSonarLintDatabase();
    storeKnownFindings(database);
    var metadata = StorageSnapshot.Metadata.of(release, database.dsl());
    var schema = StorageSnapshot.schemaScript(database.dsl());
    // Close the database cleanly before copying it
    backend.shutdown().get();

    // Build and check the whole snapshot aside, so that a failure leaves the output directory untouched
    var snapshot = buildAndCheckSnapshot(storageRoot, metadata, schema);
    FileUtils.deleteDirectory(outputDir.toFile());
    FileUtils.copyDirectory(snapshot.toFile(), outputDir.toFile());
  }

  private static SonarLintTestRpcServer startBackendWithSnapshotData(Path storageRoot) {
    return SonarLintBackendFixture.newBackend()
      .withStorageRoot(storageRoot)
      .withSonarQubeConnection(CONNECTION_ID, storage -> storage
        .withServerVersion("2025.1")
        .withAiCodeFixSettings(aiCodeFix -> aiCodeFix.withSupportedRules(Set.of(AI_CODEFIX_RULE)).organizationEligible(true).enabledForProjects(PROJECT_KEY))
        .withProject(PROJECT_KEY, project -> project.withMainBranch(BRANCH_NAME, branch -> branch
          .withIssue(aServerIssue("issueKey1").withFilePath(SERVER_FINDINGS_FILE).withTextRange(TEXT_RANGE).withIntroductionDate(CREATION_DATE).withType(RuleType.BUG))
          .withIssue(aServerIssue("issueKey2").withFilePath(SERVER_FINDINGS_FILE).withTextRange(TEXT_RANGE).withIntroductionDate(CREATION_DATE).withType(RuleType.CODE_SMELL))
          .withHotspot(aServerHotspot("hotspotKey").withFilePath(SERVER_FINDINGS_FILE).withTextRange(TEXT_RANGE).withIntroductionDate(CREATION_DATE))
          .withDependencyRisk(aServerDependencyRisk()
            .withKey(DEPENDENCY_RISK_KEY)
            .withPackageName("com.example.vulnerable")
            .withPackageVersion("2.1.0")
            .withVulnerabilityId("CVE-1234")
            .withCvssScore("7.5")
            .withType(ServerDependencyRisk.Type.VULNERABILITY)
            .withSeverity(ServerDependencyRisk.Severity.HIGH)))))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY, storage -> storage
        .withLocalOnlyIssue(new LocalOnlyIssue(UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7"), Path.of(SERVER_FINDINGS_FILE), TEXT_RANGE, new LineWithHash(1, "lineHash"),
          "java:S1481", "Remove this unused variable", new LocalOnlyIssueResolution(IssueStatus.WONT_FIX, FAR_FUTURE, "comment"))))
      .start();
  }

  private static void storeKnownFindings(SonarLintDatabase database) {
    // Known findings are only stored by the backend itself, after an analysis
    var knownFindingsRepository = new KnownFindingsRepository(database);
    knownFindingsRepository.storeKnownIssues(CONFIG_SCOPE_ID, Path.of(KNOWN_FINDINGS_FILE),
      List.of(KnownFinding.forStorage(UUID.fromString("a3bb189e-8bf9-3888-9912-ace4e6543002"), "issueKey1", TEXT_RANGE, new LineWithHash(1, "lineHash"), "java:S1481",
        "Remove this unused variable", CREATION_DATE, null)));
    knownFindingsRepository.storeKnownSecurityHotspots(CONFIG_SCOPE_ID, Path.of(KNOWN_FINDINGS_FILE),
      List.of(KnownFinding.forStorage(UUID.fromString("b4cc290f-9cf0-4999-aa23-bdf5f7654113"), "hotspotKey", TEXT_RANGE, new LineWithHash(1, "lineHash"), "java:S2068",
        "Review this hard-coded password", CREATION_DATE, null)));
  }

  private static Path buildAndCheckSnapshot(Path storageRoot, StorageSnapshot.Metadata metadata, String schema) throws Exception {
    var snapshot = Files.createTempDirectory("storageSnapshotOutput");
    copyDatabase(storageRoot, snapshot);
    leaveTransactionOpenAndCrash(storageRoot);
    var uncleanShutdownDir = snapshot.resolve(StorageSnapshot.UNCLEAN_SHUTDOWN_DIRECTORY);
    copyDatabase(storageRoot, uncleanShutdownDir);
    checkRecoversCommittedData(uncleanShutdownDir, metadata);
    metadata.write(snapshot);
    Files.writeString(snapshot.resolve(StorageSnapshot.SCHEMA_FILE), schema, StandardCharsets.UTF_8);
    return snapshot;
  }

  /**
   * Simulates the IDE being killed while the backend is writing: a transaction deletes findings, its changes reach the file, and the database stops without
   * committing nor closing.
   */
  private static void leaveTransactionOpenAndCrash(Path storageRoot) throws SQLException {
    var url = jdbcUrl(storageRoot);
    var writer = DriverManager.getConnection(url, "sa", "");
    var other = DriverManager.getConnection(url, "sa", "");
    writer.setAutoCommit(false);
    try (var statement = writer.createStatement()) {
      statement.execute("DELETE FROM SERVER_FINDINGS");
      statement.execute("DELETE FROM KNOWN_FINDINGS");
    }
    try (var statement = other.createStatement()) {
      statement.execute("CHECKPOINT SYNC");
      statement.execute("SHUTDOWN IMMEDIATELY");
    }
    closeAfterShutdown(writer);
    closeAfterShutdown(other);
  }

  /**
   * Opens a copy of the crashed database with the H2 version of the release, which must roll back the open transaction
   */
  private static void checkRecoversCommittedData(Path snapshotDirectory, StorageSnapshot.Metadata metadata) throws Exception {
    var copy = Files.createTempDirectory("storageSnapshotCheck");
    copyDatabase(snapshotDirectory, copy);
    try (var connection = DriverManager.getConnection(jdbcUrl(copy), "sa", "")) {
      var rows = StorageSnapshot.rowCounts(DSL.using(connection, SQLDialect.H2));
      if (!rows.equals(metadata.rowsByTable())) {
        throw new IllegalStateException("The crashed database does not recover the committed data: expected " + metadata.rowsByTable() + " but got " + rows);
      }
    }
  }

  private static void copyDatabase(Path fromStorageRoot, Path toStorageRoot) throws Exception {
    var dbFileName = SonarLintDatabase.SQ_IDE_DB_FILENAME + ".mv.db";
    var toH2 = Files.createDirectories(toStorageRoot.resolve("h2"));
    Files.copy(fromStorageRoot.resolve("h2").resolve(dbFileName), toH2.resolve(dbFileName), StandardCopyOption.REPLACE_EXISTING);
  }

  private static String jdbcUrl(Path storageRoot) {
    return "jdbc:h2:" + storageRoot.resolve("h2").resolve(SonarLintDatabase.SQ_IDE_DB_FILENAME).toAbsolutePath();
  }

  private static void closeAfterShutdown(Connection connection) {
    try {
      connection.close();
    } catch (SQLException e) {
      // Expected, the database is already gone
    }
  }
}
