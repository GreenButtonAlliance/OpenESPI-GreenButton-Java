/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.thirdparty.web;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.BatchListEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.service.BatchListService;
import org.greenbuttonalliance.espi.thirdparty.TestAccounts;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionFetchService;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionFetchService.FetchOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Third Party's notification endpoint (GHSA-4jh5-c6xr-c68p): unauthenticated, as ESPI requires, it acts only on
 * URIs the Third Party stored itself and fetches only a customer's Batch/Subscription, with that customer's token,
 * after answering. The stored rows are real (H2); the fetch and the BatchList store are mocked. The minimum interval
 * between notified fetches is off here, so each test's fetch runs ({@code NotificationFetcherTest} covers it).
 */
@SpringBootTest(properties = "espi.thirdparty.notification.min-interval=0s")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Third Party notification endpoint (GHSA-4jh5-c6xr-c68p)")
class NotificationControllerTest {

	private static final String R = "https://dc.example/DataCustodian/espi/1_1/resource";
	private static final String CUSTOMER = "notified-customer";
	private static final UUID CUSTOMER_AUTH = UUID.fromString("6f1d0a52-3b7e-5c49-9a2d-4e8f7b1c0d63");
	private static final UUID BULK_AUTH = UUID.fromString("7a2e1b63-4c8f-5d5a-8b3e-5f907c2d1e74");
	private static final UUID REVOKED_AUTH = UUID.fromString("8b3f2c74-5d90-5e6b-9c4f-60a18d3e2f85");
	private static final UUID APPLICATION = UUID.fromString("9c4031a5-6ea1-5f7c-8d50-71b29e4f3096");
	private static final UUID FETCH_ID = UUID.fromString("a1b2c3d4-e5f6-5718-8a9b-0c1d2e3f4a5b");

	private static final String SUBSCRIPTION = R + "/Batch/Subscription/1d6e5f37-8a9b-5c0d-9e1f-2a3b4c5d6e7f";
	private static final String RETAIL_CUSTOMER = R + "/Batch/RetailCustomer/2e7f6048-9bac-5d1e-8f20-3b4c5d6e7f80";
	private static final String AUTHORIZATION = R + "/Authorization/" + CUSTOMER_AUTH;
	private static final String BULK = R + "/Batch/Bulk/3f807159-acbd-5e2f-9031-4c5d6e7f8091";
	private static final String BULK_CUSTOMER = R + "/Batch/Bulk/40918260-bdce-5f30-8142-5d6e7f8091a2";
	private static final String BULK_AUTHORIZATION = R + "/Authorization/" + BULK_AUTH;
	private static final String REGISTRATION = R + "/ApplicationInformation/" + APPLICATION;
	private static final String REVOKED_SUBSCRIPTION = R + "/Batch/Subscription/51a29371-cedf-5041-9253-6e7f8091a2b3";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private AuthorizationRepository authorizations;

	@Autowired
	private RetailCustomerRepository customers;

	@Autowired
	private ApplicationInformationRepository applications;

	@MockitoBean
	private SubscriptionFetchService fetchService;

	@MockitoBean
	private BatchListService batchListService;

	@BeforeEach
	void setUp() {
		RetailCustomerEntity customer = customers.save(TestAccounts.account(CUSTOMER, "Notified", "Customer",
				RetailCustomerEntity.ROLE_USER));
		authorizations.save(authorization(CUSTOMER_AUTH, customer, GrantType.AUTHORIZATION_CODE,
				SUBSCRIPTION, RETAIL_CUSTOMER, AUTHORIZATION, true));
		authorizations.save(authorization(BULK_AUTH, null, GrantType.CLIENT_CREDENTIALS,
				BULK, BULK_CUSTOMER, BULK_AUTHORIZATION, true));
		authorizations.save(authorization(REVOKED_AUTH, customer, GrantType.AUTHORIZATION_CODE,
				REVOKED_SUBSCRIPTION, null, null, false));
		ApplicationInformationEntity application = new ApplicationInformationEntity();
		application.setId(APPLICATION);
		application.setClientId("notification-test-client");
		application.setRegistrationClientUri(REGISTRATION);
		applications.save(application);
		when(fetchService.fetchIfIdle(any(), any())).thenReturn(Optional.of(new FetchOutcome.Saved(FETCH_ID)));
	}

