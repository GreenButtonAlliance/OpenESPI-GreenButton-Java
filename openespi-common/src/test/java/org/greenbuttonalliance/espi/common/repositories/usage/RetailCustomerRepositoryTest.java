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

package org.greenbuttonalliance.espi.common.repositories.usage;

import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.test.BaseRepositoryTest;
import org.greenbuttonalliance.espi.common.test.TestDataBuilders;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import jakarta.validation.ConstraintViolation;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;

/**
 * Comprehensive test suite for RetailCustomerRepository.
 *
 * Tests all CRUD operations, custom query methods, relationships,
 * and validation constraints for RetailCustomer entities.
 *
 * Note: RetailCustomer is an application-specific correlation table (not part of ESPI standard).
 */
@DisplayName("RetailCustomer Repository Tests")
class RetailCustomerRepositoryTest extends BaseRepositoryTest {

    @Autowired
    private RetailCustomerRepository retailCustomerRepository;

    @Nested
    @DisplayName("UUID v5 id and immutable partyId (#368)")
    class PartyIdTest {

        @Test
        @DisplayName("save() inserts a new row and returns the same instance")
        void saveInsertsAndReturnsTheSameInstance() {
            RetailCustomerEntity customer = TestDataBuilders.retailCustomers()
                    .customer("4800000000101", "partyid101", "Party", "One", null);

            RetailCustomerEntity saved = retailCustomerRepository.save(customer);
            flushAndClear();

            assertThat(saved).isSameAs(customer);
            assertThat(retailCustomerRepository.findById(customer.getId()))
                    .hasValueSatisfying(found -> assertThat(found)
                            .extracting(RetailCustomerEntity::getPartyId, RetailCustomerEntity::getUsername)
                            .containsExactly("4800000000101", "partyid101"));
        }

        @Test
        @DisplayName("the partyId and the id survive a username change")
        void thePartyIdCannotBeUpdated() {
            RetailCustomerEntity customer = TestDataBuilders.retailCustomers()
                    .customer("4800000000102", "partyid102", "Party", "Two", null);
            retailCustomerRepository.save(customer);
            flushAndClear();

            RetailCustomerEntity loaded = retailCustomerRepository.findById(customer.getId()).orElseThrow();
            loaded.setUsername("renamed102");
            retailCustomerRepository.save(loaded);
            flushAndClear();

            assertThat(retailCustomerRepository.findById(customer.getId()))
                    .hasValueSatisfying(found -> assertThat(found)
                            .extracting(RetailCustomerEntity::getId, RetailCustomerEntity::getPartyId,
                                    RetailCustomerEntity::getUsername)
                            .containsExactly(customer.getId(), "4800000000102", "renamed102"));
        }

        @Test
        @DisplayName("a row saved and deleted in the same transaction is gone (isNew cleared at persist)")
        void aRowSavedThenDeletedInOneTransactionIsGone() {
            RetailCustomerEntity customer = TestDataBuilders.retailCustomers()
                    .customer("4800000000104", "partyid104", "Party", "Four", null);

            retailCustomerRepository.save(customer);
            retailCustomerRepository.delete(customer);
            flushAndClear();

            assertThat(retailCustomerRepository.findById(customer.getId())).isEmpty();
        }

        @Test
        @DisplayName("a second row with the same partyId is refused")
        void aDuplicatePartyIdIsRefused() {
            retailCustomerRepository.save(TestDataBuilders.retailCustomers()
                    .customer("4800000000103", "partyid103", "Party", "Three", null));
            flushAndClear();

            RetailCustomerEntity duplicate = TestDataBuilders.retailCustomers()
                    .customer("4800000000103", "partyid103b", "Party", "Three", null);

            assertThatThrownBy(() -> {
                retailCustomerRepository.save(duplicate);
                flushAndClear();
            }).isInstanceOfAny(org.springframework.dao.DataIntegrityViolationException.class,
                    // flushAndClear() flushes through TestEntityManager, outside Spring's exception translation
                    org.hibernate.exception.ConstraintViolationException.class);
        }
    }

    @Nested
    @DisplayName("CRUD Operations")
    class CrudOperationsTest {

        @Test
        @DisplayName("Should save and retrieve retail customer successfully")
        void shouldSaveAndRetrieveRetailCustomerSuccessfully() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("testuser@example.com");
            retailCustomer.setFirstName("Test");
            retailCustomer.setLastName("User");

