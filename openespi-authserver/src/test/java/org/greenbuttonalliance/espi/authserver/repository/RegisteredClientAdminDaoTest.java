/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.repository;

import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * #344 review (round 5): the delete locks the client row, deletes its authorizations explicitly for the count,
 * then the client; a client already gone runs nothing else. #351: the SQL the admin client API writes.
 */
@DisplayName("RegisteredClientAdminDao (#344, #351)")
class RegisteredClientAdminDaoTest {

	private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

	private final GrantRevocations revocations = mock(GrantRevocations.class);

	private final RegisteredClientAdminDao dao = new RegisteredClientAdminDao(jdbcTemplate,
			EnumParameters.forDatabase("H2"), revocations);

	@Test
	@DisplayName("a client already deleted runs no DELETE and reports nothing deleted")
	void aClientAlreadyGoneDeletesNothing() {
		when(jdbcTemplate.queryForList(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL, String.class, "gone"))
				.thenReturn(List.of());

		assertThat(dao.deleteByClientId("gone")).isEqualTo(new RegisteredClientAdminDao.Deleted(0, 0));
		verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
	}

	@Test
	@DisplayName("#344 review: the client is locked by client_id, as an update locks it, then its authorizations"
			+ " and the client are deleted by its id")
	void locksThenDeletesAuthorizationsThenTheClient() {
		when(jdbcTemplate.queryForList(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL, String.class, "tp"))
				.thenReturn(List.of("id-1"));
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL, "id-1")).thenReturn(3);
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_BY_ID_SQL, "id-1")).thenReturn(1);

		assertThat(dao.deleteByClientId("tp")).isEqualTo(new RegisteredClientAdminDao.Deleted(1, 3));
		var order = inOrder(jdbcTemplate);
		order.verify(jdbcTemplate).queryForList(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL, String.class, "tp");
		order.verify(jdbcTemplate).update(eq(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL), eq("id-1"));
		order.verify(jdbcTemplate).update(eq(RegisteredClientAdminDao.DELETE_BY_ID_SQL), eq("id-1"));
	}

	@Test
	@DisplayName("#351: on PostgreSQL every enum column the API writes or filters is cast to its type")
	void postgreSqlEnumColumnsAreCast() {
		RegisteredClientAdminDao postgres = new RegisteredClientAdminDao(jdbcTemplate,
				EnumParameters.forDatabase("PostgreSQL"), revocations);

		postgres.insertApplicationInfo(new RegisteredClientAdminDao.ApplicationInfo("tp", "TP", null, "client_secret_basic",
				"WEB", "internal", "self_certified", null, null));
		postgres.setCreated("tp", new RegisteredClientAdminDao.Compliance("standard", 100, 5), "system");
		postgres.updateCompliance("tp", new RegisteredClientAdminDao.Compliance("high", null, null), "admin-1");
		postgres.updateStatus("tp", "suspended", "admin-1", null);

		ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
		verify(jdbcTemplate, times(4)).update(sql.capture(), any(Object[].class));
		assertThat(sql.getAllValues()).satisfiesExactly(
				insert -> assertThat(insert).contains("CAST(? AS security_classification_type)",
						"CAST(? AS certification_status_type)"),
				created -> assertThat(created).contains("security_level = CAST(? AS security_level_type)",
						"client_status = CAST(? AS client_status_type)"),
				updated -> assertThat(updated)
						.isEqualTo("UPDATE oauth2_registered_client SET security_level = CAST(? AS security_level_type),"
								+ " updated_by = ? WHERE client_id = ?"),
				status -> assertThat(status).contains("client_status = CAST(? AS client_status_type)"));
	}

	@Test
	@DisplayName("#351: elsewhere the enum columns take the text as it is, and only columns every database has are written")
	void otherDatabasesWriteText() {
		dao.insertApplicationInfo(new RegisteredClientAdminDao.ApplicationInfo("tp", "TP", "About TP", "none", "WEB",
				"internal", "self_certified", "utility", "CA"));

		verify(jdbcTemplate).update("INSERT INTO espi_application_info (client_id, client_name,"
						+ " third_party_application_description, token_endpoint_auth_method, third_party_application_type,"
						+ " espi_version, security_classification, certification_status, business_category, service_territory)"
						+ " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
				"tp", "TP", "About TP", "none", "WEB", "4.0", "internal", "self_certified", "utility", "CA");
	}

	@Test
	@DisplayName("#344 review: the lock is taken by client_id with FOR UPDATE, and gives the client's id")
	void locksByClientId() {
		when(jdbcTemplate.queryForList(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL, String.class, "tp"))
				.thenReturn(List.of("id-tp"));

		assertThat(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL)
				.isEqualTo("SELECT id FROM oauth2_registered_client WHERE client_id = ? FOR UPDATE");
		assertThat(List.of(dao.lockByClientId("tp"), dao.lockByClientId("gone")))
				.containsExactly(java.util.Optional.of("id-tp"), java.util.Optional.empty());
	}

	@Test
	@DisplayName("#349: the client's authorizations are deleted by its id, and the count returned")
	void deletesTheClientsAuthorizations() {
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL, "id-1")).thenReturn(2);

		assertThat(dao.deleteAuthorizations("id-1")).isEqualTo(2);
	}

	@Test
	@DisplayName("#251: the client's other registration access tokens are found by a plain read, and deleted one by one")
	void deletesOtherRegistrationTokensById() {
		when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq("id-1"), eq("client_credentials"),
				eq("FB=36_40"), eq("a-3"))).thenReturn(List.of("a-1", "a-2"));
		when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

		assertThat(dao.deleteOtherRegistrationTokens("id-1", "a-3")).isEqualTo(2);

		ArgumentCaptor<String> read = ArgumentCaptor.forClass(String.class);
		verify(jdbcTemplate).queryForList(read.capture(), eq(String.class), any(Object[].class));
		assertThat(read.getValue()).doesNotContainIgnoringCase("FOR UPDATE").endsWith(" ORDER BY id");
		verify(jdbcTemplate).update("DELETE FROM oauth2_authorization WHERE id = ?", "a-1");
		verify(jdbcTemplate).update("DELETE FROM oauth2_authorization WHERE id = ?", "a-2");
		verifyNoMoreInteractions(jdbcTemplate);
	}

	// --- #429: a bulk delete queues a revocation for each customer grant it ends ------------------------------

	/** The attributes column as {@code JdbcOAuth2AuthorizationService} writes it (Jackson, with type ids). */
	private static String attributes(String grantedScope, String correlationId) {
		StringBuilder json = new StringBuilder("{\"@class\":\"java.util.Collections$UnmodifiableMap\"");
		if (grantedScope != null) {
			json.append(",\"espi.granted_scope\":\"").append(grantedScope).append('"');
		}
		if (correlationId != null) {
			json.append(",\"espi.correlation_id\":\"").append(correlationId).append('"');
		}
		return json.append(",\"java.security.Principal\":{\"@class\":"
				+ "\"org.springframework.security.authentication.UsernamePasswordAuthenticationToken\","
				+ "\"name\":\"89b48a80-4453-5af4-beec-f80e151886f9\"}}").toString();
	}

	/** Runs the DAO's own RowMapper over one mocked result-set row per stored authorization. */
	@SuppressWarnings("unchecked")
	private void storedAuthorizations(String id, RegisteredClientAdminDao.StoredAttributes... rows) {
		when(jdbcTemplate.query(eq(RegisteredClientAdminDao.SELECT_ATTRIBUTES_SQL), any(RowMapper.class), eq(id)))
				.thenAnswer(invocation -> {
					RowMapper<Object> mapper = invocation.getArgument(1);
					List<Object> mapped = new ArrayList<>();
					for (int i = 0; i < rows.length; i++) {
						ResultSet rs = mock(ResultSet.class);
						when(rs.getString("id")).thenReturn(rows[i].id());
						when(rs.getObject("attributes")).thenReturn(rows[i].attributes());
						mapped.add(mapper.mapRow(rs, i));
					}
					return mapped;
				});
	}

	private static RegisteredClientAdminDao.StoredAttributes[] mixedAuthorizations() {
		return new RegisteredClientAdminDao.StoredAttributes[] {
				new RegisteredClientAdminDao.StoredAttributes("a-1", attributes("FB=4_5", "corr-429-a1")),
				new RegisteredClientAdminDao.StoredAttributes("a-2", attributes("FB=4_5_15", "corr-429-a2")),
				// client credentials: no grant context
				new RegisteredClientAdminDao.StoredAttributes("a-3", attributes(null, null)),
				new RegisteredClientAdminDao.StoredAttributes("a-4", null),
				// a context without one of the two attributes, or a blank one, is not a customer grant
				new RegisteredClientAdminDao.StoredAttributes("a-5", attributes("FB=4_5", null)),
				new RegisteredClientAdminDao.StoredAttributes("a-6", attributes(" ", "corr-429-a6")),
				// a row that does not parse is skipped, never fails the delete
				new RegisteredClientAdminDao.StoredAttributes("a-7", "{not json")};
	}

	@Test
	@DisplayName("#429: revoke-all queues client_tokens_revoked for each customer grant, before the delete")
	void deleteAuthorizationsQueuesEachCustomerGrant() {
		storedAuthorizations("id-1", mixedAuthorizations());
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL, "id-1")).thenReturn(7);

		assertThat(dao.deleteAuthorizations("id-1")).isEqualTo(7);
		var order = inOrder(jdbcTemplate, revocations);
		order.verify(jdbcTemplate).query(eq(RegisteredClientAdminDao.SELECT_ATTRIBUTES_SQL), any(RowMapper.class),
				eq("id-1"));
		order.verify(revocations).revoke("corr-429-a1", GrantRevocationReason.CLIENT_TOKENS_REVOKED);
		order.verify(revocations).revoke("corr-429-a2", GrantRevocationReason.CLIENT_TOKENS_REVOKED);
		order.verify(jdbcTemplate).update(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL, "id-1");
		verifyNoMoreInteractions(revocations);
	}

	@Test
	@DisplayName("#429: a client delete queues client_deleted for each customer grant, after the lock, before the deletes")
	void deleteByClientIdQueuesEachCustomerGrant() {
		when(jdbcTemplate.queryForList(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL, String.class, "tp"))
				.thenReturn(List.of("id-1"));
		storedAuthorizations("id-1", mixedAuthorizations());
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL, "id-1")).thenReturn(7);
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_BY_ID_SQL, "id-1")).thenReturn(1);

		assertThat(dao.deleteByClientId("tp")).isEqualTo(new RegisteredClientAdminDao.Deleted(1, 7));
		var order = inOrder(jdbcTemplate, revocations);
		order.verify(jdbcTemplate).queryForList(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL, String.class, "tp");
		order.verify(revocations).revoke("corr-429-a1", GrantRevocationReason.CLIENT_DELETED);
		order.verify(revocations).revoke("corr-429-a2", GrantRevocationReason.CLIENT_DELETED);
		order.verify(jdbcTemplate).update(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL, "id-1");
		verifyNoMoreInteractions(revocations);
	}

	@Test
	@DisplayName("#429: a client already gone queues nothing")
	void aClientAlreadyGoneQueuesNothing() {
		when(jdbcTemplate.queryForList(RegisteredClientAdminDao.LOCK_BY_CLIENT_ID_SQL, String.class, "gone"))
				.thenReturn(List.of());

		dao.deleteByClientId("gone");

		verifyNoInteractions(revocations);
	}
}
