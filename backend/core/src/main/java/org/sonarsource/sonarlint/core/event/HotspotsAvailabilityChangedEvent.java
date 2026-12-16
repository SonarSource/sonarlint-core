/*
 * SonarLint Core - Implementation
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
package org.sonarsource.sonarlint.core.event;

import javax.annotation.Nullable;

/**
 * Published when the availability status of the hotspots of a configuration scope, or the connection it resolves to, changes.
 * The client is only told about the changes of {@link HotspotsAvailabilityStatus#isAvailable()}.
 *
 * @param connectionId the connection the scope resolved to, null when it is not bound
 */
public record HotspotsAvailabilityChangedEvent(String configScopeId, @Nullable String connectionId, HotspotsAvailabilityStatus status) {
}
