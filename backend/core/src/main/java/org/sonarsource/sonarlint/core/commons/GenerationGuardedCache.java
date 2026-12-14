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
package org.sonarsource.sonarlint.core.commons;

import com.google.common.annotations.VisibleForTesting;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.CheckForNull;

/**
 * Values loaded on demand, one load at a time per key, while an eviction never waits for a load in progress: it
 * bumps the generation of the key instead, and a load that sees a new generation discards what it loaded and loads
 * again, so a value loaded from the state before an eviction is never cached after it. Independent keys never wait
 * for each other.
 */
public final class GenerationGuardedCache<K, V> {

  private final Map<K, V> values = new ConcurrentHashMap<>();
  private final Map<K, LoadSlot> slots = new ConcurrentHashMap<>();

  @CheckForNull
  public V get(K key) {
    return values.get(key);
  }

  public Map<K, V> snapshot() {
    return Map.copyOf(values);
  }

  /**
   * @param onDiscarded receives each value loaded while the key was evicted: it is not cached, and loaded again
   */
  public Lookup<V> getOrLoad(K key, Supplier<V> loader, Consumer<V> onDiscarded) {
    while (true) {
      var cached = values.get(key);
      if (cached != null) {
        return new Lookup<>(cached, false);
      }
      var slot = slots.computeIfAbsent(key, k -> new LoadSlot());
      V loaded;
      synchronized (slot.loadLock) {
        cached = values.get(key);
        if (cached != null) {
          return new Lookup<>(cached, false);
        }
        var generation = slot.generation();
        loaded = loader.get();
        if (slot.storeIfUnchanged(generation, () -> values.put(key, loaded))) {
          return new Lookup<>(loaded, true);
        }
      }
      onDiscarded.accept(loaded);
    }
  }

  /**
   * Removes the value in the same step as the generation bump, so that no load can store between them and have its new
   * value evicted by an older eviction. {@code onEvicted} runs within that step with the removed value, if any.
   */
  public void evict(K key, Consumer<V> onEvicted) {
    // Done inside compute so that no slot can be created for this key meanwhile: without a slot, no load is in
    // progress.
    slots.compute(key, (k, slot) -> {
      if (slot == null) {
        remove(k, onEvicted);
      } else {
        slot.bumpAndRun(() -> remove(k, onEvicted));
      }
      return slot;
    });
  }

  private void remove(K key, Consumer<V> onEvicted) {
    var removed = values.remove(key);
    if (removed != null) {
      onEvicted.accept(removed);
    }
  }

  /**
   * Forgets the load state of a key that is gone. A load still running for it does not cache what it loaded.
   */
  public void forget(K key) {
    var slot = slots.remove(key);
    if (slot != null) {
      // Once removed, the slot is out of reach of the evictions of this key, so a load still running would not see
      // them.
      slot.bumpAndRun(() -> {
      });
    }
  }

  @VisibleForTesting
  public int loadStateCount() {
    return slots.size();
  }

  /**
   * @param loaded whether this call loaded the value, rather than finding it cached
   */
  public record Lookup<V>(V value, boolean loaded) {
  }

  private static final class LoadSlot {
    private final Object loadLock = new Object();
    private long generation;

    private synchronized long generation() {
      return generation;
    }

    /**
     * Only held to compare and store, or to bump and evict, never while loading, so an eviction never waits for a load.
     */
    private synchronized boolean storeIfUnchanged(long expectedGeneration, Runnable store) {
      if (generation != expectedGeneration) {
        return false;
      }
      store.run();
      return true;
    }

    private synchronized void bumpAndRun(Runnable evict) {
      generation++;
      evict.run();
    }
  }

}
