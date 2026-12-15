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
package org.sonarsource.sonarlint.core.plugin;

import javax.annotation.Nullable;

/**
 * Published once the plugins of a connection ({@code null} for the embedded plugins) have been unloaded or reloaded after they
 * changed, so a listener reads the new plugins without depending on the order of the other listeners.
 * <p>
 * When an analysis scheduler uses the plugins, the reload is asynchronous and this event is published on the analysis thread
 * once the reset has completed; it is not published when the reset fails or the scheduler stops. Otherwise it is published on the
 * caller thread once the unload (or reload) has completed, and plugins that were only unloaded are loaded again on next use.
 * A listener must not block or throw: hand any work off to another executor.
 */
public record PluginsReloadedEvent(@Nullable String connectionId) {
}
