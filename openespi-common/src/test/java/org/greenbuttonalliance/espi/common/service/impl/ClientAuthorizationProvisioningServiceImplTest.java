/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.common.service.impl;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.ids.SubscriptionKind;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationCommand;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationResult;
import org.greenbuttonalliance.espi.common.test.TestIds;
import org.greenbuttonalliance.espi.common.uri.EspiBatchUri;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests for {@link ClientAuthorizationProvisioningServiceImpl} (#202). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientAuthorizationProvisioningServiceImplTest {

	private static final String BASE_URI = "https://dc.example.com/DataCustodian/espi/1_1/resource";
	private static final String CLIENT_ID = "test-tp";
	private static final String GRANT_KEY = "15a4e86f-9f2b-5901-8491-1e7938c074cc";
	private static final UUID APPLICATION_ID = UUID.fromString("9d8eec59-b2e1-5975-9d1f-7c9564520324");
	private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
	private static final Instant EXPIRES_AT = NOW.plusSeconds(3600);

	@Mock private AuthorizationRepository authorizationRepository;
	@Mock private ApplicationInformationRepository applicationInformationRepository;

	private ClientAuthorizationProvisioningServiceImpl service;
	private ApplicationInformationEntity application;
	private UUID authorizationId;

	@BeforeEach
	void setUp() {
		service = new ClientAuthorizationProvisioningServiceImpl(authorizationRepository,
				applicationInformationRepository, TestIds.GENERATOR, Clock.fixed(NOW, ZoneOffset.UTC));
		ReflectionTestUtils.setField(service, "resourceBaseUri", BASE_URI);
		application = new ApplicationInformationEntity();
		application.setId(APPLICATION_ID);
		application.setClientId(CLIENT_ID);
		authorizationId = TestIds.GENERATOR.authorizationId(GRANT_KEY);
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		when(authorizationRepository.save(any(AuthorizationEntity.class)))
				.thenAnswer(invocation -> invocation.getArgument(0));
	}

	private ClientAuthorizationCommand command(String scope) {
		return new ClientAuthorizationCommand(GRANT_KEY, CLIENT_ID, scope, EXPIRES_AT);
	}

	private AuthorizationEntity saved() {
		ArgumentCaptor<AuthorizationEntity> captor = ArgumentCaptor.forClass(AuthorizationEntity.class);
		verify(authorizationRepository).save(captor.capture());
		return captor.getValue();
	}

	private UUID subscriptionId(SubscriptionKind kind) {
		return TestIds.GENERATOR.subscriptionId(authorizationId, kind);
	}

	@Test
	void energyBulkScope_createsOneBulkSubscriptionAndAuthorization() {
		ClientAuthorizationResult result = service.provision(command("FB=34_35"));

		assertThat(result).isEqualTo(new ClientAuthorizationResult(authorizationId,
				EspiBatchUri.authorization(BASE_URI, authorizationId),
				EspiBatchUri.batchBulk(BASE_URI, subscriptionId(SubscriptionKind.BULK)), null));

		AuthorizationEntity saved = saved();
		assertThat(saved).extracting(
						AuthorizationEntity::getId, AuthorizationEntity::getRetailCustomer,
						AuthorizationEntity::getThirdParty, AuthorizationEntity::getStatus,
						AuthorizationEntity::getGrantType, AuthorizationEntity::getScope,
						AuthorizationEntity::getCorrelationId, AuthorizationEntity::getExpiresIn,
						a -> a.getAuthorizedPeriod().getStart(), a -> a.getAuthorizedPeriod().getDuration(),
						AuthorizationEntity::getResourceURI, AuthorizationEntity::getCustomerResourceURI)
				.containsExactly(authorizationId, null, CLIENT_ID, AuthorizationEntity.STATUS_ACTIVE,
						GrantType.CLIENT_CREDENTIALS, "FB=34_35", GRANT_KEY, EXPIRES_AT.getEpochSecond(),
						NOW.getEpochSecond(), 3600L, result.resourceUri(), null);
		assertThat(saved.getSubscriptions()).singleElement().satisfies(s -> assertThat(s)
				.extracting(SubscriptionEntity::getId, SubscriptionEntity::getRetailCustomer,
						SubscriptionEntity::getApplicationInformation, SubscriptionEntity::getAuthorization,
						SubscriptionEntity::getUsagePoints)
				.containsExactly(subscriptionId(SubscriptionKind.BULK), null, application, saved,
						List.of()));
	}

	@Test
	void retailCustomerBulkScope_createsOnlyTheCustomerBulkSubscription() {
		ClientAuthorizationResult result = service.provision(command("FB=66_67"));

		String bulk = EspiBatchUri.batchBulk(BASE_URI, subscriptionId(SubscriptionKind.CUSTOMER_BULK));
		assertThat(result).isEqualTo(new ClientAuthorizationResult(authorizationId,
				EspiBatchUri.authorization(BASE_URI, authorizationId), null, bulk));
		AuthorizationEntity saved = saved();
		assertThat(saved).extracting(AuthorizationEntity::getScope, AuthorizationEntity::getResourceURI,
						AuthorizationEntity::getCustomerResourceURI)
				.containsExactly("FB=66_67", null, bulk);
		assertThat(saved.getSubscriptions()).extracting(SubscriptionEntity::getId)
				.containsExactly(subscriptionId(SubscriptionKind.CUSTOMER_BULK));
	}

	@Test
	void bothScope_createsBothSubscriptionsAndUris() {
		ClientAuthorizationResult result = service.provision(command("FB=34_35_66_67"));

		assertThat(result).isEqualTo(new ClientAuthorizationResult(authorizationId,
				EspiBatchUri.authorization(BASE_URI, authorizationId),
				EspiBatchUri.batchBulk(BASE_URI, subscriptionId(SubscriptionKind.BULK)),
				EspiBatchUri.batchBulk(BASE_URI, subscriptionId(SubscriptionKind.CUSTOMER_BULK))));
		assertThat(saved().getSubscriptions()).extracting(SubscriptionEntity::getId)
				.containsExactly(subscriptionId(SubscriptionKind.BULK), subscriptionId(SubscriptionKind.CUSTOMER_BULK));
	}

	@Test
	void replayFromTheSameClient_returnsStoredUrisWithoutSaving() {
		service.provision(command("FB=34_35_66_67"));
		AuthorizationEntity stored = saved();
		when(authorizationRepository.findByCorrelationId(GRANT_KEY)).thenReturn(Optional.of(stored));

		ClientAuthorizationResult replay = service.provision(command("FB=34_35_66_67"));

		assertThat(replay).isEqualTo(new ClientAuthorizationResult(authorizationId, stored.getAuthorizationURI(),
				stored.getResourceURI(), stored.getCustomerResourceURI()));
		verify(authorizationRepository, times(1)).save(any(AuthorizationEntity.class));
	}

	@Test
	void replayFromAnotherClient_isRefused() {
		service.provision(command("FB=34_35"));
		AuthorizationEntity stored = saved();
		when(authorizationRepository.findByCorrelationId(GRANT_KEY)).thenReturn(Optional.of(stored));

		assertThatThrownBy(() -> service.provision(
				new ClientAuthorizationCommand(GRANT_KEY, "other-tp", "FB=34_35", EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("grant_key is already bound to another grant");
		verify(authorizationRepository, times(1)).save(any(AuthorizationEntity.class));
	}

	@Test
	void replayWithAnotherScope_isRefused() {
		service.provision(command("FB=34_35"));
		AuthorizationEntity stored = saved();
		when(authorizationRepository.findByCorrelationId(GRANT_KEY)).thenReturn(Optional.of(stored));

		assertThatThrownBy(() -> service.provision(command("FB=34_35_66_67")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("grant_key is already bound to another grant");
		verify(authorizationRepository, times(1)).save(any(AuthorizationEntity.class));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {" "})
	void aMissingClientId_isRefused(String clientId) {
		assertThatThrownBy(() -> service.provision(
				new ClientAuthorizationCommand(GRANT_KEY, clientId, "FB=34_35", EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("client_id is required");
		verify(authorizationRepository, never()).save(any());
	}

	@Test
	void replayOfACustomerGrant_isRefused() {
		AuthorizationEntity customerGrant = new AuthorizationEntity(
				new RetailCustomerEntity(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"), "1000123",
						"customer", "Retail", "Customer", null, null), application, "FB=4_5_15");
		customerGrant.setThirdParty(CLIENT_ID);
		when(authorizationRepository.findByCorrelationId(GRANT_KEY)).thenReturn(Optional.of(customerGrant));

		assertThatThrownBy(() -> service.provision(command("FB=34_35")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("grant_key is already bound to another grant");
		verify(authorizationRepository, never()).save(any());
	}

	@Test
	void unknownClient_isRefusedWithoutEchoingIt() {
		when(applicationInformationRepository.findByClientId("nobody")).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.provision(
				new ClientAuthorizationCommand(GRANT_KEY, "nobody", "FB=34_35", EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("client_id is not registered");
		verify(authorizationRepository, never()).save(any());
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"FB=34", "FB=4_5_15", "FB=35_34", " FB=34_35", "FB=34_35 ", "secret-scope-value"})
	void aScopeOutsideTheThree_isRefusedWithoutEchoingIt(String scope) {
		assertThatThrownBy(() -> service.provision(command(scope)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("scope is not a client access token scope");
		verify(authorizationRepository, never()).save(any());
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {" ", " padded", "padded ", "has space", "​invisible"})
	void anInvalidGrantKey_isRefusedWithoutEchoingIt(String grantKey) {
		assertThatThrownBy(() -> service.provision(
				new ClientAuthorizationCommand(grantKey, CLIENT_ID, "FB=34_35", EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class)
				.satisfies(e -> assertThat(e.getMessage()).startsWith("grant_key").doesNotContain("padded")
						.doesNotContain("has space").doesNotContain("​"));
		verify(authorizationRepository, never()).save(any());
	}

	@Test
	void aGrantKeyOver64Characters_isRefused() {
		String tooLong = "k".repeat(65);

		assertThatThrownBy(() -> service.provision(
				new ClientAuthorizationCommand(tooLong, CLIENT_ID, "FB=34_35", EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("grant_key must be at most 64 characters with no space or control character");
		verify(authorizationRepository, never()).save(any());
	}

	@Test
	void expiresAtNullOrNotAfterNow_isRefused() {
		assertThatThrownBy(() -> service.provision(
				new ClientAuthorizationCommand(GRANT_KEY, CLIENT_ID, "FB=34_35", null)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("expires_at must be in the future");
		assertThatThrownBy(() -> service.provision(
				new ClientAuthorizationCommand(GRANT_KEY, CLIENT_ID, "FB=34_35", NOW)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("expires_at must be in the future");
		verify(authorizationRepository, never()).save(any());
	}
}
