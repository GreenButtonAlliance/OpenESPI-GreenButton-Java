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
 * the underlying cause, including the DC's response body: it is logged at DEBUG only and never put in an OAuth2
 * error description.</p>
 *
 * <p>#415, #429: a {@code 404} to {@code token-refreshed}, {@code token-issued} or {@code revoked} means the Data
 * Custodian no longer has the grant (it ended or was revoked there) only when its body is the DC's own
 * ({@code "error":"not_found"}); {@link #isGrantEnded()} is {@code true} only then, so a refresh can answer
 * {@code invalid_grant} instead of {@code server_error}. A bare {@code 404} from a proxy or a wrong path is a failure.</p>
 */
public class DataCustodianBackchannelException extends RuntimeException {

	private final boolean grantEnded;
	private final Integer status;

	public DataCustodianBackchannelException(String message) {
		this(message, false);
	}

	/** A failure with no answer from the DC (transport): no status. */
	public DataCustodianBackchannelException(String message, Throwable cause) {
		super(message, cause);
		this.grantEnded = false;
		this.status = null;
	}

	/** @param grantEnded whether the DC answered that it no longer has the grant */
	public DataCustodianBackchannelException(String message, boolean grantEnded) {
		this(message, grantEnded, null);
	}

	/**
	 * @param grantEnded whether the DC answered that it no longer has the grant
	 * @param status     the HTTP status the DC answered, or {@code null} when it answered none (a transport failure)
	 */
	public DataCustodianBackchannelException(String message, boolean grantEnded, Integer status) {
		super(message);
		this.grantEnded = grantEnded;
		this.status = status;
	}

	/** The HTTP status the Data Custodian answered, or {@code null} for a failure with no answer (transport). */
	public Integer status() {
		return status;
	}

	/**
	 * A short, body-free code for the failure: {@code HTTP <status>} for an error status, {@code unexpected <status>}
	 * for a {@code 2xx} other than {@code 204}, and {@code transport} when no status was received.
	 */
	public String failureCode() {
		if (status == null) {
			return "transport";
		}
		return (status >= 200 && status < 300) ? "unexpected " + status : "HTTP " + status;
	}

	/** {@code true} only when the Data Custodian answered that it no longer has the grant (its own {@code 404}). */
	public boolean isGrantEnded() {
		return grantEnded;
	}
}
