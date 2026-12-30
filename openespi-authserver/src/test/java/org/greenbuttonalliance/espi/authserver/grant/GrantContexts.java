/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.grant;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Test {@link GrantContext}s. */
public final class GrantContexts {

	public static final String REDIRECT_URI = "https://tp.example/cb";
	public static final String STATE = "tp-state";
	public static final GrantContext.Replay REPLAY = new GrantContext.Replay(REDIRECT_URI, STATE, null, null);

	private GrantContexts() {
	}

	/** The DC's handoff principal: a RetailCustomer's lowercase UUID v5 id (#368). */
	public static final String CUSTOMER = "89b48a80-4453-5af4-beec-f80e151886f9";

	/** A live context of {@link #CUSTOMER} for client {@code tp} (registered id {@code reg-tp}). */
	public static GrantContext of(String correlationId, String approvedScope, List<UUID> usagePoints) {
		return of(correlationId, "tp", "reg-tp", CUSTOMER, approvedScope, usagePoints, Instant.now().plusSeconds(300));
	}

	public static GrantContext of(String correlationId, String clientId, String registeredClientId, String principal,
								  String approvedScope, List<UUID> usagePoints, Instant expiresAt) {
		return new GrantContext(correlationId, clientId, registeredClientId, principal, REPLAY,
				principal, approvedScope, usagePoints, "P1Y", Instant.now(), expiresAt);
	}
}
