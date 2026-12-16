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
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.KnownFindingType;

import static org.sonarsource.sonarlint.core.commons.storage.model.Tables.KNOWN_FINDINGS;
import static org.sonarsource.sonarlint.core.serverconnection.storage.InClauseChunks.collectToList;
import static org.sonarsource.sonarlint.core.serverconnection.storage.InClauseChunks.forEachChunk;

public class KnownFindingsTransaction {

  private final Configuration trx;

  KnownFindingsTransaction(Configuration trx) {
    this.trx = trx;
  }

  public void storeKnownIssues(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownIssues) {
    storeKnownFindings(configurationScopeId, clientRelativePath, newKnownIssues, KnownFindingType.ISSUE);
  }

  public void storeKnownSecurityHotspots(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownSecurityHotspots) {
    storeKnownFindings(configurationScopeId, clientRelativePath, newKnownSecurityHotspots, KnownFindingType.HOTSPOT);
  }

  public List<KnownFinding> markAsFixed(Collection<UUID> ids, Instant fixedAt) {
    return collectToList(ids, chunk -> markChunkAsFixed(chunk, fixedAt));
  }

  public void markRaisedEventSent(Collection<UUID> ids) {
    forEachChunk(ids, this::markChunkRaisedEventSent);
  }

  private List<KnownFinding> markChunkAsFixed(List<UUID> ids, Instant fixedAt) {
    return trx.dsl()
      .update(KNOWN_FINDINGS)
      .set(KNOWN_FINDINGS.FIXED_AT, fixedAt)
      .where(KNOWN_FINDINGS.ID.in(ids).and(KNOWN_FINDINGS.FIXED_AT.isNull()))
      .returning()
      .fetch(KnownFindingsRepository::recordToKnownFinding);
  }

  private void markChunkRaisedEventSent(List<UUID> ids) {
    trx.dsl()
      .update(KNOWN_FINDINGS)
      .set(KNOWN_FINDINGS.RAISED_EVENT_SENT, true)
      .where(KNOWN_FINDINGS.ID.in(ids))
      .execute();
  }

  private void storeKnownFindings(String configurationScopeId, Path clientRelativePath, List<KnownFinding> newKnownFindings, KnownFindingType type) {
    newKnownFindings.forEach(finding -> upsertKnownFinding(configurationScopeId, clientRelativePath, finding, type));
  }

  private void upsertKnownFinding(String configurationScopeId, Path clientRelativePath, KnownFinding finding, KnownFindingType type) {
    var textRangeWithHash = finding.getTextRangeWithHash();
    var startLine = textRangeWithHash == null ? null : textRangeWithHash.getStartLine();
    var startLineOffset = textRangeWithHash == null ? null : textRangeWithHash.getStartLineOffset();
    var endLine = textRangeWithHash == null ? null : textRangeWithHash.getEndLine();
    var endLineOffset = textRangeWithHash == null ? null : textRangeWithHash.getEndLineOffset();
    var textRangeHash = textRangeWithHash == null ? null : textRangeWithHash.getHash();

    var lineWithHash = finding.getLineWithHash();
    var line = lineWithHash == null ? null : lineWithHash.getNumber();
    var lineHash = lineWithHash == null ? null : lineWithHash.getHash();
    var introDate = finding.getIntroductionDate();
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
      .setNull(KNOWN_FINDINGS.FIXED_AT)
      .set(KNOWN_FINDINGS.LAST_SEEN_BLOB_ID, finding.getLastSeenBlobId())
      .whenNotMatchedThenInsert(KNOWN_FINDINGS.ID, KNOWN_FINDINGS.CONFIGURATION_SCOPE_ID, KNOWN_FINDINGS.IDE_RELATIVE_FILE_PATH, KNOWN_FINDINGS.SERVER_KEY,
        KNOWN_FINDINGS.RULE_KEY, KNOWN_FINDINGS.MESSAGE, KNOWN_FINDINGS.INTRODUCTION_DATE, KNOWN_FINDINGS.FINDING_TYPE,
        KNOWN_FINDINGS.START_LINE, KNOWN_FINDINGS.START_LINE_OFFSET, KNOWN_FINDINGS.END_LINE, KNOWN_FINDINGS.END_LINE_OFFSET, KNOWN_FINDINGS.TEXT_RANGE_HASH,
        KNOWN_FINDINGS.LINE, KNOWN_FINDINGS.LINE_HASH,
        KNOWN_FINDINGS.LAST_SEEN_BLOB_ID)
      .values(finding.getId(), configurationScopeId, clientRelativePath.toString(), finding.getServerKey(), finding.getRuleKey(),
        finding.getMessage(), introDate, type.name(),
        startLine, startLineOffset, endLine, endLineOffset, textRangeHash,
        line, lineHash,
        finding.getLastSeenBlobId())
      .execute();
  }
}
