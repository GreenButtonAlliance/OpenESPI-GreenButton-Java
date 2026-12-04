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

package org.greenbuttonalliance.espi.common.test;


import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.beans.factory.annotation.Autowired;

import jakarta.validation.Validator;

/**
 * Base class for TestContainers integration tests.
 *
 * This abstract class provides:
 * - DataJpaTest configuration with real databases
 * - TestEntityManager for direct entity operations
 * - Validator for constraint testing
 *
 * Tests extend {@link AbstractMySqlIntegrationTest} or {@link AbstractPostgreSqlIntegrationTest}, which take the
 * run's one container per database from {@link SharedContainers} (#376).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = org.greenbuttonalliance.espi.common.TestApplication.class)
@ActiveProfiles("test")
public abstract class BaseTestContainersTest {

    /**
     * TestEntityManager for direct entity operations in tests.
     */
    @Autowired
    protected TestEntityManager entityManager;

    /**
     * Bean validator for testing validation constraints.
     */
    protected Validator validator = jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator();

    /**
     * Flushes and clears the entity manager to ensure database synchronization.
     */
    protected void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    /**
     * Persists an entity and flushes to ensure it's saved to the database.
     *
     * @param entity Entity to persist
     * @param <T> Entity type
     * @return Persisted entity
     */
    protected <T> T persistAndFlush(T entity) {
        T persisted = entityManager.persistAndFlush(entity);
        entityManager.clear();
        return persisted;
    }

    /**
     * Merges a detached entity and flushes to ensure updates are persisted.
     * Use this for updating entities between operations where the context was cleared.
     *
     * @param entity Detached or managed entity with modifications
     * @param <T> Entity type
     * @return Managed, updated entity
     */
    protected <T> T mergeAndFlush(T entity) {
        T managed = entityManager.merge(entity);
        entityManager.flush();
        entityManager.clear();
        return managed;
    }
}