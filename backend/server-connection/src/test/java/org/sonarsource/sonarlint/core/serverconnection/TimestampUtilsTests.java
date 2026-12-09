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
package org.sonarsource.sonarlint.core.serverconnection;

import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TimestampUtilsTests {

  private static final Instant INSTANT = Instant.parse("2026-02-03T04:05:06Z");
  private static final LocalDateTime LOCAL_DATE_TIME = LocalDateTime.of(2026, 2, 3, 4, 5, 6);

  @Test
  void should_convert_instant_to_utc_local_date_time() {
    assertThat(TimestampUtils.toLocalDateTime(INSTANT)).isEqualTo(LOCAL_DATE_TIME);
  }

  @Test
  void should_convert_utc_local_date_time_to_instant() {
    assertThat(TimestampUtils.toInstant(LOCAL_DATE_TIME)).isEqualTo(INSTANT);
  }

  @Test
  void should_convert_non_null_instant_to_local_date_time_or_null() {
    assertThat(TimestampUtils.toLocalDateTimeOrNull(INSTANT)).isEqualTo(LOCAL_DATE_TIME);
  }

  @Test
  void should_convert_null_instant_to_null_local_date_time() {
    assertThat(TimestampUtils.toLocalDateTimeOrNull(null)).isNull();
  }

  @Test
  void should_convert_non_null_local_date_time_to_instant_or_null() {
    assertThat(TimestampUtils.toInstantOrNull(LOCAL_DATE_TIME)).isEqualTo(INSTANT);
  }

  @Test
  void should_convert_null_local_date_time_to_null_instant() {
    assertThat(TimestampUtils.toInstantOrNull(null)).isNull();
  }

}
