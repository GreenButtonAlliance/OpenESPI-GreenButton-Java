/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.registration;

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationTokenRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_ID;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.NEW_GRANT_KEY;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.NEW_TOKEN;

/**
 * #251: two overlapping {@link ApplicationRegistrationService#replaceToken} calls for one client, each in its own
 * transaction, on MySQL, whose REPEATABLE READ could hide the first one's Authorization from the second. Skipped where
 * Docker is not available; CI runs it.
 */
@SpringBootTest
@ActiveProfiles("dev-mysql")
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("Overlapping registration access token replacements (MySQL, #251)")
class OverlappingTokenReplacementMySqlTest {

	/** Grant key to token, of the two replacements. */
	private static final Map<String, String> REPLACEMENTS = Map.of(
			NEW_GRANT_KEY, NEW_TOKEN,
			"15a4e86f-9f2b-5901-8491-1e7938c074cc", "example-registration-access-token-3");

	@Container
	static MySQLContainer mysql = new MySQLContainer("mysql:9.5.0")
			.withDatabaseName("datacustodian")
			.withUsername("espi")
			.withPassword("espi123");

	@DynamicPropertySource
	static void database(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", mysql::getJdbcUrl);
		registry.add("spring.datasource.username", mysql::getUsername);
		registry.add("spring.datasource.password", mysql::getPassword);
	}

	@Autowired private ApplicationRegistrationService registration;
	@Autowired private ApplicationInformationRepository applications;
	@Autowired private AuthorizationRepository authorizations;
	@Autowired private PlatformTransactionManager transactionManager;

	@Test
	@DisplayName("one FB=36_40 Authorization is ACTIVE, and the ApplicationInformation holds its token")
	void leavesOneActiveToken() throws Exception {
		registration.register(RegistrationRequests.as(RegistrationRequests.application(),
				ApplicationInformationRequest.class));

		try (ExecutorService executor = Executors.newFixedThreadPool(REPLACEMENTS.size())) {
			List<Future<?>> replacements = new ArrayList<>();
			// With the row locked here, both calls are under way before either can change anything
			new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				assertThat(applications.findWithLockByClientId(CLIENT_ID)).isPresent();
				REPLACEMENTS.forEach((grantKey, token) -> replacements.add(
						executor.submit(() -> registration.replaceToken(request(grantKey, token)))));
				assertThat(replacements).allSatisfy(replacement ->
						assertThatExceptionOfType(TimeoutException.class).as("waits for the row")
								.isThrownBy(() -> replacement.get(500, TimeUnit.MILLISECONDS)));
			});
			for (Future<?> replacement : replacements) {
				replacement.get(30, TimeUnit.SECONDS);
			}
		}

		String stored = applications.findByClientId(CLIENT_ID)
				.map(ApplicationInformationEntity::getRegistrationAccessToken).orElseThrow();
		assertThat(authorizations.findAll())
				.filteredOn(authorization -> "FB=36_40".equals(authorization.getScope()))
				.hasSize(3) // the registration's own, and the two replacements'
				.filteredOn(authorization -> AuthorizationEntity.STATUS_ACTIVE.equals(authorization.getStatus()))
				.singleElement()
				.satisfies(active -> assertThat(REPLACEMENTS.get(active.getCorrelationId())).isEqualTo(stored));
	}

	private static RegistrationTokenRequest request(String grantKey, String token) {
		return RegistrationRequests.as(
				RegistrationRequests.token().put("grant_key", grantKey).put("access_token", token),
				RegistrationTokenRequest.class);
	}
}
