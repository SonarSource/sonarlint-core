/*
 * SonarLint Core - Server Connection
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
package org.sonarsource.sonarlint.core.serverconnection.issues;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jooq.Condition;
import org.jooq.Configuration;
import org.jooq.Record;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.KnownFindingType;
import org.sonarsource.sonarlint.core.commons.LineWithHash;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;

import static org.sonarsource.sonarlint.core.commons.storage.model.Tables.KNOWN_FINDINGS;
import static org.sonarsource.sonarlint.core.serverconnection.storage.InClauseChunks.collectToList;

public class KnownFindingsRepository {

  public static final Duration FIXED_ISSUE_RETENTION = Duration.ofDays(7);

  private final SonarLintDatabase database;

  public KnownFindingsRepository(SonarLintDatabase database) {
    this.database = database;
  }

  public void purgeIssuesFixedBefore(Instant cutoff) {
    database.dsl().deleteFrom(KNOWN_FINDINGS)
      .where(KNOWN_FINDINGS.FINDING_TYPE.eq(KnownFindingType.ISSUE.name()))
      .and(KNOWN_FINDINGS.FIXED_AT.lt(cutoff))
      .execute();
  }

  public void inTransaction(Consumer<KnownFindingsTransaction> work) {
    database.dsl().transaction((Configuration trx) -> work.accept(new KnownFindingsTransaction(trx)));
  }

  public <T> T inTransactionResult(Function<KnownFindingsTransaction, T> work) {
    return database.dsl().transactionResult((Configuration trx) -> work.apply(new KnownFindingsTransaction(trx)));
  }

  public void storeKnownIssues(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownIssues) {
    inTransaction(tx -> tx.storeKnownIssues(configurationScopeId, clientRelativePath, newKnownIssues));
  }

  public void storeKnownSecurityHotspots(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownSecurityHotspots) {
    inTransaction(tx -> tx.storeKnownSecurityHotspots(configurationScopeId, clientRelativePath, newKnownSecurityHotspots));
  }

  public List<KnownFinding> loadSecurityHotspotsForFile(String configurationScopeId, Path filePath) {
    return database.dsl().selectFrom(KNOWN_FINDINGS)
      .where(findingsForFile(configurationScopeId, filePath, KnownFindingType.HOTSPOT))
      .fetch(KnownFindingsRepository::recordToKnownFinding);
  }

  public List<KnownFinding> loadIssuesForFile(String configurationScopeId, Path filePath, Instant fixedSince) {
    return database.dsl().selectFrom(KNOWN_FINDINGS)
      .where(findingsForFile(configurationScopeId, filePath, KnownFindingType.ISSUE))
      .and(KNOWN_FINDINGS.FIXED_AT.isNull().or(KNOWN_FINDINGS.FIXED_AT.ge(fixedSince)))
      .fetch(KnownFindingsRepository::recordToKnownFinding);
  }

  private static Condition findingsForFile(String configurationScopeId, Path filePath, KnownFindingType type) {
    return KNOWN_FINDINGS.CONFIGURATION_SCOPE_ID.eq(configurationScopeId)
      .and(KNOWN_FINDINGS.IDE_RELATIVE_FILE_PATH.eq(filePath.toString()))
      .and(KNOWN_FINDINGS.FINDING_TYPE.eq(type.name()));
  }

  public List<KnownFinding> markAsFixed(Collection<UUID> ids, Instant fixedAt) {
    return inTransactionResult(tx -> tx.markAsFixed(ids, fixedAt));
  }

  public void markRaisedEventSent(Collection<UUID> ids) {
    inTransaction(tx -> tx.markRaisedEventSent(ids));
  }

  public Optional<KnownFinding> findActiveIssueByServerKey(String configurationScopeId, String serverKey) {
    return database.dsl()
      .selectFrom(KNOWN_FINDINGS)
      .where(KNOWN_FINDINGS.CONFIGURATION_SCOPE_ID.eq(configurationScopeId)
        .and(KNOWN_FINDINGS.SERVER_KEY.eq(serverKey))
        .and(KNOWN_FINDINGS.FINDING_TYPE.eq(KnownFindingType.ISSUE.name()))
        .and(KNOWN_FINDINGS.FIXED_AT.isNull()))
      .orderBy(KNOWN_FINDINGS.ID.asc())
      .limit(1)
      .fetchOptional(KnownFindingsRepository::recordToKnownFinding);
  }

  public List<KnownFinding> findActiveLocalOnlyIssuesByIds(String configurationScopeId, Collection<UUID> ids) {
    return collectToList(ids, chunk -> findChunkActiveLocalOnlyIssuesByIds(configurationScopeId, chunk));
  }

  private List<KnownFinding> findChunkActiveLocalOnlyIssuesByIds(String configurationScopeId, List<UUID> ids) {
    return database.dsl()
      .selectFrom(KNOWN_FINDINGS)
      .where(KNOWN_FINDINGS.CONFIGURATION_SCOPE_ID.eq(configurationScopeId)
        .and(KNOWN_FINDINGS.ID.in(ids))
        .and(KNOWN_FINDINGS.FINDING_TYPE.eq(KnownFindingType.ISSUE.name()))
        .and(KNOWN_FINDINGS.FIXED_AT.isNull())
        .and(KNOWN_FINDINGS.SERVER_KEY.isNull()))
      .fetch(KnownFindingsRepository::recordToKnownFinding);
  }

  static KnownFinding recordToKnownFinding(Record rec) {
    var id = rec.get(KNOWN_FINDINGS.ID);
    var textRangeWithHash = getTextRangeWithHash(rec);
    var lineWithHash = getLineWithHash(rec);
    return KnownFinding.fromStorage(
      id,
      rec.get(KNOWN_FINDINGS.SERVER_KEY),
      textRangeWithHash, lineWithHash,
      rec.get(KNOWN_FINDINGS.RULE_KEY),
      rec.get(KNOWN_FINDINGS.MESSAGE),
      rec.get(KNOWN_FINDINGS.INTRODUCTION_DATE),
      rec.get(KNOWN_FINDINGS.FIXED_AT),
      rec.get(KNOWN_FINDINGS.LAST_SEEN_BLOB_ID),
      rec.get(KNOWN_FINDINGS.RAISED_EVENT_SENT));
  }

  private static LineWithHash getLineWithHash(Record rec) {
    var line = rec.get(KNOWN_FINDINGS.LINE);
    if (line == null) {
      return null;
    }
    var hash = rec.get(KNOWN_FINDINGS.LINE_HASH);
    return new LineWithHash(line, hash);
  }

  private static TextRangeWithHash getTextRangeWithHash(Record rec) {
    var startLine = rec.get(KNOWN_FINDINGS.START_LINE);
    if (startLine == null) {
      return null;
    }
    var endLine = rec.get(KNOWN_FINDINGS.END_LINE);
    var startLineOffset = rec.get(KNOWN_FINDINGS.START_LINE_OFFSET);
    var endLineOffset = rec.get(KNOWN_FINDINGS.END_LINE_OFFSET);
    var hash = rec.get(KNOWN_FINDINGS.TEXT_RANGE_HASH);
    return new TextRangeWithHash(startLine, startLineOffset, endLine, endLineOffset, hash);
  }
}
