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

import java.util.ArrayList;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GenerationGuardedCacheTests {

  private final GenerationGuardedCache<String, String> underTest = new GenerationGuardedCache<>();

  @Test
  void it_should_load_once_and_then_return_the_cached_value() {
    var loads = new AtomicInteger();

    var first = underTest.getOrLoad("key", () -> "value" + loads.incrementAndGet(), discarded -> {
    });
    var second = underTest.getOrLoad("key", () -> "value" + loads.incrementAndGet(), discarded -> {
    });

    assertThat(first).isEqualTo(new GenerationGuardedCache.Lookup<>("value1", true));
    assertThat(second).isEqualTo(new GenerationGuardedCache.Lookup<>("value1", false));
  }

  @Test
  void it_should_discard_and_redo_a_load_that_overlapped_an_eviction() {
    var discarded = new ArrayList<String>();
    var loads = new AtomicInteger();

    var lookup = underTest.getOrLoad("key", () -> {
      if (loads.incrementAndGet() == 1) {
        underTest.evict("key", evicted -> {
        });
        return "stale";
      }
      return "fresh";
    }, discarded::add);

    assertThat(lookup.value()).isEqualTo("fresh");
    assertThat(underTest.get("key")).isEqualTo("fresh");
    assertThat(discarded).containsExactly("stale");
  }

  @Test
  void it_should_evict_without_waiting_for_a_load_in_progress() throws Exception {
    var loading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var load = startLoad("key", loading, release);
    try {
      assertThat(loading.await(5, TimeUnit.SECONDS)).isTrue();

      var evict = new FutureTask<>(() -> {
        underTest.evict("key", evicted -> {
        });
        return true;
      });
      new Thread(evict).start();

      assertThat(evict.get(5, TimeUnit.SECONDS)).isTrue();
    } finally {
      release.countDown();
    }
    load.get(5, TimeUnit.SECONDS);
  }

  @Test
  void it_should_not_make_a_key_wait_for_the_load_of_another_key() throws Exception {
    var loading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var slow = startLoad("slow", loading, release);
    try {
      assertThat(loading.await(5, TimeUnit.SECONDS)).isTrue();

      var other = new FutureTask<>(() -> underTest.getOrLoad("other", () -> "other", discarded -> {
      }).value());
      new Thread(other).start();

      assertThat(other.get(5, TimeUnit.SECONDS)).isEqualTo("other");
    } finally {
      release.countDown();
    }
    assertThat(slow.get(5, TimeUnit.SECONDS)).isEqualTo("slow");
  }

  @Test
  void it_should_give_the_evicted_value_and_forget_the_load_state_of_a_key() {
    underTest.getOrLoad("key", () -> "value", discarded -> {
    });
    var evicted = new ArrayList<String>();

    underTest.evict("key", evicted::add);
    underTest.forget("key");

    assertThat(evicted).containsExactly("value");
    assertThat(underTest.get("key")).isNull();
    assertThat(underTest.loadStateCount()).isZero();
  }

  @Test
  void it_should_discard_a_load_whose_slot_was_forgotten_before_it_started() {
    var cache = forgettingOnceAfterTheSlotLookup();
    var discarded = new ArrayList<String>();
    var loads = new AtomicInteger();

    var lookup = cache.getOrLoad("key", () -> "value" + loads.incrementAndGet(), discarded::add);

    assertThat(discarded).containsExactly("value1");
    assertThat(lookup.value()).isEqualTo("value2");
    assertThat(cache.get("key")).isEqualTo("value2");
  }

  @Test
  void it_should_keep_one_value_when_a_load_on_a_forgotten_slot_races_a_load_on_the_new_slot() {
    var cache = forgettingOnceAfterTheSlotLookup();
    var discarded = new ConcurrentLinkedQueue<String>();
    var loads = new AtomicInteger();
    var secondLookup = new AtomicReference<GenerationGuardedCache.Lookup<String>>();
    var loader = new AtomicReference<Supplier<String>>();
    loader.set(() -> {
      var load = loads.incrementAndGet();
      if (load == 1) {
        // While the first load runs on the forgotten slot, a second one takes the new slot and stores its value.
        var second = new FutureTask<>(() -> cache.getOrLoad("key", loader.get(), discarded::add));
        new Thread(second).start();
        try {
          secondLookup.set(second.get(5, TimeUnit.SECONDS));
        } catch (Exception e) {
          throw new IllegalStateException(e);
        }
      }
      return "value" + load;
    });

    var firstLookup = cache.getOrLoad("key", loader.get(), discarded::add);

    assertThat(secondLookup.get().value()).isEqualTo("value2");
    assertThat(firstLookup.value()).isEqualTo("value2");
    assertThat(cache.get("key")).isEqualTo("value2");
    assertThat(discarded).containsExactly("value1");
  }

  private static GenerationGuardedCache<String, String> forgettingOnceAfterTheSlotLookup() {
    var forgetOnce = new AtomicBoolean(true);
    var cache = new AtomicReference<GenerationGuardedCache<String, String>>();
    cache.set(new GenerationGuardedCache<>(key -> {
      if (forgetOnce.getAndSet(false)) {
        cache.get().forget(key);
      }
    }));
    return cache.get();
  }

  private FutureTask<String> startLoad(String key, CountDownLatch loading, CountDownLatch release) {
    var load = new FutureTask<>(() -> underTest.getOrLoad(key, () -> {
      loading.countDown();
      try {
        assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return key;
    }, discarded -> {
    }).value());
    new Thread(load).start();
    return load;
  }
}
