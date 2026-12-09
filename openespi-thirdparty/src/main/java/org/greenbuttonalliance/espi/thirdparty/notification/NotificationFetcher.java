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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fetches the customer Subscriptions a Data Custodian notified, after the notification has been answered
 * (GHSA-4jh5-c6xr-c68p). The notification is unauthenticated, so what it can make the Third Party do is bounded:
 * <ul>
 *   <li>a fixed number of threads ({@code espi.thirdparty.notification.fetch-threads}) and a bounded queue
 *       ({@code espi.thirdparty.notification.queue-capacity}); a notification that finds the queue full is not
 *       fetched;</li>
 *   <li>an Authorization already waiting in the queue is not queued again;</li>
 *   <li>an Authorization is fetched at most once per {@code espi.thirdparty.notification.min-interval} for
 *       notifications (default 15 minutes), counted from the start of the last attempt, whatever its outcome;</li>
 *   <li>a fetch of the same Authorization already running (the customer's own, or another) is not waited for
 *       ({@link SubscriptionFetchService#fetchIfIdle}).</li>
 * </ul>
 * The answer to the notification never depends on any of this, so its timing says nothing about what is stored.
 */
@Component
public class NotificationFetcher implements DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(NotificationFetcher.class);

	private final SubscriptionFetchService fetchService;
	private final Duration minInterval;
	private final Clock clock;
	private final ExecutorService executor;
	private final Set<UUID> queued = ConcurrentHashMap.newKeySet();
	private final ConcurrentMap<UUID, Instant> lastAttempt = new ConcurrentHashMap<>();

	@Autowired
	public NotificationFetcher(SubscriptionFetchService fetchService,
							   @Value("${espi.thirdparty.notification.min-interval:15m}") Duration minInterval,
							   @Value("${espi.thirdparty.notification.fetch-threads:2}") int threads,
							   @Value("${espi.thirdparty.notification.queue-capacity:10000}") int queueCapacity) {
		this(fetchService, minInterval, Clock.systemUTC(), executor(threads, queueCapacity));
	}

	NotificationFetcher(SubscriptionFetchService fetchService, Duration minInterval, Clock clock, ExecutorService executor) {
		if (minInterval.isNegative()) {
			throw new IllegalArgumentException("espi.thirdparty.notification.min-interval must not be negative: " + minInterval);
		}
		this.fetchService = fetchService;
		this.minInterval = minInterval;
		this.clock = clock;
		this.executor = executor;
	}

	private static ExecutorService executor(int threads, int queueCapacity) {
		if (threads < 1 || queueCapacity < 1) {
			throw new IllegalArgumentException("espi.thirdparty.notification.fetch-threads and queue-capacity must be at least 1");
		}
		AtomicInteger number = new AtomicInteger();
		return new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(queueCapacity),
				task -> {
					Thread thread = new Thread(task, "notification-fetch-" + number.incrementAndGet());
					thread.setDaemon(true);
					return thread;
				});
	}

	/** Queues the fetch; false when it is already queued or the queue is full. */
	public boolean submit(NotificationTarget.CustomerSubscription subscription) {
		UUID id = subscription.authorizationId();
		if (!queued.add(id)) {
			return false;
		}
		try {
			executor.execute(() -> run(subscription));
			return true;
		} catch (RejectedExecutionException e) {
			queued.remove(id);
			log.warn("Notification: the fetch queue is full; authorization {} is not fetched", id);
			return false;
		}
	}

	private void run(NotificationTarget.CustomerSubscription subscription) {
		UUID id = subscription.authorizationId();
		queued.remove(id);
		if (!due(id)) {
			log.info("Notification: authorization {} was fetched less than {} ago; not fetched again", id, minInterval);
			return;
		}
		try {
			Optional<FetchOutcome> outcome = fetchService.fetchIfIdle(id, subscription.username());
			log.info("Notification: the fetch for authorization {} ended {}", id,
					outcome.map(o -> o.getClass().getSimpleName()).orElse("skipped (a fetch was running)"));
		} catch (RuntimeException e) {
			// the class only: a message could carry a URI or a token response
			log.warn("Notification: the fetch for authorization {} failed ({})", id, e.getClass().getSimpleName());
		}
	}

	/** True, and the attempt recorded, when the last attempt is at least the minimum interval ago. */
	private boolean due(UUID id) {
		Instant now = clock.instant();
		boolean[] due = {false};
		lastAttempt.compute(id, (key, last) -> {
			if (last == null || !now.isBefore(last.plus(minInterval))) {
				due[0] = true;
				return now;
			}
			return last;
		});
		return due[0];
	}

	@Override
	public void destroy() {
		executor.shutdownNow();
	}
}
