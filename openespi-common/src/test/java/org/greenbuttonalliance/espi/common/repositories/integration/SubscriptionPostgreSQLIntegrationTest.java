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

package org.greenbuttonalliance.espi.common.repositories.integration;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.SubscriptionRepository;
import org.greenbuttonalliance.espi.common.test.AbstractPostgreSqlIntegrationTest;
import org.greenbuttonalliance.espi.common.test.TestIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Bulk Subscription belongs to no RetailCustomer, so subscriptions.retail_customer_id is nullable (#202),
 * checked against PostgreSQL itself.
 */
@DisplayName("Subscription Integration Tests - PostgreSQL")
class SubscriptionPostgreSQLIntegrationTest extends AbstractPostgreSqlIntegrationTest {

    @Autowired
    private SubscriptionRepository subscriptionRepository;

    @Autowired
    private AuthorizationRepository authorizationRepository;

    @Autowired
    private ApplicationInformationRepository applicationInformationRepository;

    @Test
    @DisplayName("Should save a Bulk subscription without a retail customer")
    void shouldSaveBulkSubscriptionWithoutRetailCustomer() {
        // Arrange
        ApplicationInformationEntity app = TestIds.withUniqueId(new ApplicationInformationEntity());
        app.setDescription("Bulk subscription test application");
        app.setClientId("bulk-" + UUID.randomUUID().toString().substring(0, 8));
        app.setClientSecret("bulk-secret-" + UUID.randomUUID());
        app.setDataCustodianId("bulk-dc-" + UUID.randomUUID().toString().substring(0, 8));
        app.setGrantTypes(Set.of(GrantType.CLIENT_CREDENTIALS));
        ApplicationInformationEntity savedApp = applicationInformationRepository.save(app);

        AuthorizationEntity auth = TestIds.withUniqueId(new AuthorizationEntity());
        auth.setAccessToken("bulk-token-" + UUID.randomUUID());
        auth.setStatus(AuthorizationEntity.STATUS_ACTIVE);
        AuthorizationEntity savedAuth = authorizationRepository.save(auth);

        SubscriptionEntity subscription = new SubscriptionEntity(UUID.randomUUID());
        subscription.setApplicationInformation(savedApp);
        subscription.setAuthorization(savedAuth);

        // Act
        SubscriptionEntity saved = subscriptionRepository.save(subscription);
        entityManager.flush();
        entityManager.clear();
        Optional<SubscriptionEntity> retrieved = subscriptionRepository.findById(saved.getId());

        // Assert
        assertThat(retrieved)
                .isPresent()
                .hasValueSatisfying(entity -> assertThat(entity)
                        .returns(null, SubscriptionEntity::getRetailCustomer)
                        .satisfies(e -> assertThat(e.getUsagePoints()).isEmpty()));
        assertThat(subscriptionRepository.findByRetailCustomer_Id(
                UUID.fromString("0db52297-397e-5eb6-9220-9a04387203fe"))).isEmpty();
    }
}