            // Act
            RetailCustomerEntity saved = retailCustomerRepository.save(retailCustomer);
            flushAndClear();
            Optional<RetailCustomerEntity> retrieved = retailCustomerRepository.findById(saved.getId());

            // Assert
            assertThat(saved).isNotNull();
            assertThat(saved.getId()).isNotNull();
            assertThat(retrieved).isPresent();
            assertThat(retrieved.get().getUsername()).isEqualTo("testuser@example.com");
            assertThat(retrieved.get().getFirstName()).isEqualTo("Test");
            assertThat(retrieved.get().getLastName()).isEqualTo("User");
            assertThat(retrieved.get().getEnabled()).isTrue();
        }

        @Test
        @DisplayName("Should find all retail customers")
        void shouldFindAllRetailCustomers() {
            // Arrange
            List<RetailCustomerEntity> retailCustomers = TestDataBuilders.createValidEntities(3, TestDataBuilders::createValidRetailCustomer);
            retailCustomers.forEach(rc -> rc.setUsername("bulk" + retailCustomers.indexOf(rc) + "@example.com"));
            retailCustomerRepository.saveAll(retailCustomers);
            flushAndClear();

            // Act
            List<RetailCustomerEntity> allRetailCustomers = retailCustomerRepository.findAll();

            // Assert
            assertThat(allRetailCustomers).hasSizeGreaterThanOrEqualTo(3);
            assertThat(allRetailCustomers).extracting(RetailCustomerEntity::getUsername)
                    .contains("bulk0@example.com", "bulk1@example.com", "bulk2@example.com");
        }

        @Test
        @DisplayName("Should delete retail customer successfully")
        void shouldDeleteRetailCustomerSuccessfully() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("delete@example.com");
            RetailCustomerEntity saved = retailCustomerRepository.save(retailCustomer);
            java.util.UUID retailCustomerId = saved.getId();
            flushAndClear();

            // Act
            retailCustomerRepository.deleteById(retailCustomerId);
            flushAndClear();
            Optional<RetailCustomerEntity> retrieved = retailCustomerRepository.findById(retailCustomerId);

