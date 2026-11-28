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
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #344 review (round 5): the delete locks the client row, deletes its authorizations explicitly for the count,
 * then the client; a client already gone runs nothing else.
 */
@DisplayName("RegisteredClientAdminDao.deleteById (#344 review)")
class RegisteredClientAdminDaoTest {

	private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

	private final RegisteredClientAdminDao dao = new RegisteredClientAdminDao(jdbcTemplate);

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
}
