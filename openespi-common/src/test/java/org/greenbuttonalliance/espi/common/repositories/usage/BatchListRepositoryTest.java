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

import jakarta.validation.ConstraintViolation;
import org.greenbuttonalliance.espi.common.domain.usage.BatchListEntity;
import org.greenbuttonalliance.espi.common.test.BaseRepositoryTest;
import org.greenbuttonalliance.espi.common.test.TestIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Comprehensive test suite for BatchListRepository.
 *
 * Tests CRUD operations, validation constraints, and entity behavior
 * for BatchList entities.
 *
 * Note: BatchListEntity does NOT extend IdentifiedObject per ESPI 4.0 specification.
 */
@DisplayName("BatchList Repository Tests")
class BatchListRepositoryTest extends BaseRepositoryTest {

    @Autowired
    private BatchListRepository batchListRepository;

    @Nested
    @DisplayName("CRUD Operations")
    class CrudOperationsTest {

        @Test
        @DisplayName("Should save and retrieve batch list successfully")
        void shouldSaveAndRetrieveBatchListSuccessfully() {
            // Arrange
            BatchListEntity batchList = new BatchListEntity();
            batchList.addResource("/espi/1_1/resource/UsagePoint/3f7a2c91-4e8d-5b06-9a1c-7d2e4f8b3c15");
            batchList.addResource("/espi/1_1/resource/MeterReading/6a1e9c47-2b8d-5e13-a7f4-3c9d1b5e8a20");

            // Act
            BatchListEntity saved = batchListRepository.save(batchList);
            flushAndClear();
            Optional<BatchListEntity> retrieved = batchListRepository.findById(saved.getId());

            // Assert
            assertThat(saved).isNotNull();
            assertThat(saved.getId()).isNotNull();
            assertThat(retrieved).isPresent();
            assertThat(retrieved.get().getResources()).hasSize(2);
            assertThat(retrieved.get().getResourceCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("Should save batch list with multiple resources")
        void shouldSaveBatchListWithMultipleResources() {
            // Arrange
            List<String> resources = Arrays.asList(
                "/espi/1_1/resource/UsagePoint/3f7a2c91-4e8d-5b06-9a1c-7d2e4f8b3c15",
                "/espi/1_1/resource/UsagePoint/e9a35c18-6d2f-5a87-b4e0-1c7f3a9d5b62",
                "/espi/1_1/resource/MeterReading/6a1e9c47-2b8d-5e13-a7f4-3c9d1b5e8a20",
                "/espi/1_1/resource/IntervalBlock/b27d5f93-8e4a-5c61-9d08-4f2a7c1e6b53"
            );
            BatchListEntity batchList = new BatchListEntity(resources);

            // Act
            BatchListEntity saved = batchListRepository.save(batchList);
            flushAndClear();
            Optional<BatchListEntity> retrieved = batchListRepository.findById(saved.getId());

            // Assert
            assertThat(retrieved).isPresent();
            assertThat(retrieved.get().getResources()).hasSize(4);
            assertThat(retrieved.get().getResourceCount()).isEqualTo(4);
            assertThat(retrieved.get().getResources()).containsExactlyInAnyOrderElementsOf(resources);
        }

        @Test
        @DisplayName("Should find all batch lists")
        void shouldFindAllBatchLists() {
            // Arrange
            BatchListEntity batchList1 = new BatchListEntity();
            batchList1.addResource("/espi/1_1/resource/UsagePoint/3f7a2c91-4e8d-5b06-9a1c-7d2e4f8b3c15");
            BatchListEntity batchList2 = new BatchListEntity();
            batchList2.addResource("/espi/1_1/resource/UsagePoint/e9a35c18-6d2f-5a87-b4e0-1c7f3a9d5b62");
            batchListRepository.saveAll(Arrays.asList(batchList1, batchList2));
            flushAndClear();

            // Act
            List<BatchListEntity> allBatchLists = batchListRepository.findAll();

            // Assert
            assertThat(allBatchLists).hasSizeGreaterThanOrEqualTo(2);
            assertThat(allBatchLists).extracting(BatchListEntity::getResourceCount)
                .contains(1, 1);
        }

        @Test
        @DisplayName("Should delete batch list successfully")
        void shouldDeleteBatchListSuccessfully() {
            // Arrange
            BatchListEntity batchList = new BatchListEntity();
            batchList.addResource("/espi/1_1/resource/UsagePoint/3f7a2c91-4e8d-5b06-9a1c-7d2e4f8b3c15");
            BatchListEntity saved = batchListRepository.save(batchList);
            flushAndClear();

            // Act
            batchListRepository.deleteById(saved.getId());
            flushAndClear();
            Optional<BatchListEntity> retrieved = batchListRepository.findById(saved.getId());

            // Assert
            assertThat(retrieved).isEmpty();
        }

        @Test
        @DisplayName("Should count batch lists correctly")
        void shouldCountBatchListsCorrectly() {
            // Arrange
            long initialCount = batchListRepository.count();
            BatchListEntity batchList1 = new BatchListEntity();
            batchList1.addResource("/espi/1_1/resource/UsagePoint/3f7a2c91-4e8d-5b06-9a1c-7d2e4f8b3c15");
            BatchListEntity batchList2 = new BatchListEntity();
            batchList2.addResource("/espi/1_1/resource/UsagePoint/e9a35c18-6d2f-5a87-b4e0-1c7f3a9d5b62");
            batchListRepository.saveAll(Arrays.asList(batchList1, batchList2));
            flushAndClear();

            // Act
            long finalCount = batchListRepository.count();

            // Assert
            assertThat(finalCount).isEqualTo(initialCount + 2);
        }
    }

    @Nested
    @DisplayName("Entity Validation")
    class ValidationTest {

        @Test
        @DisplayName("A URI over 512 characters is refused")
        void refusesAUriOver512Characters() {
            BatchListEntity batchList = new BatchListEntity();
            batchList.addResource("/espi/1_1/resource/UsagePoint/" + "x".repeat(600));

            Set<ConstraintViolation<BatchListEntity>> violations = validator.validate(batchList);

            assertThat(violations).singleElement()
                .extracting(ConstraintViolation::getMessage)
                .isEqualTo("Resource URI cannot exceed 512 characters");
        }

        @Test
        @DisplayName("More than 512 URIs, each within 512 characters, are valid and saved (the limit is per URI)")
        void savesMoreThan512Uris() {
            List<String> resources = java.util.stream.IntStream.range(0, 600)
                .mapToObj(i -> "/espi/1_1/resource/Batch/Subscription/" + TestIds.unique("Subscription"))
                .toList();
            BatchListEntity batchList = new BatchListEntity(resources);

            assertThat(validator.validate(batchList)).isEmpty();

            BatchListEntity saved = batchListRepository.save(batchList);
            flushAndClear();

            assertThat(batchListRepository.findById(saved.getId())).hasValueSatisfying(retrieved ->
                assertThat(retrieved.getResources()).hasSize(600).containsExactlyInAnyOrderElementsOf(resources));
        }

        @Test
        @DisplayName("Should handle empty resource list")
        void shouldHandleEmptyResourceList() {
            // Arrange
            BatchListEntity batchList = new BatchListEntity();

            // Act
            BatchListEntity saved = batchListRepository.save(batchList);
            flushAndClear();
            Optional<BatchListEntity> retrieved = batchListRepository.findById(saved.getId());

            // Assert
            assertThat(retrieved).isPresent();
            assertThat(retrieved.get().getResources()).isEmpty();
            assertThat(retrieved.get().getResourceCount()).isZero();
        }
    }

    @Nested
    @DisplayName("Entity Functionality")
    class EntityFunctionalityTest {

        @Test
        @DisplayName("Should persist with auto-generated Long ID")
        void shouldPersistWithAutoGeneratedLongId() {
            // Arrange
            BatchListEntity batchList = new BatchListEntity();
            batchList.addResource("/espi/1_1/resource/UsagePoint/3f7a2c91-4e8d-5b06-9a1c-7d2e4f8b3c15");

            // Act
            BatchListEntity saved = batchListRepository.save(batchList);
            flushAndClear();

            // Assert
            assertThat(saved.getId()).isNotNull();
            assertThat(saved.getId()).isInstanceOf(Long.class);
            assertThat(saved.getResourceCount()).isEqualTo(1);
        }
    }
}
