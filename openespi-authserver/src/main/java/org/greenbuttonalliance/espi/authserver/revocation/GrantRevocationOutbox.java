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
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.DatabaseMetaData;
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

	private static final String COLUMNS = "correlation_id, reason, created_at, attempts, failed_at, last_error";

	static final String INSERT_SQL = "INSERT INTO dc_grant_revocation"
			+ " (correlation_id, reason, created_at, attempts, next_attempt_at) VALUES (?, ?, ?, 0, ?)";
	// PostgreSQL aborts the whole transaction on a failed statement, so a duplicate must not raise there
	static final String INSERT_IGNORING_CONFLICT_SQL = INSERT_SQL + " ON CONFLICT (correlation_id) DO NOTHING";
	// one SQL string for H2 2.x, MySQL 8 and PostgreSQL 15+
	static final String CLAIM_DUE_SQL = "SELECT " + COLUMNS + " FROM dc_grant_revocation"
			+ " WHERE next_attempt_at <= ? ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED";
	static final String CLAIM_SQL = "SELECT " + COLUMNS + " FROM dc_grant_revocation"
			+ " WHERE correlation_id = ? AND next_attempt_at <= ? FOR UPDATE SKIP LOCKED";
	static final String DELETE_SQL = "DELETE FROM dc_grant_revocation WHERE correlation_id = ?";
	static final String RESCHEDULE_SQL = "UPDATE dc_grant_revocation SET attempts = ?, next_attempt_at = ?,"
			+ " last_error = ?, failed_at = ? WHERE correlation_id = ?";

	private static final RowMapper<PendingRevocation> MAPPER = (rs, rowNum) -> new PendingRevocation(
			rs.getString("correlation_id"),
			GrantRevocationReason.fromCode(rs.getString("reason")),
			instant(rs.getObject("created_at", LocalDateTime.class)),
			rs.getInt("attempts"),
			instant(rs.getObject("failed_at", LocalDateTime.class)),
			rs.getString("last_error"));

	private final JdbcTemplate jdbcTemplate;
	private final boolean postgres;

	public GrantRevocationOutbox(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
		try {
			this.postgres = "PostgreSQL".equals(JdbcUtils.extractDatabaseMetaData(jdbcTemplate.getDataSource(),
					DatabaseMetaData::getDatabaseProductName));
		}
		catch (MetaDataAccessException e) {
			throw new IllegalStateException("Cannot determine the database product", e);
		}
	}

	/**
	 * Queues a revocation, due at {@code now}, in the caller's transaction. A correlation id already queued keeps
	 * its row and its first reason.
	 *
	 * @return true if a row was written, false if one already existed
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean enqueue(String correlationId, GrantRevocationReason reason, Instant now) {
		if (postgres) {
			return jdbcTemplate.update(INSERT_IGNORING_CONFLICT_SQL, correlationId, reason.code(), utc(now), utc(now)) == 1;
		}
		try {
			jdbcTemplate.update(INSERT_SQL, correlationId, reason.code(), utc(now), utc(now));
			return true;
		}
		catch (DuplicateKeyException duplicate) {
			// MySQL and H2 keep the transaction usable after a failed statement
			return false;
		}
	}

	/** Locks and returns up to {@code limit} rows due at {@code now}, skipping rows another node holds. */
	@Transactional(propagation = Propagation.MANDATORY)
	public List<PendingRevocation> claimDue(Instant now, int limit) {
		return jdbcTemplate.query(CLAIM_DUE_SQL, MAPPER, utc(now), limit);
	}

	/**
	 * Locks and returns one row, or empty if it is gone, not yet due at {@code now} (another node leased it) or
	 * another node holds its lock.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<PendingRevocation> claim(String correlationId, Instant now) {
		return jdbcTemplate.query(CLAIM_SQL, MAPPER, correlationId, utc(now)).stream().findFirst();
	}

	/**
	 * Removes the row, in the caller's transaction. The sender calls it after its send, in a second short transaction:
	 * the claiming transaction has already committed by then, and the row's lease (a pushed-out {@code nextAttemptAt})
	 * keeps other nodes off it meanwhile.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void delete(String correlationId) {
		jdbcTemplate.update(DELETE_SQL, correlationId);
	}

	/**
	 * Writes the row's schedule, in the caller's transaction: the sender leases a claimed row with it (pushing
	 * {@code nextAttemptAt} out) in the claiming transaction, and records the attempt's outcome with it in a second
	 * short transaction after the send. A row with {@code failedAt} set is given up but kept, and is claimed again
	 * once its {@code nextAttemptAt} is due: the sender must push {@code nextAttemptAt} out (to the longest backoff)
	 * when it sets {@code failedAt}.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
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
