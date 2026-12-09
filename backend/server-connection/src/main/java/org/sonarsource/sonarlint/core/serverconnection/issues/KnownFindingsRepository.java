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
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.jooq.Configuration;
import org.jooq.Record;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.KnownFindingType;
import org.sonarsource.sonarlint.core.commons.LineWithHash;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;

import static org.sonarsource.sonarlint.core.commons.storage.model.Tables.KNOWN_FINDINGS;
import static org.sonarsource.sonarlint.core.serverconnection.TimestampUtils.toInstant;
import static org.sonarsource.sonarlint.core.serverconnection.TimestampUtils.toInstantOrNull;
import static org.sonarsource.sonarlint.core.serverconnection.TimestampUtils.toLocalDateTime;
import static org.sonarsource.sonarlint.core.serverconnection.TimestampUtils.toLocalDateTimeOrNull;

public class KnownFindingsRepository {

  private final SonarLintDatabase database;

  public KnownFindingsRepository(SonarLintDatabase database) {
    this.database = database;
  }

  public void storeKnownIssues(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownIssues) {
    storeKnownFindings(configurationScopeId, clientRelativePath, newKnownIssues, KnownFindingType.ISSUE);
  }

  public void storeKnownSecurityHotspots(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownSecurityHotspots) {
    storeKnownFindings(configurationScopeId, clientRelativePath, newKnownSecurityHotspots, KnownFindingType.HOTSPOT);
  }

  public List<KnownFinding> loadSecurityHotspotsForFile(String configurationScopeId, Path filePath) {
    return getKnownFindingsForFile(configurationScopeId, filePath, KnownFindingType.HOTSPOT);
  }

  public List<KnownFinding> loadIssuesForFile(String configurationScopeId, Path filePath) {
    return getKnownFindingsForFile(configurationScopeId, filePath, KnownFindingType.ISSUE);
  }

  public void markAsFixed(Collection<UUID> ids, Instant fixedAt) {
    database.dsl()
      .update(KNOWN_FINDINGS)
      .set(KNOWN_FINDINGS.FIXED_AT, toLocalDateTime(fixedAt))
      .where(KNOWN_FINDINGS.ID.in(ids))
      .execute();
  }

  public void markRaisedEventSent(Collection<UUID> ids) {
    database.dsl()
      .update(KNOWN_FINDINGS)
      .set(KNOWN_FINDINGS.RAISED_EVENT_SENT, true)
      .where(KNOWN_FINDINGS.ID.in(ids))
      .execute();
  }

