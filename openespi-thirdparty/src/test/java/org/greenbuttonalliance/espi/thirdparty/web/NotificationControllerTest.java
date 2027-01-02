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
import org.greenbuttonalliance.espi.thirdparty.notification.NotificationTargets;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionClient;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionFetchService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Third Party's notification endpoint (GHSA-4jh5-c6xr-c68p): unauthenticated, as ESPI requires, it records only
 * URIs the Third Party stored itself, and fetches nothing (#400). The stored rows are real (H2); the BatchList store
 * is mocked, and so are the fetch service and the Data Custodian client, to show that neither is ever called.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Third Party notification endpoint (GHSA-4jh5-c6xr-c68p)")
class NotificationControllerTest {

	private static final String R = "https://dc.example/DataCustodian/espi/1_1/resource";
	private static final String LONG_HOST = "https://greenbutton.utility.example/DataCustodian/espi/1_1/resource";
	private static final String CUSTOMER = "notified-customer";
	private static final String WINDOW = "?published-min=2025-01-01T00:00:00Z&published-max=2025-02-01T00:00:00Z";
	private static final UUID CUSTOMER_AUTH = UUID.fromString("6f1d0a52-3b7e-5c49-9a2d-4e8f7b1c0d63");
	private static final UUID BULK_AUTH = UUID.fromString("7a2e1b63-4c8f-5d5a-8b3e-5f907c2d1e74");
	private static final UUID REVOKED_AUTH = UUID.fromString("8b3f2c74-5d90-5e6b-9c4f-60a18d3e2f85");
	private static final UUID APPLICATION = UUID.fromString("9c4031a5-6ea1-5f7c-8d50-71b29e4f3096");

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

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private SubscriptionFetchService fetchService;

	@MockitoBean
	private SubscriptionClient subscriptionClient;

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
				+ Arrays.stream(resources).map(r -> "<resources>" + r.replace("&", "&amp;") + "</resources>")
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
	@DisplayName("a customer's Batch/Subscription (with the DC's time window) is recorded as the stored URI, and nothing is fetched")
	void recordsACustomersSubscription() throws Exception {
		notify(batchList(SUBSCRIPTION + WINDOW)).andExpect(status().isOk());

		assertThat(savedBatchList()).containsExactly(SUBSCRIPTION);
		verifyNoInteractions(fetchService, subscriptionClient);
	}

	@Test
	@DisplayName("every kind a Data Custodian can notify is accepted and recorded, in the order notified; none is fetched")
	void recordsEveryKind() throws Exception {
		notify(batchList(REGISTRATION, AUTHORIZATION, SUBSCRIPTION, RETAIL_CUSTOMER, BULK, BULK_CUSTOMER, BULK_AUTHORIZATION))
				.andExpect(status().isOk());

		assertThat(savedBatchList()).containsExactly(REGISTRATION, AUTHORIZATION, SUBSCRIPTION, RETAIL_CUSTOMER, BULK,
				BULK_CUSTOMER, BULK_AUTHORIZATION);
		verifyNoInteractions(fetchService, subscriptionClient);
	}

	@Test
	@DisplayName("a stored token that cannot be decrypted loses nobody's notification: the tokens are not read (#453)")
	void anUnreadableTokenLosesNoNotification() throws Exception {
		jdbcTemplate.update("UPDATE authorizations SET access_token = 'damaged' WHERE id = ?", BULK_AUTH.toString());

		notify(batchList(SUBSCRIPTION, BULK, RETAIL_CUSTOMER)).andExpect(status().isOk());

		assertThat(savedBatchList()).containsExactly(SUBSCRIPTION, BULK, RETAIL_CUSTOMER);
	}

	@Test
	@DisplayName("a stored URI in another case is ignored end to end (the check against a case-insensitive collation is in NotificationTargetsTest)")
	void ignoresAStoredUriInAnotherCase() throws Exception {
		notify(batchList(SUBSCRIPTION.replace("/Batch/Subscription/", "/BATCH/SUBSCRIPTION/"), BULK.toUpperCase(),
				REGISTRATION.replace("ApplicationInformation", "applicationinformation")))
				.andExpect(status().isOk());

		verifyNoInteractions(batchListService, fetchService, subscriptionClient);
	}

	@Test
	@DisplayName("a BatchList that cannot be saved is logged, and the answer is still 200")
	void aFailedSaveStillAnswers200() throws Exception {
		when(batchListService.save(any())).thenThrow(new DataAccessResourceFailureException("no connection"));

		notify(batchList(SUBSCRIPTION)).andExpect(status().isOk());

		verify(batchListService).save(any());
		verifyNoInteractions(fetchService, subscriptionClient);
	}

	@Test
	@DisplayName("a URI the Third Party did not store, or of a revoked Authorization, is never recorded or fetched, and the answer is still 200")
	void ignoresAnUnknownUri() throws Exception {
		notify(batchList("http://169.254.169.254/latest/meta-data/",
				"https://attacker.example/espi/1_1/resource/Batch/Subscription/1d6e5f37-8a9b-5c0d-9e1f-2a3b4c5d6e7f",
				SUBSCRIPTION + "/extra",
				R + "/Batch/Subscription/%",
				REVOKED_SUBSCRIPTION))
				.andExpect(status().isOk());

		verifyNoInteractions(batchListService, fetchService, subscriptionClient);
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

		verifyNoInteractions(batchListService, fetchService, subscriptionClient);
	}

	@Test
	@DisplayName("a body over 2 MiB is refused with 413")
	void refusesALargeBody() throws Exception {
		notify(batchList(SUBSCRIPTION) + " ".repeat(NotificationController.MAX_BODY_BYTES))
				.andExpect(status().is(413));

		verifyNoInteractions(batchListService, fetchService, subscriptionClient);
	}

	@Test
	@DisplayName("more than 5000 distinct URIs are refused; 5000 that each carry the time window fit the body cap and are matched; repeats count once")
	void capsTheUrisPerNotification() throws Exception {
		String[] tooMany = IntStream.rangeClosed(0, NotificationController.MAX_RESOURCES)
				.mapToObj(i -> R + "/Batch/Subscription/" + TestAccounts.IDS.authorizationId("notification-cap-" + i))
				.toArray(String[]::new);
		notify(batchList(tooMany)).andExpect(status().isBadRequest());
		verifyNoInteractions(batchListService);

		// the most a notification may name, each on a longer (realistic) host with a query, the stored Subscription
		// last: more than 1 MiB, within the cap, and every query batch is looked up
		String[] full = IntStream.range(0, NotificationController.MAX_RESOURCES)
				.mapToObj(i -> LONG_HOST + "/Batch/Subscription/" + TestAccounts.IDS.authorizationId("notification-full-" + i) + WINDOW)
				.toArray(String[]::new);
		full[full.length - 1] = SUBSCRIPTION + WINDOW;
		assertThat(batchList(full).length()).isGreaterThan(1024 * 1024).isLessThan(NotificationController.MAX_BODY_BYTES);
		notify(batchList(full)).andExpect(status().isOk());
		assertThat(savedBatchList()).containsExactly(SUBSCRIPTION);

		Mockito.clearInvocations(batchListService);
		String[] repeats = IntStream.range(0, 150)
				.mapToObj(i -> i % 2 == 0 ? SUBSCRIPTION : " " + SUBSCRIPTION + WINDOW)
				.toArray(String[]::new);
		notify(batchList(repeats)).andExpect(status().isOk());
		assertThat(savedBatchList()).containsExactly(SUBSCRIPTION);
		verifyNoInteractions(fetchService, subscriptionClient);
	}

	@Test
	@DisplayName("the endpoint can only parse, match and record: its only collaborators are the BatchList store and the stored-URI matcher, so no HTTP client can reach it")
	void hasNoWayToFetch() {
		assertThat(NotificationController.class.getDeclaredConstructors()).singleElement()
				.extracting(Constructor::getParameterTypes)
				.isEqualTo(new Class<?>[]{BatchListService.class, NotificationTargets.class});
		assertThat(Arrays.stream(NotificationController.class.getDeclaredFields())
				.filter(field -> !Modifier.isStatic(field.getModifiers())).map(Field::getType))
				.containsExactlyInAnyOrder(BatchListService.class, NotificationTargets.class);
	}
}
