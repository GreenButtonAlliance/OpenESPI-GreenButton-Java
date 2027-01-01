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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #251: the client information response's JSON values. Its members are covered by the registration scenarios. */
@DisplayName("ClientInformation (#251)")
class ClientInformationTest {

	private static final EspiRegistrationMetadata METADATA = new EspiRegistrationMetadata("TP", "id", "1",
			"https://tp.example/notify", null, null, null, null, List.of(), null, null, null, null, null, null);

	@Test
	@DisplayName("client_secret_expires_at is the client's own expiry in epoch seconds, or 0 when it has none")
	void secretExpiry() {
		RegisteredClient client = RegisteredClient.withId("0dd6e6f6-c7c1-5816-9fb8-0dfd52c4c10c")
				.clientId("163310ec-44e2-54ed-b035-ae16a66f2607").clientIdIssuedAt(Instant.ofEpochSecond(1_798_718_400L))
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).scope("FB=34_35").build();
		RegisteredClient expiring = RegisteredClient.from(client)
				.clientSecretExpiresAt(Instant.ofEpochSecond(1_893_456_000L)).build();

		assertThat(ClientInformation.of(client, METADATA, "https://as.example", "https://dc.example/ai"))
				.containsEntry("client_secret_expires_at", 0L);
		assertThat(ClientInformation.of(expiring, METADATA, "https://as.example", "https://dc.example/ai"))
				.containsEntry("client_secret_expires_at", 1_893_456_000L);
	}
}
