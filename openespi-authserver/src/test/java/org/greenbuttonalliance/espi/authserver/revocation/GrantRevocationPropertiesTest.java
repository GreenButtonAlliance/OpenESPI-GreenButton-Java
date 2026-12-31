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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("GrantRevocationProperties")
class GrantRevocationPropertiesTest {

	private static final String PREFIX = "espi.authserver.grant-revocation";

	@Test
	@DisplayName("binds the documented defaults when nothing is configured")
	void bindsDefaults() {
		assertThat(bind(Map.of()))
				.extracting(GrantRevocationProperties::enabled, GrantRevocationProperties::interval,
						GrantRevocationProperties::initialDelay, GrantRevocationProperties::batchSize,
						GrantRevocationProperties::backoffInitial, GrantRevocationProperties::backoffMax,
						GrantRevocationProperties::giveUpAfter)
				.containsExactly(true, Duration.ofSeconds(5), Duration.ofSeconds(10), 20, Duration.ofSeconds(5),
						Duration.ofMinutes(5), Duration.ofDays(1));
	}

	@Test
	@DisplayName("binds kebab-case overrides")
	void bindsOverrides() {
		assertThat(bind(Map.of(PREFIX + ".enabled", "false", PREFIX + ".batch-size", "1",
				PREFIX + ".backoff-initial", "1s", PREFIX + ".backoff-max", "10m", PREFIX + ".give-up-after", "2d")))
				.extracting(GrantRevocationProperties::enabled, GrantRevocationProperties::batchSize,
						GrantRevocationProperties::backoffInitial, GrantRevocationProperties::backoffMax,
						GrantRevocationProperties::giveUpAfter)
				.containsExactly(false, 1, Duration.ofSeconds(1), Duration.ofMinutes(10), Duration.ofDays(2));
	}

	@Test
	@DisplayName("rejects a non-positive batch size or duration, and a backoff-max below backoff-initial")
	void rejectsInvalidValues() {
		Map.of("batch-size", "0", "interval", "0s", "backoff-initial", "0s", "backoff-max", "1s",
						"give-up-after", "-1d", "initial-delay", "-1s")
				.forEach((name, value) -> assertThatThrownBy(() -> bind(Map.of(PREFIX + "." + name, value)))
						.isInstanceOf(BindException.class)
						.rootCause()
						.isInstanceOf(IllegalArgumentException.class)
						.hasMessageContaining(PREFIX + "." + name));
	}

	private static GrantRevocationProperties bind(Map<String, String> properties) {
		return new Binder(new MapConfigurationPropertySource(properties))
				.bindOrCreate(PREFIX, Bindable.of(GrantRevocationProperties.class));
	}
}
