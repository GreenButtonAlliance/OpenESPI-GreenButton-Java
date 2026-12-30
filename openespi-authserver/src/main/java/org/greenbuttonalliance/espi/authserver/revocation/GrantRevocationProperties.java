/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.revocation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Settings for sending grant revocations to the Data Custodian and retrying them from the outbox (#429).
 *
 * <p>Bound from {@code espi.authserver.grant-revocation.*}; invalid values fail startup.</p>
 *
 * @param enabled        whether the retry job is registered (default {@code true}); the after-commit send is always on
 * @param interval       delay between the end of one retry run and the start of the next (default {@code 5s})
 * @param initialDelay   delay after startup before the first run (default {@code 10s})
 * @param batchSize      rows claimed per run (default {@code 20})
 * @param backoffInitial delay before the second attempt; doubles per failure (default {@code 5s})
 * @param backoffMax     longest delay between attempts (default {@code 5m})
 * @param giveUpAfter    age at which a row is marked failed and ERROR is logged once; the row is still retried at
 *                       {@code backoffMax} (default {@code 1d})
 */
@ConfigurationProperties(prefix = "espi.authserver.grant-revocation")
public record GrantRevocationProperties(
		@DefaultValue("true") boolean enabled,
		@DefaultValue("5s") Duration interval,
		@DefaultValue("10s") Duration initialDelay,
		@DefaultValue("20") int batchSize,
		@DefaultValue("5s") Duration backoffInitial,
		@DefaultValue("5m") Duration backoffMax,
		@DefaultValue("1d") Duration giveUpAfter) {

	private static final String PREFIX = "espi.authserver.grant-revocation.";

	public GrantRevocationProperties {
		requirePositive("interval", interval);
		requireNonNegative("initial-delay", initialDelay);
		requirePositive("backoff-initial", backoffInitial);
		requirePositive("backoff-max", backoffMax);
		requireNonNegative("give-up-after", giveUpAfter);
		if (backoffMax.compareTo(backoffInitial) < 0) {
			throw new IllegalArgumentException(PREFIX + "backoff-max must not be shorter than backoff-initial, but was "
					+ backoffMax + " against " + backoffInitial);
		}
		if (batchSize <= 0) {
			throw new IllegalArgumentException(PREFIX + "batch-size must be greater than 0, but was " + batchSize);
		}
	}

	private static void requireNonNegative(String name, Duration value) {
		if (value == null || value.isNegative()) {
			throw new IllegalArgumentException(PREFIX + name + " must be a non-negative duration, but was " + value);
		}
	}

	private static void requirePositive(String name, Duration value) {
		if (value == null || value.isNegative() || value.isZero()) {
			throw new IllegalArgumentException(PREFIX + name + " must be a positive duration, but was " + value);
		}
	}
}