  private void storeKnownFindings(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownFindings, KnownFindingType type) {
    database.dsl().transaction((Configuration trx) -> newKnownFindings.forEach(finding -> {
      var textRangeWithHash = finding.getTextRangeWithHash();
      var startLine = textRangeWithHash == null ? null : textRangeWithHash.getStartLine();
      var startLineOffset = textRangeWithHash == null ? null : textRangeWithHash.getStartLineOffset();
      var endLine = textRangeWithHash == null ? null : textRangeWithHash.getEndLine();
      var endLineOffset = textRangeWithHash == null ? null : textRangeWithHash.getEndLineOffset();
      var textRangeHash = textRangeWithHash == null ? null : textRangeWithHash.getHash();

      var lineWithHash = finding.getLineWithHash();
      var line = lineWithHash == null ? null : lineWithHash.getNumber();
      var lineHash = lineWithHash == null ? null : lineWithHash.getHash();
      var introDate = toLocalDateTime(finding.getIntroductionDate());
      var fixedAt = toLocalDateTimeOrNull(finding.getFixedAt());
      trx.dsl().mergeInto(KNOWN_FINDINGS)
        .using(trx.dsl().selectOne())
        .on(KNOWN_FINDINGS.ID.eq(finding.getId()))
        .whenMatchedThenUpdate()
        .set(KNOWN_FINDINGS.CONFIGURATION_SCOPE_ID, configurationScopeId)
        .set(KNOWN_FINDINGS.IDE_RELATIVE_FILE_PATH, clientRelativePath.toString())
        .set(KNOWN_FINDINGS.SERVER_KEY, finding.getServerKey())
        .set(KNOWN_FINDINGS.RULE_KEY, finding.getRuleKey())
        .set(KNOWN_FINDINGS.MESSAGE, finding.getMessage())
        .set(KNOWN_FINDINGS.INTRODUCTION_DATE, introDate)
        .set(KNOWN_FINDINGS.FINDING_TYPE, type.name())
        .set(KNOWN_FINDINGS.START_LINE, startLine)
        .set(KNOWN_FINDINGS.START_LINE_OFFSET, startLineOffset)
        .set(KNOWN_FINDINGS.END_LINE, endLine)
        .set(KNOWN_FINDINGS.END_LINE_OFFSET, endLineOffset)
        .set(KNOWN_FINDINGS.TEXT_RANGE_HASH, textRangeHash)
        .set(KNOWN_FINDINGS.LINE, line)
        .set(KNOWN_FINDINGS.LINE_HASH, lineHash)
        .set(KNOWN_FINDINGS.FIXED_AT, fixedAt)
        .set(KNOWN_FINDINGS.LAST_SEEN_BLOB_ID, finding.getLastSeenBlobId())
        .set(KNOWN_FINDINGS.RAISED_EVENT_SENT, finding.isRaisedEventSent())
        .whenNotMatchedThenInsert(KNOWN_FINDINGS.ID, KNOWN_FINDINGS.CONFIGURATION_SCOPE_ID, KNOWN_FINDINGS.IDE_RELATIVE_FILE_PATH, KNOWN_FINDINGS.SERVER_KEY,
          KNOWN_FINDINGS.RULE_KEY, KNOWN_FINDINGS.MESSAGE, KNOWN_FINDINGS.INTRODUCTION_DATE, KNOWN_FINDINGS.FINDING_TYPE,
          KNOWN_FINDINGS.START_LINE, KNOWN_FINDINGS.START_LINE_OFFSET, KNOWN_FINDINGS.END_LINE, KNOWN_FINDINGS.END_LINE_OFFSET, KNOWN_FINDINGS.TEXT_RANGE_HASH,
          KNOWN_FINDINGS.LINE, KNOWN_FINDINGS.LINE_HASH,
          KNOWN_FINDINGS.FIXED_AT, KNOWN_FINDINGS.LAST_SEEN_BLOB_ID, KNOWN_FINDINGS.RAISED_EVENT_SENT)
        .values(finding.getId(), configurationScopeId, clientRelativePath.toString(), finding.getServerKey(), finding.getRuleKey(),
          finding.getMessage(), introDate, type.name(),
          startLine, startLineOffset, endLine, endLineOffset, textRangeHash,
          line, lineHash,
          fixedAt, finding.getLastSeenBlobId(), finding.isRaisedEventSent())
        .execute();
    }));
  }

  private List<KnownFinding> getKnownFindingsForFile(String configurationScopeId, Path filePath, KnownFindingType type) {
    var issuesInFile = database.dsl()
      .selectFrom(KNOWN_FINDINGS)
      .where(KNOWN_FINDINGS.CONFIGURATION_SCOPE_ID.eq(configurationScopeId)
        .and(KNOWN_FINDINGS.IDE_RELATIVE_FILE_PATH.eq(filePath.toString()))
        .and(KNOWN_FINDINGS.FINDING_TYPE.eq(type.name())))
      .fetch();
    return issuesInFile.stream()
      .map(KnownFindingsRepository::recordToKnownFinding)
      .toList();
  }

  private static KnownFinding recordToKnownFinding(Record rec) {
    var id = rec.get(KNOWN_FINDINGS.ID);
    var introductionDate = toInstant(rec.get(KNOWN_FINDINGS.INTRODUCTION_DATE));
    var textRangeWithHash = getTextRangeWithHash(rec);
    var lineWithHash = getLineWithHash(rec);
    var fixedAt = toInstantOrNull(rec.get(KNOWN_FINDINGS.FIXED_AT));
    return new KnownFinding(
      id,
      rec.get(KNOWN_FINDINGS.SERVER_KEY),
      textRangeWithHash, lineWithHash,
      rec.get(KNOWN_FINDINGS.RULE_KEY),
      rec.get(KNOWN_FINDINGS.MESSAGE),
      introductionDate,
      fixedAt,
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