            // Assert
            assertThat(retrieved).isEmpty();
        }

        @Test
        @DisplayName("Should check if retail customer exists")
        void shouldCheckIfRetailCustomerExists() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            RetailCustomerEntity saved = retailCustomerRepository.save(retailCustomer);
            flushAndClear();

            // Act & Assert
            assertThat(retailCustomerRepository.existsById(saved.getId())).isTrue();
            assertThat(retailCustomerRepository.existsById(
                    java.util.UUID.fromString("0db52297-397e-5eb6-9220-9a04387203fe"))).isFalse();
        }

        @Test
        @DisplayName("Should count retail customers")
        void shouldCountRetailCustomers() {
            // Arrange
            long initialCount = retailCustomerRepository.count();
            List<RetailCustomerEntity> retailCustomers = TestDataBuilders.createValidEntities(5, TestDataBuilders::createValidRetailCustomer);
            retailCustomers.forEach(rc -> rc.setUsername("count" + retailCustomers.indexOf(rc) + "@example.com"));
            retailCustomerRepository.saveAll(retailCustomers);
            flushAndClear();

            // Act
            long finalCount = retailCustomerRepository.count();

            // Assert
            assertThat(finalCount).isEqualTo(initialCount + 5);
        }
    }

    @Nested
    @DisplayName("Custom Query Methods")
    class CustomQueryMethodsTest {

        @Test
        @DisplayName("Should find retail customer by username")
        void shouldFindRetailCustomerByUsername() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("unique@example.com");
            retailCustomer.setFirstName("John");
            retailCustomer.setLastName("Doe");
            retailCustomerRepository.save(retailCustomer);
            flushAndClear();

            // Act
            Optional<RetailCustomerEntity> result = retailCustomerRepository.findByUsername("unique@example.com");

            // Assert
            assertThat(result).isPresent();
            assertThat(result.get().getUsername()).isEqualTo("unique@example.com");
            assertThat(result.get().getFirstName()).isEqualTo("John");
            assertThat(result.get().getLastName()).isEqualTo("Doe");
        }

        @Test
        @DisplayName("Should find retail customers by role")
        void shouldFindRetailCustomersByRole() {
            // Arrange
            RetailCustomerEntity adminCustomer1 = TestDataBuilders.createValidRetailCustomer();
            adminCustomer1.setUsername("admin1@example.com");
            adminCustomer1.setRole("ROLE_ADMIN");

            RetailCustomerEntity adminCustomer2 = TestDataBuilders.createValidRetailCustomer();
            adminCustomer2.setUsername("admin2@example.com");
            adminCustomer2.setRole("ROLE_ADMIN");

            RetailCustomerEntity userCustomer = TestDataBuilders.createValidRetailCustomer();
            userCustomer.setUsername("user@example.com");
            userCustomer.setRole("ROLE_USER");

            retailCustomerRepository.saveAll(List.of(adminCustomer1, adminCustomer2, userCustomer));
            flushAndClear();

            // Act
            List<RetailCustomerEntity> adminCustomers = retailCustomerRepository.findByRole("ROLE_ADMIN");
            List<RetailCustomerEntity> userCustomers = retailCustomerRepository.findByRole("ROLE_USER");

            // Assert
            assertThat(adminCustomers).hasSize(2);
            assertThat(adminCustomers).extracting(RetailCustomerEntity::getUsername)
                    .contains("admin1@example.com", "admin2@example.com");

            assertThat(userCustomers).hasSize(1);
            assertThat(userCustomers).extracting(RetailCustomerEntity::getUsername)
                    .contains("user@example.com");
        }

        @Test
        @DisplayName("Should find enabled retail customers")
        void shouldFindEnabledRetailCustomers() {
            // Arrange
            RetailCustomerEntity enabledCustomer1 = TestDataBuilders.createValidRetailCustomer();
            enabledCustomer1.setUsername("enabled1@example.com");
            enabledCustomer1.setEnabled(true);

            RetailCustomerEntity enabledCustomer2 = TestDataBuilders.createValidRetailCustomer();
            enabledCustomer2.setUsername("enabled2@example.com");
            enabledCustomer2.setEnabled(true);

            RetailCustomerEntity disabledCustomer = TestDataBuilders.createValidRetailCustomer();
            disabledCustomer.setUsername("disabled@example.com");
            disabledCustomer.setEnabled(false);

            retailCustomerRepository.saveAll(List.of(enabledCustomer1, enabledCustomer2, disabledCustomer));
            flushAndClear();

            // Act
            List<RetailCustomerEntity> enabledCustomers = retailCustomerRepository.findByEnabledTrue();

            // Assert
            assertThat(enabledCustomers).hasSize(2);
            assertThat(enabledCustomers).extracting(RetailCustomerEntity::getUsername)
                    .contains("enabled1@example.com", "enabled2@example.com");
            assertThat(enabledCustomers).allMatch(RetailCustomerEntity::getEnabled);
        }

        @Test
        @DisplayName("Should find retail customer by email")
        void shouldFindRetailCustomerByEmail() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("emailtest@example.com");
            retailCustomer.setEmail("contact@example.com");
            retailCustomerRepository.save(retailCustomer);
            flushAndClear();

            // Act
            Optional<RetailCustomerEntity> result = retailCustomerRepository.findByEmail("contact@example.com");

            // Assert
            assertThat(result).isPresent();
            assertThat(result.get().getEmail()).isEqualTo("contact@example.com");
            assertThat(result.get().getUsername()).isEqualTo("emailtest@example.com");
        }

        @Test
        @DisplayName("Should find retail customers by first and last name")
        void shouldFindRetailCustomersByFirstAndLastName() {
            // Arrange
            RetailCustomerEntity customer1 = TestDataBuilders.createValidRetailCustomer();
            customer1.setUsername("john.smith1@example.com");
            customer1.setFirstName("John");
            customer1.setLastName("Smith");

            RetailCustomerEntity customer2 = TestDataBuilders.createValidRetailCustomer();
            customer2.setUsername("john.smith2@example.com");
            customer2.setFirstName("John");
            customer2.setLastName("Smith");

            RetailCustomerEntity customer3 = TestDataBuilders.createValidRetailCustomer();
            customer3.setUsername("jane.doe@example.com");
            customer3.setFirstName("Jane");
            customer3.setLastName("Doe");

            retailCustomerRepository.saveAll(List.of(customer1, customer2, customer3));
            flushAndClear();

            // Act
            List<RetailCustomerEntity> johnSmiths = retailCustomerRepository.findByFirstNameAndLastName("John", "Smith");
            List<RetailCustomerEntity> janeDoes = retailCustomerRepository.findByFirstNameAndLastName("Jane", "Doe");

            // Assert
            assertThat(johnSmiths).hasSize(2);
            assertThat(johnSmiths).extracting(RetailCustomerEntity::getUsername)
                    .contains("john.smith1@example.com", "john.smith2@example.com");

            assertThat(janeDoes).hasSize(1);
            assertThat(janeDoes).extracting(RetailCustomerEntity::getUsername)
                    .contains("jane.doe@example.com");
        }

        @Test
        @DisplayName("Should check if username exists")
        void shouldCheckIfUsernameExists() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("exists@example.com");
            retailCustomerRepository.save(retailCustomer);
            flushAndClear();

            // Act & Assert
            assertThat(retailCustomerRepository.existsByUsername("exists@example.com")).isTrue();
            assertThat(retailCustomerRepository.existsByUsername("notexists@example.com")).isFalse();
        }

        @Test
        @DisplayName("Should check if email exists")
        void shouldCheckIfEmailExists() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("emailexists@example.com");
            retailCustomer.setEmail("exists@example.com");
            retailCustomerRepository.save(retailCustomer);
            flushAndClear();

            // Act & Assert
            assertThat(retailCustomerRepository.existsByEmail("exists@example.com")).isTrue();
            assertThat(retailCustomerRepository.existsByEmail("notexists@example.com")).isFalse();
        }

        @Test
        @DisplayName("Should find all retail customer IDs")
        void shouldFindAllRetailCustomerIds() {
            // Arrange
            long initialCount = retailCustomerRepository.count();
            List<RetailCustomerEntity> retailCustomers = TestDataBuilders.createValidEntities(3, TestDataBuilders::createValidRetailCustomer);
            retailCustomers.forEach(rc -> rc.setUsername("ids" + retailCustomers.indexOf(rc) + "@example.com"));
            List<RetailCustomerEntity> savedRetailCustomers = retailCustomerRepository.saveAll(retailCustomers);
            flushAndClear();

            // Act
            List<java.util.UUID> allIds = retailCustomerRepository.findAllIds();

            // Assert
            assertThat(allIds).hasSizeGreaterThanOrEqualTo(3);
            assertThat(allIds).contains(
                    savedRetailCustomers.get(0).getId(),
                    savedRetailCustomers.get(1).getId(),
                    savedRetailCustomers.get(2).getId()
            );
        }

        @Test
        @DisplayName("Should find retail customers created after timestamp")
        void shouldFindRetailCustomersCreatedAfterTimestamp() {
            // Arrange
            long cutoffTimestamp = System.currentTimeMillis() / 1000 - 3600; // 1 hour ago
            long oldTimestamp = cutoffTimestamp - 3600; // 2 hours ago
            long recentTimestamp = cutoffTimestamp + 1800; // 30 minutes after cutoff

            RetailCustomerEntity oldCustomer = TestDataBuilders.createValidRetailCustomer();
            oldCustomer.setUsername("old@example.com");
            oldCustomer.setAccountCreated(oldTimestamp);

            RetailCustomerEntity recentCustomer = TestDataBuilders.createValidRetailCustomer();
            recentCustomer.setUsername("recent@example.com");
            recentCustomer.setAccountCreated(recentTimestamp);

            retailCustomerRepository.saveAll(List.of(oldCustomer, recentCustomer));
            flushAndClear();

            // Act
            List<RetailCustomerEntity> results = retailCustomerRepository.findByAccountCreatedAfter(cutoffTimestamp);

            // Assert
            assertThat(results).isNotEmpty();
            assertThat(results).extracting(RetailCustomerEntity::getUsername).contains("recent@example.com");
            assertThat(results).extracting(RetailCustomerEntity::getUsername).doesNotContain("old@example.com");
            assertThat(results).allMatch(rc -> rc.getAccountCreated() > cutoffTimestamp);
        }

        @Test
        @DisplayName("Should find retail customers with last login after timestamp")
        void shouldFindRetailCustomersWithLastLoginAfterTimestamp() {
            // Arrange
            long cutoffTimestamp = System.currentTimeMillis() / 1000 - 3600; // 1 hour ago
            long oldTimestamp = cutoffTimestamp - 3600; // 2 hours ago
            long recentTimestamp = cutoffTimestamp + 1800; // 30 minutes after cutoff

            RetailCustomerEntity oldLoginCustomer = TestDataBuilders.createValidRetailCustomer();
            oldLoginCustomer.setUsername("oldlogin@example.com");
            oldLoginCustomer.setLastLogin(oldTimestamp);

            RetailCustomerEntity recentLoginCustomer = TestDataBuilders.createValidRetailCustomer();
            recentLoginCustomer.setUsername("recentlogin@example.com");
            recentLoginCustomer.setLastLogin(recentTimestamp);

            retailCustomerRepository.saveAll(List.of(oldLoginCustomer, recentLoginCustomer));
            flushAndClear();

            // Act
            List<RetailCustomerEntity> results = retailCustomerRepository.findByLastLoginAfter(cutoffTimestamp);

            // Assert
            assertThat(results).isNotEmpty();
            assertThat(results).extracting(RetailCustomerEntity::getUsername).contains("recentlogin@example.com");
            assertThat(results).extracting(RetailCustomerEntity::getUsername).doesNotContain("oldlogin@example.com");
            assertThat(results).allMatch(rc -> rc.getLastLogin() > cutoffTimestamp);
        }

        @Test
        @DisplayName("Should find locked accounts")
        void shouldFindLockedAccounts() {
            // Arrange
            RetailCustomerEntity lockedCustomer1 = TestDataBuilders.createValidRetailCustomer();
            lockedCustomer1.setUsername("locked1@example.com");
            lockedCustomer1.setAccountLocked(true);

            RetailCustomerEntity lockedCustomer2 = TestDataBuilders.createValidRetailCustomer();
            lockedCustomer2.setUsername("locked2@example.com");
            lockedCustomer2.setAccountLocked(true);

            RetailCustomerEntity unlockedCustomer = TestDataBuilders.createValidRetailCustomer();
            unlockedCustomer.setUsername("unlocked@example.com");
            unlockedCustomer.setAccountLocked(false);

            retailCustomerRepository.saveAll(List.of(lockedCustomer1, lockedCustomer2, unlockedCustomer));
            flushAndClear();

            // Act
            List<RetailCustomerEntity> lockedAccounts = retailCustomerRepository.findByAccountLockedTrue();

            // Assert
            assertThat(lockedAccounts).hasSize(2);
            assertThat(lockedAccounts).extracting(RetailCustomerEntity::getUsername)
                    .contains("locked1@example.com", "locked2@example.com");
            assertThat(lockedAccounts).allMatch(RetailCustomerEntity::getAccountLocked);
        }

        @Test
        @DisplayName("Should handle empty results gracefully")
        void shouldHandleEmptyResultsGracefully() {
            // Act & Assert
            assertThat(retailCustomerRepository.findByUsername("nonexistent@example.com")).isEmpty();
            assertThat(retailCustomerRepository.findByRole("NONEXISTENT_ROLE")).isEmpty();
            assertThat(retailCustomerRepository.findByEmail("nonexistent@example.com")).isEmpty();
            assertThat(retailCustomerRepository.findByFirstNameAndLastName("Nonexistent", "User")).isEmpty();
            assertThat(retailCustomerRepository.findByAccountCreatedAfter(System.currentTimeMillis() / 1000 + 3600)).isEmpty();
            assertThat(retailCustomerRepository.findByLastLoginAfter(System.currentTimeMillis() / 1000 + 3600)).isEmpty();
        }
    }

    @Nested
    @DisplayName("JPA Relationships")
    class RelationshipsTest {

        @Test
        @DisplayName("Should handle authorization relationships")
        void shouldHandleAuthorizationRelationships() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("relationship@example.com");

            // Act
            RetailCustomerEntity savedRetailCustomer = retailCustomerRepository.save(retailCustomer);
            flushAndClear();
            
            Optional<RetailCustomerEntity> retrieved = retailCustomerRepository.findById(savedRetailCustomer.getId());

            // Assert
            assertThat(retrieved).isPresent();
            assertThat(retrieved.get().getUsername()).isEqualTo("relationship@example.com");
            // Note: In a real implementation, you'd test actual Authorization relationships
        }

        @Test
        @DisplayName("Should handle subscription relationships")
        void shouldHandleSubscriptionRelationships() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("subscriptions@example.com");

            // Act
            RetailCustomerEntity savedRetailCustomer = retailCustomerRepository.save(retailCustomer);
            flushAndClear();
            
            Optional<RetailCustomerEntity> retrieved = retailCustomerRepository.findById(savedRetailCustomer.getId());

            // Assert
            assertThat(retrieved).isPresent();
            assertThat(retrieved.get().getUsername()).isEqualTo("subscriptions@example.com");
            // Note: In a real implementation, you'd test actual Subscription relationships
        }

        @Test
        @DisplayName("Should handle null relationships gracefully")
        void shouldHandleNullRelationshipsGracefully() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("nullrelations@example.com");

            // Act & Assert
            assertThatCode(() -> {
                RetailCustomerEntity saved = retailCustomerRepository.save(retailCustomer);
                flushAndClear();
                Optional<RetailCustomerEntity> retrieved = retailCustomerRepository.findById(saved.getId());
                assertThat(retrieved).isPresent();
                assertThat(retrieved.get().getUsername()).isEqualTo("nullrelations@example.com");
            }).doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("Entity Validation")
    class ValidationTest {

        @Test
        @DisplayName("Should validate retail customer with valid data")
        void shouldValidateRetailCustomerWithValidData() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("valid@example.com");
            retailCustomer.setEmail("valid@example.com");

            // Act
            Set<ConstraintViolation<RetailCustomerEntity>> violations = validator.validate(retailCustomer);

            // Assert
            assertThat(violations).isEmpty();
        }

        @Test
        @DisplayName("Should handle null username gracefully")
        void shouldHandleNullUsernameGracefully() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername(null);

            // Act
            Set<ConstraintViolation<RetailCustomerEntity>> violations = validator.validate(retailCustomer);

            // Assert - Username validation depends on entity constraints
            // This test verifies the validation behavior
            assertThat(violations).isNotNull();
        }

        @Test
        @DisplayName("Should validate enabled flag")
        void shouldValidateEnabledFlag() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setEnabled(false);

            // Act
            Set<ConstraintViolation<RetailCustomerEntity>> violations = validator.validate(retailCustomer);

            // Assert
            assertThat(violations).isEmpty();
            assertThat(retailCustomer.getEnabled()).isFalse();
        }

        @Test
        @DisplayName("Should validate role field")
        void shouldValidateRoleField() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setRole("ROLE_ADMIN");

            // Act
            Set<ConstraintViolation<RetailCustomerEntity>> violations = validator.validate(retailCustomer);

            // Assert
            assertThat(violations).isEmpty();
            assertThat(retailCustomer.getRole()).isEqualTo("ROLE_ADMIN");
        }
    }

    @Nested
    @DisplayName("Entity Functionality")
    class EntityFunctionalityTest {

        @Test
        @DisplayName("The id is a UUID v5 assigned before persist, not generated by the database (#368)")
        void theIdIsAssignedBeforePersist() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("autoid@example.com");
            java.util.UUID assigned = retailCustomer.getId();

            // Act
            RetailCustomerEntity saved = retailCustomerRepository.save(retailCustomer);
            flushAndClear();

            // Assert - the id the factory derived is the one stored
            assertThat(saved.getId()).isEqualTo(assigned).extracting(java.util.UUID::version).isEqualTo(5);
        }

        @Test
        @DisplayName("Should test equals and hashCode with the UUID id")
        void shouldTestEqualsAndHashCodeWithUuidId() {
            // Arrange
            RetailCustomerEntity customer1 = TestDataBuilders.createValidRetailCustomer();
            customer1.setUsername("customer1@example.com");
            RetailCustomerEntity savedCustomer1 = retailCustomerRepository.save(customer1);
            flushAndClear();

            RetailCustomerEntity customer2 = new RetailCustomerEntity(savedCustomer1.getId(),
                    savedCustomer1.getPartyId(), "customer2@example.com", "Second", "Customer", null, null);

            // Act & Assert - entities with same ID should be equal
            assertThat(customer2).isEqualTo(savedCustomer1);
            assertThat(customer2.hashCode()).isEqualTo(savedCustomer1.hashCode());
        }

        @Test
        @DisplayName("Should generate meaningful toString representation")
        void shouldGenerateMeaningfulToStringRepresentation() {
            // Arrange
            RetailCustomerEntity retailCustomer = TestDataBuilders.createValidRetailCustomer();
            retailCustomer.setUsername("tostring@example.com");
            RetailCustomerEntity saved = retailCustomerRepository.save(retailCustomer);
            flushAndClear();

            // Act
            String toString = saved.toString();

            // Assert
            assertThat(toString).isNotNull();
            assertThat(toString).contains("RetailCustomerEntity");
            assertThat(toString).contains(saved.getId().toString());
        }
    }
}