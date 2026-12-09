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
package org.sonarsource.sonarlint.core.commons;

import java.time.Instant;
import java.util.UUID;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;

public class KnownFinding {
  private final UUID id;
  private final String serverKey;
  private final TextRangeWithHash textRangeWithHash;
  private final LineWithHash lineWithHash;
  private final String ruleKey;
  private final String message;
  private final Instant introductionDate;
  private final Instant fixedAt;
  private final String lastSeenBlobId;
  private final boolean raisedEventSent;

  public static KnownFinding forStorage(UUID id, @Nullable String serverKey, @Nullable TextRangeWithHash textRangeWithHash, @Nullable LineWithHash lineWithHash, String ruleKey,
    String message, Instant introductionDate, @Nullable String lastSeenBlobId) {
    return new KnownFinding(id, serverKey, textRangeWithHash, lineWithHash, ruleKey, message, introductionDate, null, lastSeenBlobId, false);
  }

  public static KnownFinding fromStorage(UUID id, @Nullable String serverKey, @Nullable TextRangeWithHash textRangeWithHash, @Nullable LineWithHash lineWithHash, String ruleKey,
    String message, Instant introductionDate, @Nullable Instant fixedAt, @Nullable String lastSeenBlobId, boolean raisedEventSent) {
    return new KnownFinding(id, serverKey, textRangeWithHash, lineWithHash, ruleKey, message, introductionDate, fixedAt, lastSeenBlobId, raisedEventSent);
  }

  private KnownFinding(UUID id, @Nullable String serverKey, @Nullable TextRangeWithHash textRangeWithHash, @Nullable LineWithHash lineWithHash, String ruleKey, String message,
    Instant introductionDate, @Nullable Instant fixedAt, @Nullable String lastSeenBlobId, boolean raisedEventSent) {
    this.id = id;
    this.serverKey = serverKey;
    this.textRangeWithHash = textRangeWithHash;
    this.lineWithHash = lineWithHash;
    this.ruleKey = ruleKey;
    this.message = message;
    this.introductionDate = introductionDate;
    this.fixedAt = fixedAt;
    this.lastSeenBlobId = lastSeenBlobId;
    this.raisedEventSent = raisedEventSent;
  }

  public UUID getId() {
    return id;
  }

  @CheckForNull
  public String getServerKey() {
    return serverKey;
  }

  @CheckForNull
  public TextRangeWithHash getTextRangeWithHash() {
    return textRangeWithHash;
  }

  @CheckForNull
  public LineWithHash getLineWithHash() {
    return lineWithHash;
  }

  public String getRuleKey() {
    return ruleKey;
  }

  public String getMessage() {
    return message;
  }

  public Instant getIntroductionDate() {
    return introductionDate;
  }

  @CheckForNull
  public Instant getFixedAt() {
    return fixedAt;
  }

  @CheckForNull
  public String getLastSeenBlobId() {
    return lastSeenBlobId;
  }

  public boolean isRaisedEventSent() {
    return raisedEventSent;
  }
}
