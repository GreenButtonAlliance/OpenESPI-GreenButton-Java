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

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.ids.SubscriptionKind;
import org.greenbuttonalliance.espi.common.service.ProvisioningRefusedException;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService.SubscriptionProvisionCommand;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService.SubscriptionProvisionResult;
import org.greenbuttonalliance.espi.common.test.EspiLogs;
import org.greenbuttonalliance.espi.common.test.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link SubscriptionProvisioningServiceImpl}. Verifies aggregate construction,
 * PII vs energy branch logic, and validation rejections against the PR B1 N:1 model.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SubscriptionProvisioningServiceImplTest {

	private static final String BASE_URI = "https://dc.example.com/DataCustodian/espi/1_1/resource";
	private static final String CLIENT_ID = "test-tp";
	private static final String CORRELATION_ID = "corr-123";
	private static final UUID CUSTOMER_ID = UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96");
	private static final UUID OTHER_CUSTOMER_ID = UUID.fromString("0db52297-397e-5eb6-9220-9a04387203fe");

	@RegisterExtension private final EspiLogs logs = new EspiLogs();

	@Mock private AuthorizationRepository authorizationRepository;
	@Mock private ApplicationInformationRepository applicationInformationRepository;
	@Mock private RetailCustomerRepository retailCustomerRepository;
	@Mock private UsagePointRepository usagePointRepository;

	private SubscriptionProvisioningServiceImpl service;

	private RetailCustomerEntity customer;
	private ApplicationInformationEntity application;

	@BeforeEach
	void setUp() {
		service = new SubscriptionProvisioningServiceImpl(authorizationRepository, applicationInformationRepository,
				retailCustomerRepository, usagePointRepository, TestIds.GENERATOR);
		ReflectionTestUtils.setField(service, "resourceBaseUri", BASE_URI);

		customer = new RetailCustomerEntity(CUSTOMER_ID, "1000123", "customer", "Retail", "Customer", null, null);

		application = new ApplicationInformationEntity();
		application.setId(UUID.randomUUID());
		application.setClientId(CLIENT_ID);

		when(authorizationRepository.save(any(AuthorizationEntity.class)))
				.thenAnswer(invocation -> invocation.getArgument(0));
	}

	@Test
	void energyOnlyGrant_createsResourceSubscriptionAndNoPiiSubscription() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		SubscriptionProvisionResult result = service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId)));

		assertThat(result.resourceSubscriptionId()).isNotNull();
		assertThat(result.customerSubscriptionId()).isNull();
		assertThat(result.resourceUri()).startsWith(BASE_URI + "/Batch/Subscription/"); // ESPI standard Batch form (#160)
		assertThat(result.authorizationUri()).startsWith(BASE_URI + "/Authorization/");
		assertThat(result.customerResourceUri()).isNull();

		AuthorizationEntity saved = captureSavedAuthorization();
		assertThat(saved).extracting(
						AuthorizationEntity::getScope,
						AuthorizationEntity::getThirdParty,
						AuthorizationEntity::getStatus,
						AuthorizationEntity::getResourceURI,
						AuthorizationEntity::getCustomerResourceURI)
				.containsExactly(
						"FB=4_5_15",
						CLIENT_ID,
						AuthorizationEntity.STATUS_PENDING, // #415: ACTIVE only once the AS has saved its first token
						result.resourceUri(),
						null);
		assertThat(saved.getSubscriptions()).hasSize(1);
		assertThat(saved.getSubscriptions().get(0).getUsagePoints()).hasSize(1);
	}

	@Test
	void grantWithFb51AndPiiScope_createsBothSubscriptions() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		SubscriptionProvisionResult result = service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15_51_54", CUSTOMER_ID, List.of(upId)));

		assertThat(result.resourceSubscriptionId()).isNotNull();
		assertThat(result.customerSubscriptionId()).isNotNull();
		assertThat(result.customerResourceUri()).isEqualTo(BASE_URI + "/Batch/RetailCustomer/" + CUSTOMER_ID);

		AuthorizationEntity saved = captureSavedAuthorization();
		assertThat(saved.getCustomerResourceURI()).isEqualTo(BASE_URI + "/Batch/RetailCustomer/" + CUSTOMER_ID);
		assertThat(saved.getSubscriptions()).hasSize(2);
	}

	@Test
	void fb51OnlyGrant_producesCustomerResourceUri() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		// REQ.21.6.1.2: customerResourceURI is owed when FB_51 is included — no PII FB (54-62) needed.
		SubscriptionProvisionResult result = service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=1_4_5_51", CUSTOMER_ID, List.of(upId)));

		assertThat(result)
				.extracting(SubscriptionProvisionResult::customerResourceUri)
				.isEqualTo(BASE_URI + "/Batch/RetailCustomer/" + CUSTOMER_ID);
		assertThat(result.customerSubscriptionId()).isNotNull();
		assertThat(captureSavedAuthorization().getSubscriptions()).hasSize(2);
	}

	@Test
	void piiFbsWithoutFb51_produceNoCustomerResourceUri() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		SubscriptionProvisionResult result = service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=1_4_5_54_55_56_57_58_59_60_61_62", CUSTOMER_ID, List.of(upId)));

		assertThat(result)
				.extracting(SubscriptionProvisionResult::customerSubscriptionId,
						SubscriptionProvisionResult::customerResourceUri)
				.containsExactly(null, null);
		AuthorizationEntity saved = captureSavedAuthorization();
		assertThat(saved)
				.extracting(AuthorizationEntity::getCustomerResourceURI)
				.isNull();
		assertThat(saved.getSubscriptions()).hasSize(1);
	}

	@Test
	void piiFbsWithoutFb51AndNoUsagePoints_isRejected() {
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=53_54", CUSTOMER_ID, List.of())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("FB_51");
	}

	@Test
	void newAuthorization_persistsCorrelationIdAsIdempotencyKey() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.empty());

		service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId)));

		assertThat(captureSavedAuthorization())
				.extracting(AuthorizationEntity::getCorrelationId)
				.isEqualTo(CORRELATION_ID);
	}

	@Test
	void repeatedProvisionForSameCorrelationId_returnsExistingAggregate_withoutCreatingAnother() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		SubscriptionProvisionCommand command = command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15_51", CUSTOMER_ID, List.of(upId));

		SubscriptionProvisionResult first = service.provisionFromGrant(command);
		AuthorizationEntity persisted = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(persisted));

		SubscriptionProvisionResult replay = service.provisionFromGrant(command);

		assertThat(replay).isEqualTo(first);
		// Still exactly the one save from the first call: no second Authorization/Subscription.
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.times(1))
				.save(any(AuthorizationEntity.class));
	}

	/** #372: the Authorization is v5 of the grant's correlation id; its Subscriptions of the Authorization id. */
	@Test
	void theAuthorizationIdIsDerivedFromTheCorrelationId() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		UUID authorizationId = TestIds.GENERATOR.authorizationId(CORRELATION_ID);

		SubscriptionProvisionResult result = service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15_51", CUSTOMER_ID, List.of(upId)));

		assertThat(result)
				.extracting(SubscriptionProvisionResult::authorizationId,
						SubscriptionProvisionResult::resourceSubscriptionId,
						SubscriptionProvisionResult::customerSubscriptionId)
				.containsExactly(authorizationId,
						TestIds.GENERATOR.subscriptionId(authorizationId, SubscriptionKind.ENERGY),
						TestIds.GENERATOR.subscriptionId(authorizationId, SubscriptionKind.CUSTOMER));
	}

	/** #372: a new grant of the same client and customer is a new token issuance, so it gets new ids. */
	@Test
	void twoGrantsOfTheSameClientAndCustomerGetDifferentIds() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		SubscriptionProvisionResult first = service.provisionFromGrant(command(
				"corr-first", CLIENT_ID, "FB=4_5_15_51", CUSTOMER_ID, List.of(upId)));
		SubscriptionProvisionResult second = service.provisionFromGrant(command(
				"corr-second", CLIENT_ID, "FB=4_5_15_51", CUSTOMER_ID, List.of(upId)));

		assertThat(List.of(first.authorizationId(), first.resourceSubscriptionId(), first.customerSubscriptionId(),
				second.authorizationId(), second.resourceSubscriptionId(), second.customerSubscriptionId()))
				.doesNotHaveDuplicates();
	}

	/**
	 * #372: the same grant provisioned again keeps its ids and creates nothing. The correlation-id lookup makes the
	 * replay idempotent; without it, persisting the new Authorization would fail on its derived id (Persistable).
	 */
	@Test
	void theSameCorrelationIdGivesTheSameIds() {
		UUID upId = stubUsagePoint(customer);
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		SubscriptionProvisionCommand command = command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15_51", CUSTOMER_ID, List.of(upId));
		SubscriptionProvisionResult first = service.provisionFromGrant(command);
		AuthorizationEntity persisted = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(persisted));

		assertThat(service.provisionFromGrant(command))
				.extracting(SubscriptionProvisionResult::authorizationId,
						SubscriptionProvisionResult::resourceSubscriptionId,
						SubscriptionProvisionResult::customerSubscriptionId)
				.containsExactly(first.authorizationId(), first.resourceSubscriptionId(),
						first.customerSubscriptionId());
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.times(1))
				.save(any(AuthorizationEntity.class));
	}

	/** #372: no grant key, no Authorization: never a random fallback id. */
	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"  ", "\t"})
	void aBlankCorrelationIdIsRefused(String correlationId) {
		assertThatThrownBy(() -> service.provisionFromGrant(command(
				correlationId, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(UUID.randomUUID()))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("correlation_id is required");
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.save(any(AuthorizationEntity.class));
	}

	/**
	 * #372 checkpoint 2: the id ignores invisible characters at the ends but the correlation id lookup does not, so a
	 * padded replay would miss the lookup yet derive grant A's ids. It is refused before anything is read or saved.
	 */
	@ParameterizedTest
	@ValueSource(strings = {" corr-123", "corr-123 ", "corr-123​", "﻿corr-123"})
	void aPaddedCorrelationIdIsRefused(String correlationId) {
		assertThatThrownBy(() -> service.provisionFromGrant(command(
				correlationId, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(UUID.randomUUID()))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("correlation_id")
				.hasMessageNotContaining("corr-123");
		org.mockito.Mockito.verifyNoInteractions(authorizationRepository);
	}

	/** An unusable correlation id is reported as correlation_id, not as the generator's internal field name. */
	@ParameterizedTest
	@ValueSource(strings = {"corr 123", "corr\t123"})
	void anOverlongOrSpacedCorrelationIdIsRefusedByName(String correlationId) {
		assertThat(List.of(correlationId, "c".repeat(65))).allSatisfy(value -> assertThatThrownBy(() ->
				service.provisionFromGrant(command(
						value, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(UUID.randomUUID()))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("correlation_id")
				.hasMessageNotContaining("grantKey"));
	}

	@Test
	void correlationIdBoundToAnotherClient_isRejected() {
		AuthorizationEntity other = new AuthorizationEntity(customer, application, "FB=4_5_15");
		other.setId(UUID.randomUUID());
		other.setThirdParty("someone-else");
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(other));

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(UUID.randomUUID()))))
				.isInstanceOf(ProvisioningRefusedException.class)
				// the correlation id is the grant's id key (#372): the 400 body never echoes it (PR #383 review)
				.hasMessage("correlation_id is already bound to another grant");
		// the warn names the stored Authorization and what differed, never the received client_id (PR #383 review)
		assertThat(logs.aboveDebug()).singleElement().asString()
				.contains("authorization " + other.getId(), "clientMismatch=true, customerMismatch=false")
				.doesNotContain(CLIENT_ID, CORRELATION_ID);
		assertTheCorrelationIdJoins(other.getId());
	}

	/** #384: the same client for another customer; the received retail_customer_id is not logged either. */
	@Test
	void correlationIdBoundToAnotherCustomer_isRejected() {
		AuthorizationEntity other = new AuthorizationEntity(customer, application, "FB=4_5_15");
		other.setId(UUID.randomUUID());
		other.setThirdParty(CLIENT_ID);
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(other));

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", OTHER_CUSTOMER_ID, List.of(UUID.randomUUID()))))
				.isInstanceOf(ProvisioningRefusedException.class)
				.hasMessage("correlation_id is already bound to another grant");
		assertThat(logs.aboveDebug()).singleElement().asString()
				.contains("authorization " + other.getId(), "clientMismatch=false, customerMismatch=true")
				.doesNotContain(OTHER_CUSTOMER_ID.toString(), CORRELATION_ID);
	}

	/** #457: the correlation id is the grant's key, so it is logged at DEBUG only, beside the Authorization's id. */
	@Test
	void aNewGrantItsReplayAndItsActivation_logTheCorrelationIdAtDebugOnly() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();
		SubscriptionProvisionCommand command =
				command(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId));
		UUID authorizationId = service.provisionFromGrant(command).authorizationId();
		AuthorizationEntity saved = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(saved));
		service.provisionFromGrant(command);
		when(authorizationRepository.activatePendingCustomerGrant(CORRELATION_ID)).thenReturn(1);
		service.activateCustomerGrant(CORRELATION_ID);

		assertThat(logs.aboveDebug()).hasSize(3)
				.allSatisfy(line -> assertThat(line).contains(authorizationId.toString()).doesNotContain(CORRELATION_ID));
		assertTheCorrelationIdJoins(authorizationId);
	}

	private void assertTheCorrelationIdJoins(UUID authorizationId) {
		assertThat(logs.all()).anySatisfy(line ->
				assertThat(line).contains("correlation_id=" + CORRELATION_ID, authorizationId.toString()));
	}

	@Test
	void fb51WithoutUsagePoints_createsOnlyCustomerSubscription_noResourceUri() {
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		SubscriptionProvisionResult result = service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_51_54", CUSTOMER_ID, List.of()));

		assertThat(result.resourceSubscriptionId()).isNull();
		assertThat(result.resourceUri()).isNull();
		assertThat(result.customerSubscriptionId()).isNotNull();
		assertThat(result.customerResourceUri()).isEqualTo(BASE_URI + "/Batch/RetailCustomer/" + CUSTOMER_ID);

		AuthorizationEntity saved = captureSavedAuthorization();
		assertThat(saved.getResourceURI()).isNull();
		assertThat(saved.getSubscriptions()).hasSize(1);
	}

	@Test
	void emptyGrant_isRejected() {
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4", CUSTOMER_ID, List.of())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("at least one selected usage point OR the RetailCustomer FB_51");
	}

	@Test
	void unknownClientId_isRejected() {
		when(applicationInformationRepository.findByClientId("ghost")).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, "ghost", "FB=4_5_15", CUSTOMER_ID, List.of(UUID.randomUUID()))))
				.isInstanceOf(ProvisioningRefusedException.class)
				.hasMessage("Unknown client_id");
	}

	@Test
	void unknownRetailCustomer_isRejected() {
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		when(retailCustomerRepository.findById(OTHER_CUSTOMER_ID)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", OTHER_CUSTOMER_ID, List.of(UUID.randomUUID()))))
				.isInstanceOf(ProvisioningRefusedException.class)
				.hasMessage("Unknown retail_customer_id");
	}

	@Test
	void usagePointBelongingToDifferentCustomer_isRejected() {
		UUID upId = UUID.randomUUID();
		RetailCustomerEntity other =
				new RetailCustomerEntity(OTHER_CUSTOMER_ID, "user:dc-admin", "dc-admin", "Other", "Customer", null, null);
		UsagePointEntity foreign = new UsagePointEntity();
		foreign.setId(upId);
		foreign.setRetailCustomer(other);

		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(usagePointRepository.findById(upId)).thenReturn(Optional.of(foreign));

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId))))
				.isInstanceOf(ProvisioningRefusedException.class)
				.hasMessage("A usage_point_id does not belong to the retail_customer_id");
	}

	@Test
	void unknownUsagePoint_isRejected() {
		UUID upId = UUID.randomUUID();
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(usagePointRepository.findById(upId)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId))))
				.isInstanceOf(ProvisioningRefusedException.class)
				.hasMessage("Unknown usage_point_id");
	}

	/** {@code EspiScope}'s own message quotes the value, so neither it nor its exception is passed on (#384). */
	@ParameterizedTest
	@ValueSource(strings = {"FB=not_a_number", "FB=4_5;HistoryLength=-7", "FB=4_5;IntervalDuration=x"})
	void unparseableScope_isRejectedWithoutItsValue(String scope) {
		stubGrantParties();

		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, scope, CUSTOMER_ID, List.of())))
				.isInstanceOf(ProvisioningRefusedException.class)
				.hasMessage("granted_scope is not a valid ESPI scope")
				.hasNoCause();
	}

	@Test
	void blankRequiredFields_areRejected() {
		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, "", "FB=4_5_15", CUSTOMER_ID, List.of())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("client_id");
		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "  ", CUSTOMER_ID, List.of())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("granted_scope");
		assertThatThrownBy(() -> service.provisionFromGrant(command(
				CORRELATION_ID, CLIENT_ID, "FB=4_5_15", null, List.of())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("retail_customer_id");
	}

	private static final long TERM_START = 1_801_476_000L;
	private static final Instant EXPIRES_AT = Instant.parse("2027-02-01T11:00:00Z");

	/** The grant's one-year term (start epoch seconds, duration seconds) and its access-token expiry. */
	private static SubscriptionProvisionCommand command(String correlationId, String clientId, String scope,
			UUID customerId, List<UUID> usagePoints) {
		return commandWith(correlationId, clientId, scope, customerId, usagePoints,
				new DateTimeInterval(31_536_000L, TERM_START), EXPIRES_AT);
	}

	private static SubscriptionProvisionCommand commandWith(String correlationId, String clientId, String scope,
			UUID customerId, List<UUID> usagePoints, DateTimeInterval period, Instant expiresAt) {
		return new SubscriptionProvisionCommand(correlationId, clientId, scope, customerId, usagePoints, period,
				expiresAt);
	}

	private void stubGrantParties() {
		when(retailCustomerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(application));
	}

	@Test
	void aNewGrantStoresItsTermAndItsExpiryInMilliseconds() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();

		service.provisionFromGrant(command(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId)));

		AuthorizationEntity saved = captureSavedAuthorization();
		assertThat(saved).extracting(AuthorizationEntity::getExpiresIn,
						a -> a.getAuthorizedPeriod().getStart(), a -> a.getAuthorizedPeriod().getDuration())
				.containsExactly(EXPIRES_AT.toEpochMilli(), TERM_START, 31_536_000L);
	}

	@Test
	void aNoEndTermIsStoredWithDurationZero() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();

		service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId),
				new DateTimeInterval(0L, TERM_START), EXPIRES_AT));

		assertThat(captureSavedAuthorization().getAuthorizedPeriod())
				.returns(0L, DateTimeInterval::getDuration)
				.returns(TERM_START, DateTimeInterval::getStart);
	}

	@Test
	void aMissingTermOrExpiryIsRefused() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();

		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), null, EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("authorized_period is required");
		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), new DateTimeInterval(null, TERM_START), EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("authorized_period is required");
		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), new DateTimeInterval(31_536_000L, TERM_START), null)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("expires_at is required");
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.save(any(AuthorizationEntity.class));
	}

	@Test
	void aTermEndingAfterYear9999OrOverflowingIsRefused() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();
		long lastSecondOf9999 = 253_402_300_799L;

		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), new DateTimeInterval(Long.MAX_VALUE, TERM_START), EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("authorized_period is out of range");
		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), new DateTimeInterval(lastSecondOf9999 - TERM_START + 1, TERM_START),
				EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("authorized_period is out of range");
		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), new DateTimeInterval(0L, lastSecondOf9999 + 1), EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("authorized_period is out of range");
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.save(any(AuthorizationEntity.class));
	}

	@Test
	void aTermEndingInTheLastSecondOf9999IsAccepted() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();

		service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId),
				new DateTimeInterval(3_600L, 253_402_300_799L - 3_600L), EXPIRES_AT));

		assertThat(captureSavedAuthorization().getExpiresIn()).isEqualTo(EXPIRES_AT.toEpochMilli());
	}

	@Test
	void aTermLongerThanUInt32SecondsIsRefused() {
		// espi.xsd DateTimeInterval.duration is UInt32 (#415): 4294967295 seconds at most
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();

		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), new DateTimeInterval(4_294_967_296L, TERM_START), EXPIRES_AT)))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("authorized_period is out of range");
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.save(any(AuthorizationEntity.class));
	}

	@Test
	void aTermOfExactlyUInt32MaxSecondsIsAccepted() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();

		service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId),
				new DateTimeInterval(4_294_967_295L, TERM_START), EXPIRES_AT));

		assertThat(captureSavedAuthorization().getAuthorizedPeriod())
				.extracting(DateTimeInterval::getDuration, DateTimeInterval::getStart)
				.containsExactly(4_294_967_295L, TERM_START);
	}

	@Test
	void clampToTerm_neverThrowsOnATermWhoseEndOverflows() {
		// Unreachable through provisioning (refused above), but a stored row is not trusted: no overflow, no throw
		assertThat(SubscriptionProvisioningServiceImpl.clampToTerm(EXPIRES_AT,
				new DateTimeInterval(Long.MAX_VALUE, TERM_START))).isEqualTo(EXPIRES_AT);
		assertThat(SubscriptionProvisioningServiceImpl.clampToTerm(EXPIRES_AT,
				new DateTimeInterval(Long.MAX_VALUE / 2, Long.MAX_VALUE / 2))).isEqualTo(EXPIRES_AT);
	}

	@Test
	void recordTokenRefresh_ofAStoredTermWhoseEndOverflows_returnsFalseAndChangesNothing() {
		AuthorizationEntity grant = provisionedGrant();
		grant.setAuthorizedPeriod(new DateTimeInterval(Long.MAX_VALUE, TERM_START));

		assertThat(service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW)).isFalse();
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void aReplayExtendsTheExpiryThroughTheAtomicUpdateAndNeverWritesTheLoadedEntity() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();
		service.provisionFromGrant(command(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId)));
		AuthorizationEntity persisted = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(persisted));

		service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId),
				new DateTimeInterval(31_536_000L, TERM_START), EXPIRES_AT.plusSeconds(3600)));

		org.mockito.Mockito.verify(authorizationRepository).extendCustomerGrantExpiry(CORRELATION_ID,
				EXPIRES_AT.plusSeconds(3600).toEpochMilli());
		assertThat(persisted.getExpiresIn()).isEqualTo(EXPIRES_AT.toEpochMilli());
	}

	@Test
	void aReplayWithAnExpiryBeyondTheTermIsClampedToTheTermsEnd() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();
		service.provisionFromGrant(command(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId)));
		AuthorizationEntity persisted = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(persisted));

		service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId),
				new DateTimeInterval(31_536_000L, TERM_START), Instant.ofEpochSecond(TERM_START + 40_000_000L)));

		org.mockito.Mockito.verify(authorizationRepository).extendCustomerGrantExpiry(CORRELATION_ID,
				(TERM_START + 31_536_000L) * 1000L);
	}

	@Test
	void aNewGrantWithAnExpiryBeyondTheTermIsStoredClampedToTheTermsEnd() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();

		service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId),
				new DateTimeInterval(31_536_000L, TERM_START), Instant.ofEpochSecond(TERM_START + 40_000_000L)));

		assertThat(captureSavedAuthorization().getExpiresIn()).isEqualTo((TERM_START + 31_536_000L) * 1000L);
	}

	@Test
	void aReplayWithAnotherTermIsRefusedAndChangesNothing() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();
		service.provisionFromGrant(command(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId)));
		AuthorizationEntity persisted = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(persisted));

		assertThatThrownBy(() -> service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15",
				CUSTOMER_ID, List.of(upId), new DateTimeInterval(0L, TERM_START), EXPIRES_AT.plusSeconds(3600))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("correlation_id is already bound to another grant");
		assertThat(persisted.getExpiresIn()).isEqualTo(EXPIRES_AT.toEpochMilli());
	}

	// --- recordTokenRefresh (#415) ---------------------------------------------------------------------------

	private static final Instant REFRESH_NOW = Instant.ofEpochSecond(TERM_START + 100);

	/** A provisioned grant the AS has completed (activated). */
	private AuthorizationEntity provisionedGrant() {
		AuthorizationEntity persisted = pendingGrant();
		persisted.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		return persisted;
	}

	/** A provisioned grant whose first token the AS has not yet saved. */
	private AuthorizationEntity pendingGrant() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();
		service.provisionFromGrant(command(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId)));
		AuthorizationEntity persisted = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(persisted));
		return persisted;
	}

	@Test
	void recordTokenRefresh_ofAPendingGrantInsideItsTerm_activatesItThenExtendsTheExpiry() {
		AuthorizationEntity grant = pendingGrant();
		when(authorizationRepository.activatePendingCustomerGrant(CORRELATION_ID)).thenReturn(1);
		when(authorizationRepository.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(1);

		boolean recorded = service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW);

		assertThat(recorded).isTrue();
		org.mockito.InOrder order = org.mockito.Mockito.inOrder(authorizationRepository);
		order.verify(authorizationRepository).activatePendingCustomerGrant(CORRELATION_ID);
		order.verify(authorizationRepository).extendCustomerGrantExpiry(CORRELATION_ID,
				EXPIRES_AT.plusSeconds(3600).toEpochMilli());
		assertThat(grant.getStatus()).isEqualTo(AuthorizationEntity.STATUS_PENDING); // the entity is not touched
	}

	@Test
	void recordTokenRefresh_ofAPendingGrantRevokedMeanwhile_returnsFalse() {
		pendingGrant();
		when(authorizationRepository.activatePendingCustomerGrant(CORRELATION_ID)).thenReturn(0);
		when(authorizationRepository.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(0);

		assertThat(service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW)).isFalse();
	}

	@Test
	void recordTokenRefresh_ofAPendingGrantOutsideItsTerm_returnsFalseAndActivatesNothing() {
		pendingGrant();

		assertThat(service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600),
				Instant.ofEpochSecond(TERM_START + 31_536_000L))).isFalse();
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.activatePendingCustomerGrant(anyString());
	}

	@Test
	void recordTokenRefresh_ofAnActiveGrant_neverCallsActivation() {
		provisionedGrant();
		when(authorizationRepository.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(1);

		assertThat(service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW)).isTrue();
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.activatePendingCustomerGrant(anyString());
	}

	// --- activateCustomerGrant (#415) -------------------------------------------------------------------------

	@Test
	void activateCustomerGrant_ofAPendingGrant_usesTheAtomicUpdate() {
		AuthorizationEntity grant = pendingGrant();
		when(authorizationRepository.activatePendingCustomerGrant(CORRELATION_ID)).thenReturn(1);

		assertThat(service.activateCustomerGrant(CORRELATION_ID)).isTrue();
		assertThat(grant.getStatus()).isEqualTo(AuthorizationEntity.STATUS_PENDING); // never the loaded entity
	}

	@Test
	void activateCustomerGrant_ofAnAlreadyActiveGrant_isSuccess() {
		provisionedGrant();
		when(authorizationRepository.activatePendingCustomerGrant(CORRELATION_ID)).thenReturn(0);

		assertThat(service.activateCustomerGrant(CORRELATION_ID)).isTrue();
	}

	@Test
	void activateCustomerGrant_ofAnActiveGrantWhoseAccessTokenExpired_isStillSuccess() {
		AuthorizationEntity grant = provisionedGrant();
		grant.setExpiresIn(1L); // A′: the stored expiry never decides
		when(authorizationRepository.activatePendingCustomerGrant(CORRELATION_ID)).thenReturn(0);

		assertThat(service.activateCustomerGrant(CORRELATION_ID)).isTrue();
	}

	@Test
	void activateCustomerGrant_ofARevokedGrant_returnsFalse() {
		AuthorizationEntity grant = pendingGrant();
		grant.setStatus(AuthorizationEntity.STATUS_REVOKED);
		when(authorizationRepository.activatePendingCustomerGrant(CORRELATION_ID)).thenReturn(0);

		assertThat(service.activateCustomerGrant(CORRELATION_ID)).isFalse();
	}

	@Test
	void activateCustomerGrant_ofAClientAuthorizationOrAnUnknownId_returnsFalse() {
		AuthorizationEntity grant = provisionedGrant();
		grant.setRetailCustomer(null);
		when(authorizationRepository.findByCorrelationId("nope")).thenReturn(Optional.empty());

		assertThat(service.activateCustomerGrant(CORRELATION_ID)).isFalse();
		assertThat(service.activateCustomerGrant("nope")).isFalse();
		assertThat(service.activateCustomerGrant(null)).isFalse();
	}

	// --- revokeCustomerGrant (#429) ---------------------------------------------------------------------------

	@Test
	void revokeCustomerGrant_ofANullOrBlankId_returnsFalseWithoutTouchingTheRepository() {
		assertThat(service.revokeCustomerGrant(null)).isFalse();
		assertThat(service.revokeCustomerGrant("")).isFalse();
		assertThat(service.revokeCustomerGrant("  ")).isFalse();
		org.mockito.Mockito.verifyNoInteractions(authorizationRepository);
	}

	@Test
	void revokeCustomerGrant_whenTheAtomicUpdateRevokedIt_returnsTrue() {
		when(authorizationRepository.revokeCustomerGrant(CORRELATION_ID)).thenReturn(1);

		assertThat(service.revokeCustomerGrant(CORRELATION_ID)).isTrue();
	}

	@Test
	void revokeCustomerGrant_ofAnAlreadyRevokedOrExpiredCustomerGrant_isSuccess() {
		AuthorizationEntity grant = provisionedGrant();
		when(authorizationRepository.revokeCustomerGrant(CORRELATION_ID)).thenReturn(0);

		grant.setStatus(AuthorizationEntity.STATUS_REVOKED);
		assertThat(service.revokeCustomerGrant(CORRELATION_ID)).isTrue();
		grant.setStatus(AuthorizationEntity.STATUS_EXPIRED);
		assertThat(service.revokeCustomerGrant(CORRELATION_ID)).isTrue();
	}

	@Test
	void revokeCustomerGrant_ofAClientAuthorizationOrAnUnknownId_returnsFalse() {
		AuthorizationEntity grant = provisionedGrant();
		grant.setStatus(AuthorizationEntity.STATUS_REVOKED);
		grant.setRetailCustomer(null);
		when(authorizationRepository.revokeCustomerGrant(anyString())).thenReturn(0);
		when(authorizationRepository.findByCorrelationId("nope")).thenReturn(Optional.empty());

		assertThat(service.revokeCustomerGrant(CORRELATION_ID)).isFalse();
		assertThat(service.revokeCustomerGrant("nope")).isFalse();
	}

	@Test
	void revokeCustomerGrant_ofAnActiveGrantTheUpdateMissed_returnsFalse() {
		provisionedGrant();
		when(authorizationRepository.revokeCustomerGrant(CORRELATION_ID)).thenReturn(0);

		assertThat(service.revokeCustomerGrant(CORRELATION_ID)).isFalse();
	}

	@Test
	void recordTokenRefresh_ofALiveGrant_usesTheAtomicUpdateAndNeverWritesTheLoadedEntity() {
		AuthorizationEntity grant = provisionedGrant();
		when(authorizationRepository.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(1);

		boolean recorded = service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW);

		assertThat(recorded).isTrue();
		org.mockito.Mockito.verify(authorizationRepository).extendCustomerGrantExpiry(CORRELATION_ID,
				EXPIRES_AT.plusSeconds(3600).toEpochMilli());
		assertThat(grant.getExpiresIn()).isEqualTo(EXPIRES_AT.toEpochMilli()); // the entity is not touched
	}

	@Test
	void recordTokenRefresh_whenTheUpdateFindsNoLiveGrant_returnsFalse() {
		provisionedGrant(); // revoked between the read and the update
		when(authorizationRepository.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(0);

		assertThat(service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW)).isFalse();
	}

	@Test
	void recordTokenRefresh_withAnExpiryBeyondTheTerm_isClampedToTheTermsEndNotRefused() {
		provisionedGrant();
		when(authorizationRepository.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(1);

		boolean recorded = service.recordTokenRefresh(CORRELATION_ID,
				Instant.ofEpochSecond(TERM_START + 40_000_000L), REFRESH_NOW);

		assertThat(recorded).isTrue();
		org.mockito.Mockito.verify(authorizationRepository).extendCustomerGrantExpiry(CORRELATION_ID,
				(TERM_START + 31_536_000L) * 1000L);
	}

	@Test
	void recordTokenRefresh_ofAnUnknownCorrelationId_returnsFalse() {
		when(authorizationRepository.findByCorrelationId("nope")).thenReturn(Optional.empty());

		assertThat(service.recordTokenRefresh("nope", EXPIRES_AT, REFRESH_NOW)).isFalse();
	}

	@Test
	void recordTokenRefresh_ofAClientAuthorizationWithNoRetailCustomer_returnsFalseAndChangesNothing() {
		AuthorizationEntity grant = provisionedGrant();
		grant.setRetailCustomer(null);

		boolean recorded = service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW);

		assertThat(recorded).isFalse();
		assertThat(grant.getExpiresIn()).isEqualTo(EXPIRES_AT.toEpochMilli());
	}

	@Test
	void recordTokenRefresh_ofAGrantThatIsNotActive_returnsFalseAndChangesNothing() {
		AuthorizationEntity grant = provisionedGrant();
		grant.setStatus(AuthorizationEntity.STATUS_REVOKED);

		boolean recorded = service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), REFRESH_NOW);

		assertThat(recorded).isFalse();
		assertThat(grant.getExpiresIn()).isEqualTo(EXPIRES_AT.toEpochMilli());
	}

	@Test
	void recordTokenRefresh_outsideTheTerm_returnsFalseAndChangesNothing() {
		AuthorizationEntity grant = provisionedGrant();
		Instant afterTheTerm = Instant.ofEpochSecond(TERM_START + 31_536_000L);
		Instant beforeTheTerm = Instant.ofEpochSecond(TERM_START - 1);

		assertThat(service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), afterTheTerm)).isFalse();
		assertThat(service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600), beforeTheTerm)).isFalse();
		assertThat(grant.getExpiresIn()).isEqualTo(EXPIRES_AT.toEpochMilli());
		org.mockito.Mockito.verify(authorizationRepository, org.mockito.Mockito.never())
				.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void recordTokenRefresh_ofANoEndGrant_isAcceptedLongAfterTheStart() {
		UUID upId = stubUsagePoint(customer);
		stubGrantParties();
		service.provisionFromGrant(commandWith(CORRELATION_ID, CLIENT_ID, "FB=4_5_15", CUSTOMER_ID, List.of(upId),
				new DateTimeInterval(0L, TERM_START), EXPIRES_AT));
		AuthorizationEntity grant = captureSavedAuthorization();
		when(authorizationRepository.findByCorrelationId(CORRELATION_ID)).thenReturn(Optional.of(grant));

		when(authorizationRepository.extendCustomerGrantExpiry(anyString(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(1);

		boolean recorded = service.recordTokenRefresh(CORRELATION_ID, EXPIRES_AT.plusSeconds(3600),
				Instant.ofEpochSecond(TERM_START + 400_000_000L));

		assertThat(recorded).isTrue();
		org.mockito.Mockito.verify(authorizationRepository).extendCustomerGrantExpiry(CORRELATION_ID,
				EXPIRES_AT.plusSeconds(3600).toEpochMilli()); // no end: nothing to clamp to
	}

	private UUID stubUsagePoint(RetailCustomerEntity owner) {
		UUID upId = UUID.randomUUID();
		UsagePointEntity up = new UsagePointEntity();
		up.setId(upId);
		up.setRetailCustomer(owner);
		when(usagePointRepository.findById(upId)).thenReturn(Optional.of(up));
		return upId;
	}

	private AuthorizationEntity captureSavedAuthorization() {
		ArgumentCaptor<AuthorizationEntity> captor = ArgumentCaptor.forClass(AuthorizationEntity.class);
		org.mockito.Mockito.verify(authorizationRepository).save(captor.capture());
		return captor.getValue();
	}
}
