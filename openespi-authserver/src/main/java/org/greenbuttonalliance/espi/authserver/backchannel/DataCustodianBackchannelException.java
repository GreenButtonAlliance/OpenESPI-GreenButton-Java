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
 * <p>#415, #429: a {@code 404} to {@code token-refreshed}, {@code token-issued} or {@code revoked} means the Data
 * Custodian no longer has the grant (it ended or was revoked there) only when its body is the DC's own
 * ({@code "error":"not_found"}); {@link #isGrantEnded()} is {@code true} only then, so a refresh can answer
 * {@code invalid_grant} instead of {@code server_error}. A bare {@code 404} from a proxy or a wrong path is a failure.</p>
 *
 * <p>#415: {@link #isNotApplied()} is {@code true} only when the Data Custodian certainly did not apply the call: it
 * answered a {@code 4xx} status, or the connection was never made, so nothing was sent. Every other failure (a read
 * timeout or a reset after the request was sent, a {@code 5xx}, which a proxy can answer after the DC committed, or a
 * success status the contract does not name) leaves the outcome unknown.</p>
 */
public class DataCustodianBackchannelException extends RuntimeException {

	private final boolean grantEnded;
	private final boolean notApplied;
	private final Integer status;

	public DataCustodianBackchannelException(String message) {
		this(message, false);
	}

	public DataCustodianBackchannelException(String message, Throwable cause) {
		this(message, cause, false);
	}

	/** @param notApplied whether the DC certainly did not apply the call (the connection was never made) */
	public DataCustodianBackchannelException(String message, Throwable cause, boolean notApplied) {
		super(message, cause);
		this.grantEnded = false;
		this.notApplied = notApplied;
		this.status = null;
	}

	/** @param grantEnded whether the DC answered that it no longer has the grant (a {@code 4xx}, so not applied) */
	public DataCustodianBackchannelException(String message, boolean grantEnded) {
		this(message, grantEnded, grantEnded);
	}

	/**
	 * @param grantEnded whether the DC answered that it no longer has the grant
	 * @param notApplied whether the DC certainly did not apply the call
	 */
	public DataCustodianBackchannelException(String message, boolean grantEnded, boolean notApplied) {
		this(message, grantEnded, notApplied, null);
	}

	/**
	 * @param grantEnded whether the DC answered that it no longer has the grant
	 * @param notApplied whether the DC certainly did not apply the call
	 * @param status     the HTTP status the DC answered, or {@code null} when it answered none (a transport failure)
	 */
	public DataCustodianBackchannelException(String message, boolean grantEnded, boolean notApplied, Integer status) {
		super(message);
		this.grantEnded = grantEnded;
		this.notApplied = notApplied;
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

	/** {@code true} only when the Data Custodian answered that it no longer has the grant (a {@code 404}). */
	public boolean isGrantEnded() {
		return grantEnded;
	}

	/**
	 * {@code true} only when the Data Custodian certainly did not apply the call: it answered a {@code 4xx}, or the
	 * connection was never made. {@code false} when the outcome is unknown.
	 */
	public boolean isNotApplied() {
		return notApplied;
	}
}
