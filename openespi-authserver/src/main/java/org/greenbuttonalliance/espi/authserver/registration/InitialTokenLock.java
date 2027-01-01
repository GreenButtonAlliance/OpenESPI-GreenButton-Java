/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.registration;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;

import java.sql.SQLException;
import java.util.Optional;

/**
 * Lets one registration at a time use an initial access token, across every AS instance (#251): a lock on the token's
 * stored authorization, held until the transaction ends. Spring's single-use registry covers one instance only.
 */
public class InitialTokenLock {

	/** {@code NOWAIT}: the holder may be waiting for the Data Custodian. */
	static final String LOCK_SQL = "SELECT id FROM oauth2_authorization WHERE id = ? FOR UPDATE NOWAIT";

	private static final int H2_LOCK_TIMEOUT = 50200;
	private static final int MYSQL_LOCK_NOWAIT = 3572;
	private static final String POSTGRESQL_LOCK_NOT_AVAILABLE = "55P03";

	private final OAuth2AuthorizationService authorizations;
	private final JdbcOperations jdbc;

	/** @param jdbc on the {@code DataSource} of {@code authorizations} */
	public InitialTokenLock(OAuth2AuthorizationService authorizations, JdbcOperations jdbc) {
		this.authorizations = authorizations;
		this.jdbc = jdbc;
	}

	/**
	 * The id of the token's stored authorization. To be read before the transaction: on MySQL a plain read there would
	 * fix what the transaction sees, and a token another instance spends meanwhile would still look active.
	 */
	public Optional<String> authorizationId(String tokenValue) {
		return Optional.ofNullable(authorizations.findByToken(tokenValue, OAuth2TokenType.ACCESS_TOKEN))
				.map(OAuth2Authorization::getId);
	}

	/**
	 * Locks the authorization; must be the first statement of the transaction.
	 *
	 * @return false when another transaction holds it
	 */
	public boolean tryLock(String authorizationId) {
		try {
			jdbc.queryForList(LOCK_SQL, String.class, authorizationId);
			return true;
		} catch (DataAccessException e) {
			if (isRefusedLock(e)) {
				return false;
			}
			throw e;
		}
	}

	/**
	 * By the vendor's own code: Spring translates these to different exceptions, or to none in particular. The direct
	 * cause, not the root one: H2's has a cause of its own, which is no {@code SQLException}.
	 */
	private static boolean isRefusedLock(DataAccessException e) {
		return e.getCause() instanceof SQLException sql
				&& (sql.getErrorCode() == H2_LOCK_TIMEOUT || sql.getErrorCode() == MYSQL_LOCK_NOWAIT
				|| POSTGRESQL_LOCK_NOT_AVAILABLE.equals(sql.getSQLState()));
	}
}
