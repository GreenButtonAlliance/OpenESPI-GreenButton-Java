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
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.test.AbstractPostgreSqlIntegrationTest;
import org.greenbuttonalliance.espi.common.test.BulkCandidatesScenario;
import org.greenbuttonalliance.espi.common.test.RegistrationScenario;
import org.greenbuttonalliance.espi.common.test.TestIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import org.greenbuttonalliance.espi.common.ids.SubscriptionKind;

import java.util.ArrayList;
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

    @Autowired
    private RetailCustomerRepository retailCustomerRepository;

    @Test
    @DisplayName("Should select a Bulk's candidates: the application's ACTIVE customer grants only (#256)")
    void shouldSelectBulkCandidates() {
        BulkCandidatesScenario.verify(authorizationRepository, applicationInformationRepository,
                retailCustomerRepository, entityManager);
    }

    @Test
    @DisplayName("Should revoke only the client's ACTIVE registration token Authorization (#251)")
    void shouldRevokeOnlyTheClientsRegistrationTokenAuthorization() {
        RegistrationScenario.verifyRevocation(authorizationRepository, applicationInformationRepository,
                retailCustomerRepository, entityManager);
    }

    @Test
    @DisplayName("Should store a client secret and the tokens encrypted, and read them back (#251)")
    void shouldStoreSecretsEncrypted() {
        RegistrationScenario.verifyEncryptedAtRest(applicationInformationRepository, authorizationRepository,
                entityManager);
    }

    @Test
    @DisplayName("Should treat a client_id that differs only in case as another client (#251)")
    void shouldCompareClientIdsCaseSensitively() {
        RegistrationScenario.verifyClientIdIsCaseSensitive(applicationInformationRepository, authorizationRepository,
                entityManager);
    }

    @Test
    @DisplayName("Should store the longest ApplicationInformation values espi.xsd allows (#251)")
    void shouldStoreTheLongestApplicationInformationValues() {
        RegistrationScenario.verifySchemaLengthsFit(applicationInformationRepository, entityManager);
    }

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

    @Test
    @DisplayName("Should round-trip a client authorization and its Bulk subscription as the provisioning service builds them")
    void shouldRoundTripClientAuthorizationWithBulkSubscription() {
        // Arrange
        ApplicationInformationEntity app = TestIds.withUniqueId(new ApplicationInformationEntity());
        app.setDescription("Client authorization test application");
        app.setClientId("client-" + UUID.randomUUID().toString().substring(0, 8));
        app.setClientSecret("client-secret-" + UUID.randomUUID());
        app.setDataCustodianId("client-dc-" + UUID.randomUUID().toString().substring(0, 8));
        app.setGrantTypes(Set.of(GrantType.CLIENT_CREDENTIALS));
        ApplicationInformationEntity savedApp = applicationInformationRepository.save(app);

        String grantKey = "grant-" + UUID.randomUUID();
        AuthorizationEntity authorization = new AuthorizationEntity(null, savedApp, "FB=34_35");
        authorization.setId(TestIds.GENERATOR.authorizationId(grantKey));
        authorization.setThirdParty(savedApp.getClientId());
        authorization.setStatus(AuthorizationEntity.STATUS_ACTIVE);
        authorization.setGrantType(GrantType.CLIENT_CREDENTIALS);
        authorization.setCorrelationId(grantKey);
        SubscriptionEntity subscription = new SubscriptionEntity(
                TestIds.GENERATOR.subscriptionId(authorization.getId(), SubscriptionKind.BULK));
        subscription.setApplicationInformation(savedApp);
        subscription.setAuthorization(authorization);
        subscription.setUsagePoints(new ArrayList<>());
        authorization.getSubscriptions().add(subscription);

        // Act
        authorizationRepository.save(authorization);
        entityManager.flush();
        entityManager.clear();
        Optional<AuthorizationEntity> retrievedAuthorization = authorizationRepository.findById(authorization.getId());
        Optional<SubscriptionEntity> retrievedSubscription = subscriptionRepository.findById(subscription.getId());

        // Assert
        assertThat(retrievedSubscription)
                .isPresent()
                .hasValueSatisfying(entity -> assertThat(entity)
                        .returns(null, SubscriptionEntity::getRetailCustomer)
                        .returns(authorization.getId(), e -> e.getAuthorization().getId())
                        .satisfies(e -> assertThat(retrievedAuthorization)
                                .isPresent()
                                .hasValueSatisfying(a -> assertThat(a)
                                        .returns(null, AuthorizationEntity::getRetailCustomer)
                                        .returns(grantKey, AuthorizationEntity::getCorrelationId))));
    }
}
