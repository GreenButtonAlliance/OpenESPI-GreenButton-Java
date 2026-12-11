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

package org.greenbuttonalliance.espi.datacustodian.web.api.scope;

import org.greenbuttonalliance.espi.common.repositories.usage.SubscriptionRepository;
import org.greenbuttonalliance.espi.common.scope.EspiScope;
import org.greenbuttonalliance.espi.common.uri.EspiBatchUri;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link ScopeResolver} — the resource-server data-visibility scope core (#119).
 */
@DisplayName("ScopeResolver — token → ResourceScope (#119)")
class ScopeResolverTest {

    private static final String BASE = "https://utilityapi.com/DataCustodian/espi/1_1/resource";
    private static final UUID BULK_ID = UUID.fromString("1c8f3d5e-7a92-5ba4-86d8-eaf2a4b6c8da");
    private static final UUID CUSTOMER_BULK_ID = UUID.fromString("2d904e6f-8ba3-5cb5-97e9-fb03b5c7d9eb");

    private final SubscriptionRepository subscriptionRepository = mock(SubscriptionRepository.class);
    private final ScopeResolver resolver = new ScopeResolver(subscriptionRepository);

    private static Authentication auth(Map<String, Object> attributes, String... authorities) {
        DefaultOAuth2AuthenticatedPrincipal principal =
                new DefaultOAuth2AuthenticatedPrincipal("tester", attributes, null);
        return new TestingAuthenticationToken(principal, null, authorities);
    }

    @Test
    @DisplayName("null / unauthenticated → denied")
    void nullAuthDenied() {
        assertThat(resolver.resolve(null).isDenied()).isTrue();
        TestingAuthenticationToken unauth = new TestingAuthenticationToken("x", null);
        unauth.setAuthenticated(false);
        assertThat(resolver.resolve(unauth).isDenied()).isTrue();
        verifyNoInteractions(subscriptionRepository);
    }

    @Test
    @DisplayName("DataCustodian admin authority → admin (unfiltered)")
    void adminAuthority() {
        ResourceScope scope = resolver.resolve(
                auth(Map.of("active", true), "SCOPE_DataCustodian_Admin_Access"));

        assertThat(scope.admin()).isTrue();
        assertThat(scope.permitsUsagePoint(UUID.randomUUID())).isTrue();
        assertThat(scope.permitsRetailCustomer(UUID.randomUUID())).isTrue();
        verifyNoInteractions(subscriptionRepository);
    }

    @Test
    @DisplayName("a Bulk resourceURI or customerResourceURI → denied, never unfiltered, until #256 defines Bulk reads (#202)")
    void bulkUrisAreDenied() {
        String bulk = EspiBatchUri.batchBulk(BASE, BULK_ID);
        String customerBulk = EspiBatchUri.batchBulk(BASE, CUSTOMER_BULK_ID);

        assertThat(List.of(
                resolver.resolve(auth(Map.of("resourceURI", bulk), "FB_4")),
                resolver.resolve(auth(Map.of("resourceURI", bulk), "ESPI_CLIENT_ACCESS_TOKEN")),
                resolver.resolve(auth(Map.of("customerResourceURI", customerBulk), "FB_51", "FB_53")),
                resolver.resolve(auth(Map.of("customerResourceURI", customerBulk), "ESPI_CLIENT_ACCESS_TOKEN")),
                resolver.resolve(auth(Map.of("resourceURI", bulk, "customerResourceURI", customerBulk,
                        "scope", List.of("FB=34_35_66_67")), "ESPI_CLIENT_ACCESS_TOKEN"))))
                .allSatisfy(scope -> assertThat(scope).returns(true, ResourceScope::isDenied)
                        .returns(false, ResourceScope::admin));
        verifyNoInteractions(subscriptionRepository);
    }

    @Test
    @DisplayName("canReadSubscription is false for every client access token scope, whatever its URIs (#202)")
    void clientAccessTokensReadNoSubscription() {
        UUID subscriptionId = UUID.fromString("11111111-2222-5333-8444-555555555555");

        assertThat(List.of("FB=34_35", "FB=66_67", "FB=34_35_66_67"))
                .allSatisfy(scope -> assertThat(List.of(
                        auth(Map.of("scope", List.of(scope), "resourceURI", EspiBatchUri.batchBulk(BASE, subscriptionId)),
                                "ESPI_CLIENT_ACCESS_TOKEN"),
                        auth(Map.of("scope", List.of(scope),
                                        "resourceURI", EspiBatchUri.batchSubscription(BASE, subscriptionId)),
                                "ESPI_CLIENT_ACCESS_TOKEN")))
                        .noneMatch(token -> resolver.canReadSubscription(token, subscriptionId)));
        verifyNoInteractions(subscriptionRepository);
    }

    @Test
    @DisplayName("Subscription resourceURI → that subscription's granted UsagePoint ids (energy)")
    void subscriptionResourceUriResolvesUsagePoints() {
        UUID subscriptionId = UUID.fromString("11111111-2222-5333-8444-555555555555");
        UUID up1 = UUID.fromString("00000000-0000-5000-8000-000000000001");
        UUID up2 = UUID.fromString("00000000-0000-5000-8000-000000000002");
        when(subscriptionRepository.findUsagePointIdsBySubscriptionId(subscriptionId))
                .thenReturn(List.of(up1, up2));

        ResourceScope scope = resolver.resolve(auth(
                Map.of("resourceURI", EspiBatchUri.batchSubscription(BASE, subscriptionId)), "FB_4"));

        assertThat(scope.admin()).isFalse();
        assertThat(scope.usagePointIds()).containsExactlyInAnyOrder(up1, up2);
        assertThat(scope.permitsUsagePoint(up1)).isTrue();
        assertThat(scope.permitsUsagePoint(UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("a Third Party client access token gets no subscription's UsagePoints, whatever its resourceURI")
    void clientAccessTokenResolvesNoSubscription() {
        UUID subscriptionId = UUID.fromString("11111111-2222-5333-8444-555555555555");

        ResourceScope scope = resolver.resolve(auth(
                Map.of("resourceURI", EspiBatchUri.batchSubscription(BASE, subscriptionId)),
                "ESPI_CLIENT_ACCESS_TOKEN", "FB_4"));

        assertThat(scope.isDenied()).isTrue();
        verifyNoInteractions(subscriptionRepository);
    }

    @Test
    @DisplayName("customerResourceURI → that RetailCustomer id (PII, UUID v5 key, #368)")
    void customerResourceUriResolvesRetailCustomer() {
        UUID retailCustomerId = UUID.fromString("89b48a80-4453-5af4-beec-f80e151886f9");
        ResourceScope scope = resolver.resolve(auth(
                Map.of("customerResourceURI", EspiBatchUri.batchRetailCustomer(BASE, retailCustomerId)), "FB_53"));

        assertThat(scope.admin()).isFalse();
        assertThat(scope.retailCustomerIds()).containsExactly(retailCustomerId);
        assertThat(scope.permitsRetailCustomer(retailCustomerId)).isTrue();
        assertThat(scope.permitsRetailCustomer(UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("a numeric customerResourceURI id (the pre-#368 form) grants no RetailCustomer")
    void aNumericCustomerResourceUriGrantsNothing() {
        ResourceScope scope = resolver.resolve(auth(
                Map.of("customerResourceURI", EspiBatchUri.batchRetailCustomer(BASE, "169482659385044")), "FB_53"));

        assertThat(scope.isDenied()).isTrue();
    }

    @Test
    @DisplayName("non-admin token with no resolvable grant → denied (fail-closed)")
    void noGrantDenied() {
        ResourceScope scope = resolver.resolve(auth(Map.of("active", true), "FB_4"));
        assertThat(scope.isDenied()).isTrue();
        assertThat(scope.permitsUsagePoint(UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("a subscription with no granted usage points → denied (not unfiltered)")
    void emptySubscriptionDenied() {
        UUID subscriptionId = UUID.fromString("22222222-3333-5444-8555-666666666666");
        when(subscriptionRepository.findUsagePointIdsBySubscriptionId(subscriptionId))
                .thenReturn(List.of());

        ResourceScope scope = resolver.resolve(auth(
                Map.of("resourceURI", EspiBatchUri.batchSubscription(BASE, subscriptionId)), "FB_4"));

        assertThat(scope.isDenied()).isTrue();
    }

    @Test
    @DisplayName("canReadSubscription: the admin, or a customer token for exactly that subscription (#279)")
    void canReadSubscription() {
        UUID mine = UUID.fromString("11111111-2222-5333-8444-555555555555");
        UUID other = UUID.fromString("11111111-2222-5333-8444-666666666666");
        Authentication customer = auth(Map.of("resourceURI", EspiBatchUri.batchSubscription(BASE, mine)), "FB_4");
        Authentication clientToken = auth(Map.of("resourceURI", EspiBatchUri.batchSubscription(BASE, mine)),
                "ESPI_CLIENT_ACCESS_TOKEN", "FB_4");
        Authentication bulk = auth(Map.of("resourceURI", EspiBatchUri.batchBulk(BASE, "BULK_1")), "FB_4");
        Authentication admin = auth(Map.of("active", true), "SCOPE_DataCustodian_Admin_Access");

        assertThat(List.of(resolver.canReadSubscription(customer, mine), resolver.canReadSubscription(admin, other)))
                .containsOnly(true);
        assertThat(List.of(
                resolver.canReadSubscription(customer, other),
                resolver.canReadSubscription(clientToken, mine),
                resolver.canReadSubscription(bulk, mine),
                resolver.canReadSubscription(null, mine),
                resolver.canReadSubscription(customer, null)))
                .containsOnly(false);
        verifyNoInteractions(subscriptionRepository);
    }

    @Test
    @DisplayName("espiScopes: every FB scope but the client access token scopes (any case of FB=); HistoryLength (seconds) is the shortest usage scope's; a bad FB scope throws")
    void espiScopes() {
        Authentication scopes = auth(Map.of("scope", List.of("openid", "FB=4_5_16;HistoryLength=63072000",
                "FB=4_5;HistoryLength=31536000", "FB=51_53_54;HistoryLength=86400", "fb=34_35", "FB=66_67",
                "Fb=34_35_66_67")));

        assertThat(resolver.espiScopes(scopes))
                .extracting(EspiScope::historyLength)
                .containsExactly(63_072_000, 31_536_000, 86_400);
        // The customer-data scope's HistoryLength does not limit usage data...
        assertThat(resolver.historyLengthSeconds(scopes)).contains(31_536_000L);
        // ...but a summary-only scope without FB_4 does.
        assertThat(resolver.historyLengthSeconds(auth(Map.of("scope",
                List.of("FB=4_5;HistoryLength=63072000", "FB=16_17;HistoryLength=86400"))))).contains(86_400L);
        assertThat(resolver.historyLengthSeconds(auth(Map.of("scope", "FB=4_5 openid")))).isEmpty();
        assertThat(List.of(
                resolver.espiScopes(auth(Map.of("scope", List.of("FB=34_35")))),
                resolver.espiScopes(auth(Map.of("scope", List.of("fb=34_35")))),
                resolver.espiScopes(auth(Map.of("scope", List.of("FB=66_67")))),
                resolver.espiScopes(auth(Map.of("scope", "FB=34_35_66_67"))),
                resolver.espiScopes(auth(Map.of("active", true))),
                resolver.espiScopes(null)))
                .allSatisfy(result -> assertThat(result).isEmpty());
        assertThatThrownBy(() -> resolver.historyLengthSeconds(auth(Map.of("scope", List.of("FB=4_5", "FB=4_x")))))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
