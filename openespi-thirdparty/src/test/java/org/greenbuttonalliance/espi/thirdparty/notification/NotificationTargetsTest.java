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

package org.greenbuttonalliance.espi.thirdparty.notification;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.thirdparty.TestAccounts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NotificationTargets} (GHSA-4jh5-c6xr-c68p). The repositories here answer as MySQL's default collation does,
 * ignoring case, so only the exact comparison in Java stands between a variant of a stored URI and a match.
 */
@DisplayName("NotificationTargets: exact match against stored URIs (GHSA-4jh5-c6xr-c68p)")
class NotificationTargetsTest {

	private static final String R = "https://dc.example/DataCustodian/espi/1_1/resource";
	private static final UUID CUSTOMER_AUTH = UUID.fromString("6f1d0a52-3b7e-5c49-9a2d-4e8f7b1c0d63");
	private static final UUID BULK_AUTH = UUID.fromString("7a2e1b63-4c8f-5d5a-8b3e-5f907c2d1e74");
	private static final String SUBSCRIPTION = R + "/Batch/Subscription/1d6e5f37-8a9b-5c0d-9e1f-2a3b4c5d6e7f";
	private static final String RETAIL_CUSTOMER = R + "/Batch/RetailCustomer/2e7f6048-9bac-5d1e-8f20-3b4c5d6e7f80";
	private static final String AUTHORIZATION = R + "/Authorization/" + CUSTOMER_AUTH;
	private static final String BULK = R + "/Batch/Bulk/3f807159-acbd-5e2f-9031-4c5d6e7f8091";
	private static final String BULK_AUTHORIZATION = R + "/Authorization/" + BULK_AUTH;
	private static final String REGISTRATION = R + "/ApplicationInformation/9c4031a5-6ea1-5f7c-8d50-71b29e4f3096";

	private final AuthorizationRepository authorizations = mock(AuthorizationRepository.class);
	private final ApplicationInformationRepository applications = mock(ApplicationInformationRepository.class);
	private final NotificationTargets targets = new NotificationTargets(authorizations, applications);

	private static AuthorizationEntity customerAuthorization() {
		RetailCustomerEntity customer = new RetailCustomerEntity();
		customer.setUsername("notified-customer");
		AuthorizationEntity authorization = new AuthorizationEntity();
		authorization.setId(CUSTOMER_AUTH);
		authorization.setRetailCustomer(customer);
		authorization.setGrantType(GrantType.AUTHORIZATION_CODE);
		authorization.setResourceURI(SUBSCRIPTION);
		authorization.setCustomerResourceURI(RETAIL_CUSTOMER);
		authorization.setAuthorizationURI(AUTHORIZATION);
		return authorization;
	}

	private static AuthorizationEntity bulkAuthorization() {
		AuthorizationEntity authorization = new AuthorizationEntity();
		authorization.setId(BULK_AUTH);
		authorization.setGrantType(GrantType.CLIENT_CREDENTIALS);
		authorization.setResourceURI(BULK);
		authorization.setAuthorizationURI(BULK_AUTHORIZATION);
		return authorization;
	}

	/** As MySQL would: every row and registration URI comes back whatever the case of the notified URIs. */
	private void storedRowsMatchAnyCase() {
		when(authorizations.findAllByStatusAndAnyUriIn(eq(AuthorizationEntity.STATUS_ACTIVE), anyCollection()))
				.thenReturn(List.of(customerAuthorization(), bulkAuthorization()));
		when(applications.findRegistrationClientUrisIn(anyCollection())).thenReturn(List.of(REGISTRATION));
	}

	@Test
	@DisplayName("each stored URI is the target of its kind, carrying the stored URI, in the order notified")
	void classifiesEveryKind() {
		storedRowsMatchAnyCase();

		assertThat(targets.matchAll(List.of(BULK, SUBSCRIPTION + "?published-min=2025-01-01T00:00:00Z", REGISTRATION,
				RETAIL_CUSTOMER, AUTHORIZATION, BULK_AUTHORIZATION)))
				.containsExactly(
						new NotificationTarget.Bulk(BULK, BULK_AUTH),
						new NotificationTarget.CustomerSubscription(SUBSCRIPTION, CUSTOMER_AUTH, "notified-customer"),
						new NotificationTarget.ApplicationInformation(REGISTRATION),
						new NotificationTarget.CustomerResource(RETAIL_CUSTOMER, CUSTOMER_AUTH),
						new NotificationTarget.AuthorizationResource(AUTHORIZATION, CUSTOMER_AUTH),
						new NotificationTarget.AuthorizationResource(BULK_AUTHORIZATION, BULK_AUTH));
	}

	@Test
	@DisplayName("a URI that differs from the stored one only in case or accents matches nothing, though the database returned the row")
	void anotherCaseMatchesNothing() {
		storedRowsMatchAnyCase();

		assertThat(targets.matchAll(List.of(SUBSCRIPTION.toUpperCase(), BULK.replace("Bulk", "BULK"),
				RETAIL_CUSTOMER.replace("Customer", "Cüstomer"), AUTHORIZATION.toLowerCase(),
				REGISTRATION.replace("Information", "information")))).isEmpty();
	}

	@Test
	@DisplayName("an Authorization with no grant type is never a customer Subscription")
	void noGrantTypeIsNoSubscription() {
		AuthorizationEntity unknown = customerAuthorization();
		unknown.setGrantType(null);
		when(authorizations.findAllByStatusAndAnyUriIn(any(), anyCollection())).thenReturn(List.of(unknown));

		assertThat(targets.matchAll(List.of(SUBSCRIPTION, AUTHORIZATION)))
				.containsExactly(new NotificationTarget.AuthorizationResource(AUTHORIZATION, CUSTOMER_AUTH));
	}

	@Test
	@DisplayName("the URIs are looked up in batches, not one query per URI")
	void looksUpInBatches() {
		List<String> uris = IntStream.range(0, NotificationTargets.QUERY_BATCH * 2 + 1)
				.mapToObj(i -> R + "/Batch/Subscription/" + TestAccounts.IDS.authorizationId("notification-batch-" + i))
				.toList();

		assertThat(targets.matchAll(uris)).isEmpty();

		verify(authorizations, times(3)).findAllByStatusAndAnyUriIn(eq(AuthorizationEntity.STATUS_ACTIVE),
				org.mockito.ArgumentMatchers.<Collection<String>>any());
		verify(applications, times(3)).findRegistrationClientUrisIn(org.mockito.ArgumentMatchers.<Collection<String>>any());
	}
}
