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

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Parent of every openespi-common PostgreSQL repository test (#376): the run's one PostgreSQL container
 * ({@link SharedContainers#postgres()}) and one cached Spring context for all of them.
 *
 * <p>Subclasses add no {@code @ActiveProfiles}, {@code @DynamicPropertySource} or container of their own: any of
 * those gives the class a Spring context of its own again ({@link ContainerLifecycleGuardTest}).
 */
@ActiveProfiles({"test", "test-postgresql"})
public abstract class AbstractPostgreSqlIntegrationTest extends BaseTestContainersTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> SharedContainers.postgres().getJdbcUrl());
        registry.add("spring.datasource.username", () -> SharedContainers.postgres().getUsername());
        registry.add("spring.datasource.password", () -> SharedContainers.postgres().getPassword());
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }
}
