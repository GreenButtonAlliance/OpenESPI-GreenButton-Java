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
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.thirdparty.TestAccounts;
import org.greenbuttonalliance.espi.thirdparty.oauth.DataCustodianRegistrations;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionClient;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionFeedFetchRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A notification arrives with no signed-in user (GHSA-4jh5-c6xr-c68p): the real fetch path, on the notification
 * fetcher's own thread with no web request, must still send the notified Subscription's own customer's stored token,
 * and save what came back. Only the HTTP call is mocked.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Notification fetch uses the notified customer's own token (GHSA-4jh5-c6xr-c68p)")
class NotificationFetchTokenTest {

	private static final String CUSTOMER = "notified-token-customer";
	private static final UUID AUTH_ID = UUID.fromString("62b3a482-df00-5152-a364-7f8091a2b3c4");
	private static final String SUBSCRIPTION =
			"https://dc.example/DataCustodian/espi/1_1/resource/Batch/Subscription/73c4b593-e011-5263-b475-8091a2b3c4d5";
	private static final String TOKEN = "notified-customer-access-token-0123456789";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private AuthorizationRepository authorizations;

	@Autowired
	private RetailCustomerRepository customers;

	@Autowired
	private SubscriptionFeedFetchRepository fetches;

	@MockitoBean
	private SubscriptionClient client;

	@BeforeEach
	void setUp() {
		RetailCustomerEntity customer = customers.save(TestAccounts.account(CUSTOMER, "Notified", "Customer",
				RetailCustomerEntity.ROLE_USER));
		AuthorizationEntity authorization = new AuthorizationEntity();
		authorization.setId(AUTH_ID);
		authorization.setRetailCustomer(customer);
		authorization.setGrantType(GrantType.AUTHORIZATION_CODE);
		authorization.setClientRegistrationId(DataCustodianRegistrations.MONTHLY);
		authorization.setResourceURI(SUBSCRIPTION);
		authorization.setScope("FB=4_5_15_16;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000");
		authorization.setAccessToken(TOKEN);
		authorization.activate();
		authorizations.save(authorization);
		when(client.get(any(), any(), any())).thenReturn(
				new SubscriptionClient.Response(404, "not here".getBytes(StandardCharsets.UTF_8)));
	}

	@AfterEach
	void cleanUp() {
		fetches.findAllByAuthorizationIdOrderByFetchedAtDesc(AUTH_ID).forEach(f -> fetches.deleteById(f.id()));
		authorizations.deleteById(AUTH_ID);
		customers.findByUsername(CUSTOMER).ifPresent(customers::delete);
	}

	@Test
	@DisplayName("the stored token of the Subscription's customer is sent, and the answer is saved")
	void sendsTheCustomersOwnToken() throws Exception {
		mockMvc.perform(post("/espi/1_1/Notification").contentType(MediaType.APPLICATION_XML)
						.content("<BatchList xmlns=\"http://naesb.org/espi\"><resources>" + SUBSCRIPTION
								+ "</resources></BatchList>"))
				.andExpect(status().isOk());

		// the fetch runs after the answer, on the notification fetcher's thread
		verify(client, timeout(5000)).get(eq(SUBSCRIPTION), eq(TOKEN), any());
		List<SubscriptionFeedFetchRepository.FetchSummary> saved = List.of();
		for (long deadline = System.nanoTime() + 5_000_000_000L; saved.isEmpty() && System.nanoTime() < deadline; ) {
			Thread.sleep(50);
			saved = fetches.findAllByAuthorizationIdOrderByFetchedAtDesc(AUTH_ID);
		}
		assertThat(saved).singleElement()
				.extracting(SubscriptionFeedFetchRepository.FetchSummary::httpStatus).isEqualTo(404);
	}
}
