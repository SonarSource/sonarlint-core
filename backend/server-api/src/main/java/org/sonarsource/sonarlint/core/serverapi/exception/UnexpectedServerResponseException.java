/*
 * SonarLint Core - Server API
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
package org.sonarsource.sonarlint.core.serverapi.exception;

import org.sonarsource.sonarlint.core.commons.SonarLintException;

public class UnexpectedServerResponseException extends SonarLintException {
  private final int statusCode;

  public UnexpectedServerResponseException(String message) {
    this(message, 0);
  }

  public UnexpectedServerResponseException(String message, int statusCode) {
    super(message);
    this.statusCode = statusCode;
  }

  /**
   * @return the HTTP status of the failed response, or 0 when unknown
   */
  public int getStatusCode() {
    return statusCode;
  }
}
