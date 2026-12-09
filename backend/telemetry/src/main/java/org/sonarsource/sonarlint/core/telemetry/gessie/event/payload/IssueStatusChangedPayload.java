/*
 * SonarLint Core - Telemetry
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
package org.sonarsource.sonarlint.core.telemetry.gessie.event.payload;

import java.util.UUID;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange;

public record IssueStatusChangedPayload(
  UUID issueKeyFromIde,
  @Nullable String issueKeyFromServer,
  String ruleKey,
  String resolution,
  String sonarlintVersion
) {

  public static IssueStatusChangedPayload from(IssueStatusChange change, String sonarlintVersion) {
    var resolution = switch (change.resolution()) {
      case RAISED -> "raised";
      case FIXED -> "fixed";
      case REINTRODUCED -> "reintroduced";
      case ACCEPTED -> "accepted";
      case FALSE_POSITIVE -> "false-positive";
    };
    return new IssueStatusChangedPayload(change.issueKeyFromIde(), change.issueKeyFromServer(), change.ruleKey(), resolution, sonarlintVersion);
  }
}
