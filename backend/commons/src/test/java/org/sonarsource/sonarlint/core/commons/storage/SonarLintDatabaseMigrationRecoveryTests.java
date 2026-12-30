/*
 * SonarLint Core - Commons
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
package org.sonarsource.sonarlint.core.commons.storage;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SonarLintDatabaseMigrationRecoveryTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private SonarLintDatabase database;

  @AfterEach
  void shutdown() {
    if (database != null) {
      database.shutdown();
    }
  }

  @Test
  void should_start_when_v7_failed_and_its_columns_are_present(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    storeKnownFinding();
    database.shutdown();
    database = null;
    execute(storageRoot, "UPDATE \"PUBLIC\".\"flyway_schema_history\" SET \"success\" = FALSE WHERE \"version\" = '7'");

    database = new SonarLintDatabase(storageRoot);

    assertThat(versionSuccess(database, "7")).containsExactly(true);
    assertThat(knownFindingsCount(database)).isEqualTo(1);
    assertThat(lifecycleColumns(database)).contains("FIXED_AT", "LAST_SEEN_BLOB_ID", "RAISED_EVENT_SENT");
  }

  @Test
  void should_add_lifecycle_columns_missing_from_a_failed_v7(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    database.shutdown();
    database = null;
    execute(storageRoot,
      "UPDATE \"PUBLIC\".\"flyway_schema_history\" SET \"success\" = FALSE WHERE \"version\" = '7'",
      "ALTER TABLE KNOWN_FINDINGS DROP COLUMN raised_event_sent",
      "ALTER TABLE KNOWN_FINDINGS DROP COLUMN last_seen_blob_id");

    database = new SonarLintDatabase(storageRoot);

    assertThat(versionSuccess(database, "7")).containsExactly(true);
    assertThat(lifecycleColumns(database)).contains("FIXED_AT", "LAST_SEEN_BLOB_ID", "RAISED_EVENT_SENT");
  }

  @Test
  void should_drop_a_failed_v7_attempt_when_another_attempt_succeeded(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    database.shutdown();
    database = null;
    execute(storageRoot, """
      INSERT INTO "PUBLIC"."flyway_schema_history"
        ("installed_rank", "version", "description", "type", "script", "checksum", "installed_by", "installed_on", "execution_time", "success")
      SELECT (SELECT MAX("installed_rank") + 1 FROM "PUBLIC"."flyway_schema_history"),
        "version", "description", "type", "script", "checksum", "installed_by", CURRENT_TIMESTAMP, 0, FALSE
      FROM "PUBLIC"."flyway_schema_history" WHERE "version" = '7' AND "success" = TRUE
      """);

    database = new SonarLintDatabase(storageRoot);

    assertThat(versionSuccess(database, "7")).containsExactly(true);
  }

  @Test
  void should_retry_an_earlier_failed_migration_and_then_apply_v7(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    database.shutdown();
    database = null;
    execute(storageRoot,
      "DELETE FROM \"PUBLIC\".\"flyway_schema_history\" WHERE \"version\" = '7'",
      "ALTER TABLE KNOWN_FINDINGS DROP COLUMN fixed_at",
      "ALTER TABLE KNOWN_FINDINGS DROP COLUMN last_seen_blob_id",
      "ALTER TABLE KNOWN_FINDINGS DROP COLUMN raised_event_sent",
      "UPDATE \"PUBLIC\".\"flyway_schema_history\" SET \"success\" = FALSE WHERE \"version\" = '6'");

    database = new SonarLintDatabase(storageRoot);

    assertThat(versionSuccess(database, "6")).containsExactly(true);
    assertThat(versionSuccess(database, "7")).containsExactly(true);
    assertThat(lifecycleColumns(database)).contains("FIXED_AT", "LAST_SEEN_BLOB_ID", "RAISED_EVENT_SENT");
  }

  @Test
  void should_mark_an_earlier_failed_migration_successful_when_a_later_one_is_applied(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    database.shutdown();
    database = null;
    execute(storageRoot, "UPDATE \"PUBLIC\".\"flyway_schema_history\" SET \"success\" = FALSE WHERE \"version\" = '6'");

    database = new SonarLintDatabase(storageRoot);

    assertThat(versionSuccess(database, "6")).containsExactly(true);
    assertThat(versionSuccess(database, "7")).containsExactly(true);
  }

  @Test
  void should_not_replay_a_failed_migration_when_a_later_one_succeeded(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    database.shutdown();
    database = null;
    execute(storageRoot,
      "UPDATE \"PUBLIC\".\"flyway_schema_history\" SET \"success\" = FALSE WHERE \"version\" = '6'",
      "DROP TABLE SERVER_FINDINGS");

    database = new SonarLintDatabase(storageRoot);

    assertThat(versionSuccess(database, "6")).containsExactly(true);
    assertThat(versionSuccess(database, "7")).containsExactly(true);
    assertThat(tableExists(database, "SERVER_FINDINGS")).isFalse();
  }

  @Test
  void should_keep_going_when_the_replayed_script_finds_an_existing_table_or_index() throws Exception {
    try (var connection = DriverManager.getConnection("jdbc:h2:mem:replay;DB_CLOSE_DELAY=-1", "sa", "");
         var statement = connection.createStatement()) {
      statement.execute("CREATE TABLE RECOVERY_PROBE (id INT)");
      statement.execute("CREATE INDEX idx_recovery_probe ON RECOVERY_PROBE(id)");

      SonarLintDatabase.applyScript(connection, """
        CREATE TABLE RECOVERY_PROBE (id INT);
        CREATE INDEX idx_recovery_probe ON RECOVERY_PROBE(id);
        ALTER TABLE RECOVERY_PROBE ADD COLUMN present INT;
        """);

      try (var columns = statement.executeQuery(
        "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'RECOVERY_PROBE' AND COLUMN_NAME = 'PRESENT'")) {
        assertThat(columns.next()).isTrue();
      }
    }
  }

  @Test
  void should_reject_a_validation_error_that_is_not_a_failed_migration(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    database.shutdown();
    database = null;
    execute(storageRoot, "UPDATE \"PUBLIC\".\"flyway_schema_history\" SET \"checksum\" = 0 WHERE \"version\" = '7'");

    assertThatThrownBy(() -> new SonarLintDatabase(storageRoot))
      .isInstanceOf(FlywayValidateException.class)
      .hasMessageContaining("checksum");
  }

  @Test
  void should_keep_the_original_failure_when_recovery_cannot_repair_the_schema(@TempDir Path tempDir) throws Exception {
    var storageRoot = migratedStorage(tempDir);
    database.shutdown();
    database = null;
    execute(storageRoot,
      "UPDATE \"PUBLIC\".\"flyway_schema_history\" SET \"success\" = FALSE WHERE \"version\" = '7'",
      "ALTER TABLE KNOWN_FINDINGS RENAME TO KNOWN_FINDINGS_BACKUP");

    assertThatThrownBy(() -> new SonarLintDatabase(storageRoot))
      .isInstanceOf(FlywayValidateException.class)
      .hasMessageContaining("Detected failed migration")
      .satisfies(failure -> assertThat(failure.getSuppressed()).anyMatch(SQLException.class::isInstance));
  }

  private Path migratedStorage(Path tempDir) {
    var storageRoot = tempDir.resolve("storage");
    database = new SonarLintDatabase(storageRoot);
    return storageRoot;
  }

  private void storeKnownFinding() {
    database.dsl().execute("INSERT INTO KNOWN_FINDINGS (id, configuration_scope_id, ide_relative_file_path, rule_key, message, introduction_date, finding_type) "
      + "VALUES (RANDOM_UUID(), 'scope', 'Foo.java', 'java:S1481', 'message', CURRENT_TIMESTAMP, 'ISSUE')");
  }

  private static void execute(Path storageRoot, String... statements) throws SQLException {
    var db = storageRoot.resolve("h2").resolve(SonarLintDatabase.SQ_IDE_DB_FILENAME).toAbsolutePath();
    try (var connection = DriverManager.getConnection("jdbc:h2:" + db, "sa", "");
         var statement = connection.createStatement()) {
      for (var sql : statements) {
        statement.execute(sql);
      }
    }
  }

  private static List<Boolean> versionSuccess(SonarLintDatabase database, String version) {
    return database.dsl().fetch("SELECT \"success\" FROM \"PUBLIC\".\"flyway_schema_history\" WHERE \"version\" = ?", version)
      .getValues(0, Boolean.class);
  }

  private static int knownFindingsCount(SonarLintDatabase database) {
    return database.dsl().fetchOne("SELECT COUNT(*) FROM KNOWN_FINDINGS").get(0, Integer.class);
  }

  private static boolean tableExists(SonarLintDatabase database, String table) {
    return database.dsl().fetchOne("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?", table).get(0, Integer.class) > 0;
  }

  private static List<String> lifecycleColumns(SonarLintDatabase database) {
    return new ArrayList<>(database.dsl().fetch(
      "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'KNOWN_FINDINGS' "
        + "AND COLUMN_NAME IN ('FIXED_AT', 'LAST_SEEN_BLOB_ID', 'RAISED_EVENT_SENT')")
      .getValues(0, String.class));
  }

}