	@AfterEach
	void cleanUp() {
		List.of(CUSTOMER_AUTH, BULK_AUTH, REVOKED_AUTH).forEach(authorizations::deleteById);
		applications.deleteById(APPLICATION);
		customers.findByUsername(CUSTOMER).ifPresent(customers::delete);
	}

	private static AuthorizationEntity authorization(UUID id, RetailCustomerEntity customer, GrantType grantType,
													 String resource, String customerResource, String authorizationUri,
													 boolean active) {
		AuthorizationEntity authorization = new AuthorizationEntity();
		authorization.setId(id);
		authorization.setRetailCustomer(customer);
		authorization.setGrantType(grantType);
		authorization.setClientRegistrationId("datacustodian-monthly");
		authorization.setResourceURI(resource);
		authorization.setCustomerResourceURI(customerResource);
		authorization.setAuthorizationURI(authorizationUri);
		authorization.setAccessToken("notification-test-token-" + id);
		if (active) {
			authorization.activate();
		} else {
			authorization.revoke();
		}
		return authorization;
	}

	private static String batchList(String... resources) {
		return "<BatchList xmlns=\"http://naesb.org/espi\">"
				+ java.util.Arrays.stream(resources).map(r -> "<resources>" + r.replace("&", "&amp;") + "</resources>")
				.collect(Collectors.joining())
				+ "</BatchList>";
	}

	/** No session, no user, no CSRF token: as a Data Custodian sends it. */
	private ResultActions notify(String body) throws Exception {
		return mockMvc.perform(post("/espi/1_1/Notification").contentType(MediaType.APPLICATION_XML).content(body));
	}

	private List<String> savedBatchList() {
		ArgumentCaptor<BatchListEntity> saved = ArgumentCaptor.forClass(BatchListEntity.class);
		verify(batchListService).save(saved.capture());
		return saved.getValue().getResources();
	}

	@Test
	@DisplayName("a customer's Batch/Subscription (with the DC's time window) is recorded and fetched with that customer's token")
	void fetchesACustomersSubscription() throws Exception {
		notify(batchList(SUBSCRIPTION + "?published-min=2025-01-01T00:00:00Z&published-max=2025-02-01T00:00:00Z"))
				.andExpect(status().isOk());

		assertThat(savedBatchList()).containsExactly(SUBSCRIPTION);
		verify(fetchService, timeout(5000)).fetchIfIdle(CUSTOMER_AUTH, CUSTOMER);
	}

	@Test
	@DisplayName("every kind a Data Custodian can notify is accepted and recorded; only the customer's Subscription is fetched")
	void acceptsEveryKindAndFetchesOnlyTheSubscription() throws Exception {
		notify(batchList(REGISTRATION, AUTHORIZATION, SUBSCRIPTION, RETAIL_CUSTOMER, BULK, BULK_CUSTOMER, BULK_AUTHORIZATION))
				.andExpect(status().isOk());

		assertThat(savedBatchList()).containsExactly(REGISTRATION, AUTHORIZATION, SUBSCRIPTION, RETAIL_CUSTOMER, BULK,
				BULK_CUSTOMER, BULK_AUTHORIZATION);
		verify(fetchService, timeout(5000)).fetchIfIdle(CUSTOMER_AUTH, CUSTOMER);
		verify(fetchService, after(300)).fetchIfIdle(any(), any());
	}

	@Test
	@DisplayName("a stored URI in another case is not the stored URI: an exact comparison, whatever the database's collation")
	void anotherCaseIsNotAMatch() throws Exception {
		notify(batchList(SUBSCRIPTION.replace("/Batch/Subscription/", "/BATCH/SUBSCRIPTION/"), BULK.toUpperCase(),
				REGISTRATION.replace("ApplicationInformation", "applicationinformation")))
				.andExpect(status().isOk());

		verify(fetchService, after(300).never()).fetchIfIdle(any(), any());
		verifyNoInteractions(batchListService);
	}

	@Test
	@DisplayName("a BatchList that cannot be saved is logged, and the Subscription is still fetched")
	void aFailedSaveStillFetches() throws Exception {
		when(batchListService.save(any())).thenThrow(new DataAccessResourceFailureException("no connection"));

		notify(batchList(SUBSCRIPTION)).andExpect(status().isOk());

		verify(fetchService, timeout(5000)).fetchIfIdle(CUSTOMER_AUTH, CUSTOMER);
	}

