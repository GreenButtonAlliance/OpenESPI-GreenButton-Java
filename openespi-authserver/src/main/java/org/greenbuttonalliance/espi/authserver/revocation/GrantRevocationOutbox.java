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

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * The outbox of grant revocations owed to the Data Custodian (#429). A row is written in the transaction that ends
 * the grant, then sent after commit and retried from here. Timestamps are stored as UTC wall-clock values and bound
 * as {@link LocalDateTime}, so the JVM and the database session time zones never shift them.
 */
@Repository
public class GrantRevocationOutbox {

	private static final String COLUMNS = "correlation_id, reason, created_at, attempts, failed_at";

	static final String EXISTS_SQL = "SELECT COUNT(*) FROM dc_grant_revocation WHERE correlation_id = ?";
	static final String INSERT_SQL = "INSERT INTO dc_grant_revocation"
			+ " (correlation_id, reason, created_at, attempts, next_attempt_at) VALUES (?, ?, ?, 0, ?)";
	// one SQL string for H2 2.x, MySQL 8 and PostgreSQL 15+
	static final String CLAIM_DUE_SQL = "SELECT " + COLUMNS + " FROM dc_grant_revocation"
			+ " WHERE next_attempt_at <= ? AND failed_at IS NULL ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED";
	static final String CLAIM_SQL = "SELECT " + COLUMNS + " FROM dc_grant_revocation"
			+ " WHERE correlation_id = ? FOR UPDATE SKIP LOCKED";
	static final String DELETE_SQL = "DELETE FROM dc_grant_revocation WHERE correlation_id = ?";
	static final String RESCHEDULE_SQL = "UPDATE dc_grant_revocation SET attempts = ?, next_attempt_at = ?,"
			+ " last_error = ?, failed_at = ? WHERE correlation_id = ?";

	private static final RowMapper<PendingRevocation> MAPPER = (rs, rowNum) -> new PendingRevocation(
			rs.getString("correlation_id"),
			GrantRevocationReason.fromCode(rs.getString("reason")),
			instant(rs.getObject("created_at", LocalDateTime.class)),
			rs.getInt("attempts"),
			instant(rs.getObject("failed_at", LocalDateTime.class)));

	private final JdbcTemplate jdbcTemplate;

	public GrantRevocationOutbox(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	/**
	 * Queues a revocation, due at {@code now}, in the caller's transaction. A correlation id already queued keeps
	 * its row and its first reason.
	 *
	 * @return true if a row was written, false if one already existed
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean enqueue(String correlationId, GrantRevocationReason reason, Instant now) {
		// checked first: on PostgreSQL a failed INSERT would abort the caller's whole transaction
		if (jdbcTemplate.queryForObject(EXISTS_SQL, Integer.class, correlationId) > 0) {
			return false;
		}
		try {
			jdbcTemplate.update(INSERT_SQL, correlationId, reason.code(), utc(now), utc(now));
			return true;
		}
		catch (DuplicateKeyException concurrent) {
			return false;
		}
	}

	/** Locks and returns up to {@code limit} unfailed rows due at {@code now}, skipping rows another node holds. */
	@Transactional(propagation = Propagation.MANDATORY)
	public List<PendingRevocation> claimDue(Instant now, int limit) {
		return jdbcTemplate.query(CLAIM_DUE_SQL, MAPPER, utc(now), limit);
	}

	/** Locks and returns one row, or empty if it is gone or another node holds it. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<PendingRevocation> claim(String correlationId) {
		return jdbcTemplate.query(CLAIM_SQL, MAPPER, correlationId).stream().findFirst();
	}

	public void delete(String correlationId) {
		jdbcTemplate.update(DELETE_SQL, correlationId);
	}

	/** Records an attempt's outcome; {@code failedAt} non-null stops further retries. */
	public void reschedule(String correlationId, int attempts, Instant nextAttemptAt, String lastError,
			Instant failedAt) {
		jdbcTemplate.update(RESCHEDULE_SQL, attempts, utc(nextAttemptAt), lastError, failedAt == null ? null : utc(failedAt),
				correlationId);
	}

	private static LocalDateTime utc(Instant instant) {
		return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	private static Instant instant(LocalDateTime value) {
		return value == null ? null : value.toInstant(ZoneOffset.UTC);
	}
}
