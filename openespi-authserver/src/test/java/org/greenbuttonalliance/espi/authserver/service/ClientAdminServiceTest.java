/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.service;

import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * #344 review: an update and a token revocation lock the client's row as the first statement of their transaction.
 * On MySQL's REPEATABLE READ the first plain read fixes the snapshot every later plain read sees, so a client read
 * before the lock would be read again, after it, without another administrator's committed change.
 */
@DisplayName("ClientAdminService (#348, #349)")
class ClientAdminServiceTest {

	private final RegisteredClientRepository clients = mock(RegisteredClientRepository.class);
	private final RegisteredClientAdminDao dao = mock(RegisteredClientAdminDao.class);
	private final ClientAdminService service = new ClientAdminService(clients, dao);

	private static RegisteredClient client(String name) {
		return RegisteredClient.withId("id-tp").clientId("tp").clientName(name).clientSecret("{noop}secret")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).scope("FB=34_35").build();
	}

	@Test
	@DisplayName("an update locks the client before it reads it, then saves the change to what it read")
	void updateLocksBeforeItReads() {
		when(dao.lockByClientId("tp")).thenReturn(Optional.of("id-tp"));
		when(clients.findByClientId("tp")).thenReturn(client("TP"));

		assertThat(service.update("tp", current -> RegisteredClient.from(current).clientName("Renamed").build(),
				null, "admin-1")).isTrue();

		InOrder order = inOrder(dao, clients);
		order.verify(dao).lockByClientId("tp");
		order.verify(clients).findByClientId("tp");
		order.verify(clients).save(any());
		order.verify(dao).renameApplicationInfo("tp", "Renamed");
	}

	@Test
	@DisplayName("an update of a client that is not there reads and writes nothing")
	void updateOfAMissingClientWritesNothing() {
		when(dao.lockByClientId("tp")).thenReturn(Optional.empty());

		assertThat(service.update("tp", current -> current, null, "admin-1")).isFalse();
		verifyNoInteractions(clients);
		verify(dao, never()).updateCompliance(anyString(), any(), anyString());
	}

	@Test
	@DisplayName("a token revocation locks the client and deletes the authorizations of the id it locked")
	void revokeTokensLocksFirst() {
		when(dao.lockByClientId("tp")).thenReturn(Optional.of("id-tp"));
		when(dao.deleteAuthorizations("id-tp")).thenReturn(2);
		when(dao.lockByClientId("gone")).thenReturn(Optional.empty());

		assertThat(List.of(service.revokeTokens("tp"), service.revokeTokens("gone")))
				.containsExactly(OptionalInt.of(2), OptionalInt.empty());
		verify(dao, never()).deleteAuthorizations("gone");
		verifyNoInteractions(clients);
	}
}
