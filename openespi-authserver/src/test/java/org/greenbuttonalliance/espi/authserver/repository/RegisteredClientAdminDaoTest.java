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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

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
import static org.mockito.Mockito.when;

/**
 * #344 review (round 5): the delete locks the client row, deletes its authorizations explicitly for the count,
 * then the client; a client already gone runs nothing else. #351: the SQL the admin client API writes.
 */
@DisplayName("RegisteredClientAdminDao (#344, #351)")
class RegisteredClientAdminDaoTest {

	private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

	private final RegisteredClientAdminDao dao = new RegisteredClientAdminDao(jdbcTemplate, EnumParameters.forDatabase("H2"));

	@Test
	@DisplayName("the client row is read with FOR UPDATE, so a new authorization's foreign-key check waits")
	void theClientRowIsLocked() {
		assertThat(RegisteredClientAdminDao.LOCK_BY_ID_SQL)
				.isEqualTo("SELECT id FROM oauth2_registered_client WHERE id = ? FOR UPDATE");
	}

	@Test
	@DisplayName("a client already deleted runs no DELETE and reports nothing deleted")
	void aClientAlreadyGoneDeletesNothing() {
		when(jdbcTemplate.queryForList(RegisteredClientAdminDao.LOCK_BY_ID_SQL, String.class, "gone"))
				.thenReturn(List.of());

		assertThat(dao.deleteById("gone")).isEqualTo(new RegisteredClientAdminDao.Deleted(0, 0));
		verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
	}

	@Test
	@DisplayName("the client row is locked, its authorizations deleted and counted, then the client deleted")
	void locksThenDeletesAuthorizationsThenTheClient() {
		when(jdbcTemplate.queryForList(RegisteredClientAdminDao.LOCK_BY_ID_SQL, String.class, "id-1"))
				.thenReturn(List.of("id-1"));
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL, "id-1")).thenReturn(3);
		when(jdbcTemplate.update(RegisteredClientAdminDao.DELETE_BY_ID_SQL, "id-1")).thenReturn(1);

		assertThat(dao.deleteById("id-1")).isEqualTo(new RegisteredClientAdminDao.Deleted(1, 3));
		var order = inOrder(jdbcTemplate);
		order.verify(jdbcTemplate).queryForList(RegisteredClientAdminDao.LOCK_BY_ID_SQL, String.class, "id-1");
		order.verify(jdbcTemplate).update(eq(RegisteredClientAdminDao.DELETE_AUTHORIZATIONS_SQL), eq("id-1"));
		order.verify(jdbcTemplate).update(eq(RegisteredClientAdminDao.DELETE_BY_ID_SQL), eq("id-1"));
	}

	@Test
	@DisplayName("#351: on PostgreSQL every enum column the API writes or filters is cast to its type")
	void postgreSqlEnumColumnsAreCast() {
		RegisteredClientAdminDao postgres = new RegisteredClientAdminDao(jdbcTemplate, EnumParameters.forDatabase("PostgreSQL"));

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
}
