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
  private final Consumer<K> afterSlotLookup;

  public GenerationGuardedCache() {
    this(key -> {
    });
  }

  /**
   * @param afterSlotLookup runs between the lookup of the load slot of a key and its load, to test what happens there
   */
  @VisibleForTesting
  GenerationGuardedCache(Consumer<K> afterSlotLookup) {
    this.afterSlotLookup = afterSlotLookup;
  }

  @CheckForNull
  public V get(K key) {
    return values.get(key);
  }

  public Map<K, V> snapshot() {
    return Map.copyOf(values);
  }

  /**
   * @param onDiscarded receives each value loaded while the key was evicted or forgotten: it is not cached, and
   * loaded again
   */
  public Lookup<V> getOrLoad(K key, Supplier<V> loader, Consumer<V> onDiscarded) {
    while (true) {
      var cached = values.get(key);
      if (cached != null) {
        return new Lookup<>(cached, false);
      }
      var slot = slots.computeIfAbsent(key, k -> new LoadSlot());
      afterSlotLookup.accept(key);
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
   * Forgets the load state of a key that is gone. A load that took the forgotten state, even one that has not started
   * yet, does not cache what it loaded: it is discarded, and loaded again with a new state.
   */
  public void forget(K key) {
    // Marked and removed in one step, so that no load can store through it once a new slot can exist for this key.
    slots.compute(key, (k, slot) -> {
      if (slot != null) {
        slot.markForgotten();
      }
      return null;
    });
  }

  /**
   * @return the number of keys that hold load state, which {@link #forget} releases
   */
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
    private boolean forgotten;

    private synchronized long generation() {
      return generation;
    }

    /**
     * Only held to compare and store, or to bump and evict, never while loading, so an eviction never waits for a load.
     */
    private synchronized boolean storeIfUnchanged(long expectedGeneration, Runnable store) {
      // Forgotten is checked on its own: a load can read the generation after the slot was forgotten.
      if (forgotten || generation != expectedGeneration) {
        return false;
      }
      store.run();
      return true;
    }

    private synchronized void bumpAndRun(Runnable evict) {
      generation++;
      evict.run();
    }

    private synchronized void markForgotten() {
      forgotten = true;
    }
  }

}
