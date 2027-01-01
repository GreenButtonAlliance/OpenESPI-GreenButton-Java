/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.integration;

import org.greenbuttonalliance.espi.authserver.registration.EspiRegistrationMetadata;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao.ApplicationInfo;
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #251: the registration metadata in {@code espi_application_info}, read back as it was written. One set of
 * scenarios for H2 ({@code RegistrationMetadataDaoH2Test}), MySQL and PostgreSQL, whose columns differ.
 */
interface RegistrationMetadataScenarios {

	RegistrationMetadataDao registrationMetadataDao();

	RegisteredClientAdminDao adminDao();

	RegisteredClientRepository registeredClients();

	/** Runs the work in a transaction, as the registration does. */
	<T> T inTransaction(Supplier<T> work);

	private String newClient() {
		String clientId = "meta-251-" + UUID.randomUUID().toString().substring(0, 8);
		registeredClients().save(RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientSecret("{noop}secret-" + clientId)
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.scope("FB=34_35")
				.build());
		return clientId;
	}

	private static EspiRegistrationMetadata everyField() {
		// the longest values the rules allow, so the columns are wide enough; four-byte characters in the description
		return new EspiRegistrationMetadata("N".repeat(200), "s".repeat(256), "v".repeat(32),
				"https://tp.example/" + "n".repeat(481), "https://tp.example/" + "c".repeat(481),
				"https://tp.example/" + "l".repeat(481), "https://tp.example/" + "t".repeat(481),
				"https://tp.example/" + "p".repeat(481),
				List.of("a@example.com", "b\u00e9@example.com", "\uD83D\uDE00@example.com", "\"quoted\", comma"),
				"\uD83D\uDE00".repeat(200), 3, 4, 5, "+1 555 0100".repeat(2), "https://tp.example/" + "u".repeat(481));
	}

	@Test
	@DisplayName("#251: every field is read back as it was written, the codes as integers")
	default void roundTripsEveryField() {
		String clientId = newClient();
		EspiRegistrationMetadata written = everyField();

		inTransaction(() -> {
			registrationMetadataDao().insert(clientId, written);
			return null;
		});

		assertThat(registrationMetadataDao().find(clientId)).hasValue(written);
	}

	@Test
	@DisplayName("#251: the required values alone are read back, with no contacts and no codes")
	default void roundTripsTheRequiredValuesAlone() {
		String clientId = newClient();
		EspiRegistrationMetadata written = new EspiRegistrationMetadata("Required Only", "software-1", "1.0",
				"https://tp.example/notify", null, null, null, null, List.of(), null, null, null, null, null, null);

		inTransaction(() -> {
			registrationMetadataDao().insert(clientId, written);
			return null;
		});

		assertThat(registrationMetadataDao().find(clientId)).hasValue(written);
	}

	@Test
	@DisplayName("#251: a client with no registration metadata has none")
	default void aClientWithoutMetadataHasNone() {
		assertThat(registrationMetadataDao().find(newClient())).isEmpty();
		assertThat(registrationMetadataDao().find("no-such-client")).isEmpty();
	}

	@Test
	@DisplayName("#251: a second row for a client is refused, and the first is kept")
	default void aSecondInsertIsRefused() {
		String clientId = newClient();
		EspiRegistrationMetadata first = everyField();
		inTransaction(() -> {
			registrationMetadataDao().insert(clientId, first);
			return null;
		});

		assertThatThrownBy(() -> inTransaction(() -> {
			registrationMetadataDao().insert(clientId, new EspiRegistrationMetadata("Other", "other", "2.0",
					"https://tp.example/other", null, null, null, null, List.of(), null, null, null, null, null, null));
			return null;
		})).isInstanceOf(DuplicateKeyException.class);
		assertThat(registrationMetadataDao().find(clientId)).hasValue(first);
	}

	@Test
	@DisplayName("#251: an application info row from the admin API has no registration metadata to misread")
	default void anAdminRowIsReadWithoutFailing() {
		String clientId = newClient();
		inTransaction(() -> {
			adminDao().insertApplicationInfo(new ApplicationInfo(clientId, "Admin Made", "About it",
					"client_secret_basic", "WEB", "internal", "self_certified", null, null));
			return null;
		});

		assertThat(registrationMetadataDao().find(clientId)).hasValueSatisfying(found -> assertThat(found)
				.returns("Admin Made", EspiRegistrationMetadata::clientName)
				.returns("About it", EspiRegistrationMetadata::applicationDescription)
				.returns(null, EspiRegistrationMetadata::applicationType)
				.returns(List.of(), EspiRegistrationMetadata::contacts));
	}
}
