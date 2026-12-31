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
 *
 * <p><b>One row per grant, with a generation (PR #435 round 3, option A, owner ruling).</b> A grant's revocation
 * queued again while its row exists re-arms that row: {@code generation + 1}, due now. The sender's outcome writes
 * ({@link #delete}, {@link #reschedule}) apply only at the generation it leased, so a send that started before the
 * re-queue (for example one the DC answered with its 404 before it had saved the grant) cannot end or push out the
 * newer revocation. This replaces the earlier rule that the first delivery covers every later one; the DC-404 time
 * window it once used is superseded (§5b of the design) and must not be reinstated.</p>
 */
@Repository
public class GrantRevocationOutbox {

	private static final String COLUMNS = "correlation_id, reason, created_at, attempts, failed_at, last_error,"
			+ " generation";

	static final String INSERT_SQL = "INSERT INTO dc_grant_revocation"
			+ " (correlation_id, reason, created_at, attempts, next_attempt_at, generation) VALUES (?, ?, ?, 0, ?, 0)";
	// PostgreSQL aborts the whole transaction on a failed statement, so a duplicate must not raise there; the
	// RETURNING generation is 0 for a new row
	static final String UPSERT_POSTGRES_SQL = INSERT_SQL + " ON CONFLICT (correlation_id) DO UPDATE SET"
			+ " generation = dc_grant_revocation.generation + 1, next_attempt_at = EXCLUDED.next_attempt_at"
			+ " RETURNING generation";
	// one statement taking the row's exclusive lock at once (an insert, catch and update would first take a shared
	// lock on the duplicate, and two concurrent re-queues could deadlock); 1 row affected = inserted, 2 = updated
	static final String UPSERT_MYSQL_SQL = INSERT_SQL
			+ " ON DUPLICATE KEY UPDATE generation = generation + 1, next_attempt_at = ?";
	// H2 (local profile and tests): insert, and on a duplicate key re-arm
	static final String REARM_SQL = "UPDATE dc_grant_revocation SET generation = generation + 1, next_attempt_at = ?"
			+ " WHERE correlation_id = ?";
	// one SQL string for H2 2.x, MySQL 8 and PostgreSQL 15+
	static final String CLAIM_DUE_SQL = "SELECT " + COLUMNS + " FROM dc_grant_revocation"
			+ " WHERE next_attempt_at <= ? ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED";
	static final String CLAIM_SQL = "SELECT " + COLUMNS + " FROM dc_grant_revocation"
			+ " WHERE correlation_id = ? AND next_attempt_at <= ? FOR UPDATE SKIP LOCKED";
	static final String DELETE_SQL = "DELETE FROM dc_grant_revocation WHERE correlation_id = ? AND generation = ?";
	static final String RESCHEDULE_SQL = "UPDATE dc_grant_revocation SET attempts = ?, next_attempt_at = ?,"
			+ " last_error = ?, failed_at = ? WHERE correlation_id = ? AND generation = ?";

	private static final RowMapper<PendingRevocation> MAPPER = (rs, rowNum) -> new PendingRevocation(
			rs.getString("correlation_id"),
			GrantRevocationReason.fromCode(rs.getString("reason")),
			instant(rs.getObject("created_at", LocalDateTime.class)),
			rs.getInt("attempts"),
			instant(rs.getObject("failed_at", LocalDateTime.class)),
			rs.getString("last_error"),
			rs.getLong("generation"));

	private enum Vendor { POSTGRESQL, MYSQL, OTHER }

	private final JdbcTemplate jdbcTemplate;
	private final Vendor vendor;

	public GrantRevocationOutbox(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
		try {
			String product = JdbcUtils.extractDatabaseMetaData(jdbcTemplate.getDataSource(),
					DatabaseMetaData::getDatabaseProductName);
			this.vendor = switch (product) {
				case "PostgreSQL" -> Vendor.POSTGRESQL;
				case "MySQL" -> Vendor.MYSQL;
				default -> Vendor.OTHER;
			};
		}
		catch (MetaDataAccessException e) {
			throw new IllegalStateException("Cannot determine the database product", e);
		}
	}

	/**
	 * Queues a revocation, due at {@code now}, in the caller's transaction. A correlation id already queued keeps
	 * its row, its first reason, its {@code createdAt} (the give-up age still runs from the first revocation), its
	 * attempts, last error and failed-at, and is re-armed: {@code generation + 1} and due at {@code now}, so it is
	 * sent again even if it was leased or given up. Owner ruling, PR #435 round 3 (option A): without the re-arm, a
	 * send in flight that the DC answered with its 404 before it had saved the grant deleted the row, and the
	 * re-queued revocation was lost.
	 *
	 * @return true if a new row was written, false if an existing row was re-armed
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean enqueue(String correlationId, GrantRevocationReason reason, Instant now) {
		LocalDateTime at = utc(now);
		switch (vendor) {
			case POSTGRESQL -> {
				Long generation = jdbcTemplate.queryForObject(UPSERT_POSTGRES_SQL, Long.class, correlationId,
						reason.code(), at, at);
				return generation != null && generation == 0L;
			}
			case MYSQL -> {
				return jdbcTemplate.update(UPSERT_MYSQL_SQL, correlationId, reason.code(), at, at, at) == 1;
			}
			default -> {
				try {
					jdbcTemplate.update(INSERT_SQL, correlationId, reason.code(), at, at);
					return true;
				}
				catch (DuplicateKeyException duplicate) {
					// H2 keeps the transaction usable after a failed statement
					if (jdbcTemplate.update(REARM_SQL, at, correlationId) == 1) {
						return false;
					}
					// the row was deleted in between: queue it afresh
					jdbcTemplate.update(INSERT_SQL, correlationId, reason.code(), at, at);
					return true;
				}
			}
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
	 * Removes the row at {@code generation}, in the caller's transaction. The sender calls it after its send, in a
	 * second short transaction: the claiming transaction has already committed by then, and the row's lease (a
	 * pushed-out {@code nextAttemptAt}) keeps other nodes off it meanwhile. A row re-armed since the lease (a newer
	 * generation, PR #435 round 3 option A) is left as the re-queue left it, due now.
	 *
	 * @return true if the row was removed, false if it is gone or was re-armed since
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean delete(String correlationId, long generation) {
		return jdbcTemplate.update(DELETE_SQL, correlationId, generation) == 1;
	}

	/**
	 * Writes the row's schedule at {@code generation}, in the caller's transaction: the sender leases a claimed row
	 * with it (pushing {@code nextAttemptAt} out) in the claiming transaction, and records the attempt's outcome with
	 * it in a second short transaction after the send. A row with {@code failedAt} set is given up but kept, and is
	 * claimed again once its {@code nextAttemptAt} is due: the sender must push {@code nextAttemptAt} out (to the
	 * longest backoff) when it sets {@code failedAt}. A row re-armed since the lease (a newer generation, PR #435
	 * round 3 option A) is not touched, so an older send's backoff never pushes out a newer revocation.
	 *
	 * @return true if the row was written, false if it is gone or was re-armed since
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean reschedule(String correlationId, long generation, int attempts, Instant nextAttemptAt,
			String lastError, Instant failedAt) {
		return jdbcTemplate.update(RESCHEDULE_SQL, attempts, utc(nextAttemptAt), lastError,
				failedAt == null ? null : utc(failedAt), correlationId, generation) == 1;
	}

	private static LocalDateTime utc(Instant instant) {
		return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	private static Instant instant(LocalDateTime value) {
		return value == null ? null : value.toInstant(ZoneOffset.UTC);
	}
}
