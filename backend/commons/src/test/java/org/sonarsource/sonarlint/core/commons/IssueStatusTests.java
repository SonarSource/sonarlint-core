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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class IssueStatusTests {

  @ParameterizedTest
  @CsvSource({
    "ACCEPTED, ACCEPT",
    "FALSE_POSITIVE, FALSE_POSITIVE"
  })
  void it_should_parse_resolved_issue_statuses(String issueStatus, IssueStatus expected) {
    assertThat(IssueStatus.parseIssueStatus(issueStatus)).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"OPEN", "CONFIRMED", "FIXED", "IN_SANDBOX", "DEFERRED", "", "unknown"})
  void it_should_not_parse_unresolved_issue_statuses(String issueStatus) {
    assertThat(IssueStatus.parseIssueStatus(issueStatus)).isNull();
  }
}
