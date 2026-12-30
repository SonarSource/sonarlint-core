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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import org.flywaydb.core.api.MigrationVersion;

/**
 * Reads and writes {@code flyway_schema_history}. Recovery uses it because Flyway will not retry a migration it has recorded as failed.
 */
final class FlywaySchemaHistoryRepository {
  private static final String HISTORY = "\"PUBLIC\".\"flyway_schema_history\"";

  private final Connection connection;

  FlywaySchemaHistoryRepository(Connection connection) {
    this.connection = connection;
  }

  boolean hasSuccessfulAttempt(String version) throws SQLException {
    try (var query = prepare("SELECT COUNT(*) FROM " + HISTORY + " WHERE \"version\" = ? AND \"success\" = TRUE", version);
         var results = query.executeQuery()) {
      return results.next() && results.getInt(1) > 0;
    }
  }

  /**
   * A later successful migration means the schema has moved on, so the failed script must not be replayed against it.
   */
  boolean hasLaterSuccessfulMigration(String version) throws SQLException {
    var current = MigrationVersion.fromVersion(version);
    try (var query = connection.prepareStatement("SELECT \"version\" FROM " + HISTORY + " WHERE \"success\" = TRUE AND \"version\" IS NOT NULL");
         var results = query.executeQuery()) {
      while (results.next()) {
        if (MigrationVersion.fromVersion(results.getString(1)).compareTo(current) > 0) {
          return true;
        }
      }
    }
    return false;
  }

  void markFailedAttemptSuccessful(String version) throws SQLException {
    Integer rankToKeep;
    try (var query = prepare("SELECT MAX(\"installed_rank\") FROM " + HISTORY + " WHERE \"version\" = ? AND \"success\" = FALSE", version);
         var results = query.executeQuery()) {
      if (!results.next() || results.getObject(1) == null) {
        return;
      }
      rankToKeep = results.getInt(1);
    }
    try (var update = connection.prepareStatement("UPDATE " + HISTORY + " SET \"success\" = TRUE WHERE \"installed_rank\" = ?")) {
      update.setInt(1, rankToKeep);
      update.executeUpdate();
    }
    deleteFailedAttempts(version);
  }

  void deleteFailedAttempts(String version) throws SQLException {
    try (var delete = prepare("DELETE FROM " + HISTORY + " WHERE \"version\" = ? AND \"success\" = FALSE", version)) {
      delete.executeUpdate();
    }
  }

  private PreparedStatement prepare(String sql, String version) throws SQLException {
    var query = connection.prepareStatement(sql);
    try {
      query.setString(1, version);
      return query;
    } catch (SQLException e) {
      query.close();
      throw e;
    }
  }
}
