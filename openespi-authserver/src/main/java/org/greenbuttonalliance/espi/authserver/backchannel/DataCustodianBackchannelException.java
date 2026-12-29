/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.backchannel;

/**
 * Thrown by {@link DataCustodianBackchannelClient} on any failure to reach DC or interpret its
 * response &mdash; network errors, timeouts, 4xx/5xx HTTP responses, and JSON parsing failures all
 * surface as this single type.
 *
 * <p>Callers at token-mint time should translate this into an OAuth2 {@code server_error} so the
 * TP receives a standard error response and no token is issued. The exception message captures
 * the underlying cause for AS-side logging.</p>
 *
 * <p>#415: a {@code 404} to {@code token-refreshed} means the Data Custodian no longer has the grant (it ended or
 * was revoked there); {@link #isGrantEnded()} is {@code true} only then, so a refresh can answer
 * {@code invalid_grant} instead of {@code server_error}.</p>
 */
public class DataCustodianBackchannelException extends RuntimeException {

	private final boolean grantEnded;

	public DataCustodianBackchannelException(String message) {
		this(message, false);
	}

	public DataCustodianBackchannelException(String message, Throwable cause) {
		super(message, cause);
		this.grantEnded = false;
	}

	/** @param grantEnded whether the DC answered that it no longer has the grant */
	public DataCustodianBackchannelException(String message, boolean grantEnded) {
		super(message);
		this.grantEnded = grantEnded;
	}

	/** {@code true} only when the Data Custodian answered that it no longer has the grant (a {@code 404}). */
	public boolean isGrantEnded() {
		return grantEnded;
	}
}