	@Test
	@DisplayName("a URI the Third Party did not store is never fetched or recorded, and the answer is still 200")
	void ignoresAnUnknownUri() throws Exception {
		notify(batchList("http://169.254.169.254/latest/meta-data/",
				"https://attacker.example/espi/1_1/resource/Batch/Subscription/1d6e5f37-8a9b-5c0d-9e1f-2a3b4c5d6e7f",
				SUBSCRIPTION + "/extra",
				R + "/Batch/Subscription/%",
				REVOKED_SUBSCRIPTION))
				.andExpect(status().isOk());

		verify(fetchService, after(300).never()).fetchIfIdle(any(), any());
		verifyNoInteractions(batchListService);
	}

	@Test
	@DisplayName("a Bulk Batch/Subscription is recorded, never fetched with a customer's token")
	void neverFetchesBulkWithACustomerToken() throws Exception {
		notify(batchList(BULK)).andExpect(status().isOk());

		assertThat(savedBatchList()).containsExactly(BULK);
		verify(fetchService, after(300).never()).fetchIfIdle(any(), any());
	}

	@Test
	@DisplayName("a document with a DOCTYPE, another root element, or no XML is refused with 400")
	void refusesWhatIsNotABatchList() throws Exception {
		notify("<?xml version=\"1.0\"?><!DOCTYPE BatchList [<!ENTITY x \"" + SUBSCRIPTION + "\">]>"
				+ "<BatchList xmlns=\"http://naesb.org/espi\"><resources>&x;</resources></BatchList>")
				.andExpect(status().isBadRequest());
		notify("<feed xmlns=\"http://naesb.org/espi\"><resources>" + SUBSCRIPTION + "</resources></feed>")
				.andExpect(status().isBadRequest());
		notify("not xml").andExpect(status().isBadRequest());

		verifyNoInteractions(fetchService, batchListService);
	}

	@Test
	@DisplayName("a body over 1 MiB is refused with 413")
	void refusesALargeBody() throws Exception {
		notify(batchList(SUBSCRIPTION) + " ".repeat(NotificationController.MAX_BODY_BYTES))
				.andExpect(status().is(413));

		verifyNoInteractions(fetchService, batchListService);
	}

	@Test
	@DisplayName("more than 5000 distinct URIs are refused; up to 5000 are matched; repeats count once and are fetched once")
	void capsTheUrisPerNotification() throws Exception {
		String[] tooMany = IntStream.rangeClosed(0, NotificationController.MAX_RESOURCES)
				.mapToObj(i -> R + "/Batch/Subscription/" + TestAccounts.IDS.authorizationId("notification-cap-" + i))
				.toArray(String[]::new);
		notify(batchList(tooMany)).andExpect(status().isBadRequest());
		verifyNoInteractions(fetchService, batchListService);

		// the most a notification may name, with the stored Subscription last: every query batch is looked up
		String[] full = java.util.Arrays.copyOf(tooMany, NotificationController.MAX_RESOURCES);
		full[full.length - 1] = SUBSCRIPTION;
		notify(batchList(full)).andExpect(status().isOk());
		assertThat(savedBatchList()).containsExactly(SUBSCRIPTION);
		verify(fetchService, timeout(5000)).fetchIfIdle(CUSTOMER_AUTH, CUSTOMER);

		org.mockito.Mockito.clearInvocations(fetchService, batchListService);
		String[] repeats = IntStream.range(0, 150)
				.mapToObj(i -> i % 2 == 0 ? SUBSCRIPTION : " " + SUBSCRIPTION + "?published-min=2025-01-01T00:00:00Z")
				.toArray(String[]::new);
		notify(batchList(repeats)).andExpect(status().isOk());
		assertThat(savedBatchList()).containsExactly(SUBSCRIPTION);
		verify(fetchService, timeout(5000)).fetchIfIdle(CUSTOMER_AUTH, CUSTOMER);
		verify(fetchService, after(300)).fetchIfIdle(any(), any());
	}

	@Test
	@DisplayName("a fetch that fails does not change the answer")
	void aFailedFetchStillAnswers200() throws Exception {
		when(fetchService.fetchIfIdle(any(), any())).thenThrow(new IllegalStateException("boom"));

		notify(batchList(SUBSCRIPTION)).andExpect(status().isOk());
		verify(fetchService, timeout(5000)).fetchIfIdle(CUSTOMER_AUTH, CUSTOMER);
	}
}
