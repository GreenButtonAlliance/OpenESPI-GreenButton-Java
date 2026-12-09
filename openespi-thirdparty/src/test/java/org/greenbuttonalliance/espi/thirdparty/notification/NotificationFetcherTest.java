/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.thirdparty.notification;

import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionFetchService;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionFetchService.FetchOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link NotificationFetcher}: what an unauthenticated notification can make the Third Party fetch (GHSA-4jh5-c6xr-c68p). */
@DisplayName("NotificationFetcher: bounded, deduplicated, at most once per interval (GHSA-4jh5-c6xr-c68p)")
class NotificationFetcherTest {

	private static final UUID AUTH = UUID.fromString("6f1d0a52-3b7e-5c49-9a2d-4e8f7b1c0d63");
	private static final UUID FETCH_ID = UUID.fromString("a1b2c3d4-e5f6-5718-8a9b-0c1d2e3f4a5b");
	private static final NotificationTarget.CustomerSubscription SUBSCRIPTION = new NotificationTarget.CustomerSubscription(
			"https://dc.example/DataCustodian/espi/1_1/resource/Batch/Subscription/1d6e5f37-8a9b-5c0d-9e1f-2a3b4c5d6e7f",
			AUTH, "notified-customer");

	private final SubscriptionFetchService fetchService = mock(SubscriptionFetchService.class);
	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
	private final HeldExecutor executor = new HeldExecutor();
	private final NotificationFetcher fetcher = new NotificationFetcher(fetchService, Duration.ofMinutes(15), clock, executor);

	@BeforeEach
	void setUp() {
		when(fetchService.fetchIfIdle(any(), any())).thenReturn(Optional.of(new FetchOutcome.Saved(FETCH_ID)));
	}

	@Test
	@DisplayName("an Authorization is fetched at most once per interval, whatever the outcome")
	void atMostOncePerInterval() {
		when(fetchService.fetchIfIdle(any(), any())).thenReturn(Optional.of(new FetchOutcome.Unreachable("down")));

		assertThat(fetcher.submit(SUBSCRIPTION)).isTrue();
		executor.runAll();
		clock.advance(Duration.ofMinutes(14));
		assertThat(fetcher.submit(SUBSCRIPTION)).isTrue();
		executor.runAll();
		verify(fetchService, times(1)).fetchIfIdle(AUTH, "notified-customer");

		clock.advance(Duration.ofMinutes(1));
		fetcher.submit(SUBSCRIPTION);
		executor.runAll();
		verify(fetchService, times(2)).fetchIfIdle(AUTH, "notified-customer");
	}

	@Test
	@DisplayName("an Authorization waiting in the queue is not queued again")
	void notQueuedTwice() {
		assertThat(fetcher.submit(SUBSCRIPTION)).isTrue();
		assertThat(fetcher.submit(SUBSCRIPTION)).isFalse();
		assertThat(executor.held).hasSize(1);

		executor.runAll();
		verify(fetchService, times(1)).fetchIfIdle(AUTH, "notified-customer");
	}

	@Test
	@DisplayName("a full queue drops the fetch, and the Authorization can be queued again later")
	void fullQueue() {
		executor.rejecting = true;
		assertThat(fetcher.submit(SUBSCRIPTION)).isFalse();

		executor.rejecting = false;
		assertThat(fetcher.submit(SUBSCRIPTION)).isTrue();
		executor.runAll();
		verify(fetchService, times(1)).fetchIfIdle(AUTH, "notified-customer");
	}

	@Test
	@DisplayName("a fetch that throws stops nothing")
	void aThrowingFetch() {
		when(fetchService.fetchIfIdle(any(), any())).thenThrow(new IllegalStateException("boom"));

		fetcher.submit(SUBSCRIPTION);
		assertThatNoException().isThrownBy(executor::runAll);
	}

	@Test
	@DisplayName("nothing is fetched until the queued task runs: the notification is answered first")
	void nothingBeforeTheTaskRuns() {
		fetcher.submit(SUBSCRIPTION);

		verify(fetchService, never()).fetchIfIdle(any(), any());
	}

	/** Holds submitted tasks until {@link #runAll()}; rejects them when {@link #rejecting}. */
	private static final class HeldExecutor extends AbstractExecutorService {
		final List<Runnable> held = new ArrayList<>();
		boolean rejecting;

		@Override
		public void execute(Runnable command) {
			if (rejecting) {
				throw new RejectedExecutionException("full");
			}
			held.add(command);
		}

		void runAll() {
			List<Runnable> tasks = new ArrayList<>(held);
			held.clear();
			tasks.forEach(Runnable::run);
		}

		@Override
		public void shutdown() {
		}

		@Override
		public List<Runnable> shutdownNow() {
			return List.of();
		}

		@Override
		public boolean isShutdown() {
			return false;
		}

		@Override
		public boolean isTerminated() {
			return false;
		}

		@Override
		public boolean awaitTermination(long timeout, TimeUnit unit) {
			return true;
		}
	}

	private static final class MutableClock extends Clock {
		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}
	}
}
