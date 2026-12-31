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

/** Why the Authorization Server ended a customer grant (#429); {@link #code()} is what the outbox stores. */
public enum GrantRevocationReason {

	REFRESH_TOKEN_REVOKED("refresh_token_revoked"),
	ADMIN_TOKEN_REVOKED("admin_token_revoked"),
	CLIENT_TOKENS_REVOKED("client_tokens_revoked"),
	CLIENT_DELETED("client_deleted"),
	EXCHANGE_REFUSED("exchange_refused"),
	REFRESH_REFUSED("refresh_refused");

	private final String code;

	GrantRevocationReason(String code) {
		this.code = code;
	}

	public String code() {
		return code;
	}

	static GrantRevocationReason fromCode(String code) {
		for (GrantRevocationReason reason : values()) {
			if (reason.code.equals(code)) {
				return reason;
			}
		}
		throw new IllegalArgumentException("Unknown grant revocation reason code");
	}
}
