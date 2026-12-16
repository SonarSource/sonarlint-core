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
package org.sonarsource.sonarlint.core.serverconnection.storage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class InClauseChunks {

  private static final int MAX_IN_CLAUSE_SIZE = 500;

  private InClauseChunks() {
    // utility class
  }

  /**
   * H2 limits the number of bind parameters of a single statement, so large IN clauses must be split into chunks.
   */
  public static <T> void forEachChunk(Collection<T> values, Consumer<List<T>> action) {
    chunks(values).forEach(action);
  }

  public static <T, R> Set<R> collectToSet(Collection<T> values, Function<List<T>, Collection<R>> action) {
    return chunks(values).stream()
      .map(action)
      .flatMap(Collection::stream)
      .collect(Collectors.toUnmodifiableSet());
  }

  public static <T, R> List<R> collectToList(Collection<T> values, Function<List<T>, Collection<R>> action) {
    return chunks(values).stream()
      .map(action)
      .flatMap(Collection::stream)
      .toList();
  }

  private static <T> List<List<T>> chunks(Collection<T> values) {
    var list = List.copyOf(values);
    var chunks = new ArrayList<List<T>>();
    for (var from = 0; from < list.size(); from += MAX_IN_CLAUSE_SIZE) {
      chunks.add(list.subList(from, Math.min(from + MAX_IN_CLAUSE_SIZE, list.size())));
    }
    return chunks;
  }
}
