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
import java.time.ZoneOffset;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;

public class TimestampUtils {

  private TimestampUtils() {
    // utility class
  }

  public static LocalDateTime toLocalDateTime(Instant instant) {
    return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  public static Instant toInstant(LocalDateTime dateTime) {
    return dateTime.toInstant(ZoneOffset.UTC);
  }

  @CheckForNull
  public static LocalDateTime toLocalDateTimeOrNull(@Nullable Instant instant) {
    return instant == null ? null : toLocalDateTime(instant);
  }

  @CheckForNull
  public static Instant toInstantOrNull(@Nullable LocalDateTime dateTime) {
    return dateTime == null ? null : toInstant(dateTime);
  }
}
