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

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps openespi-common's database tests on one container and one Spring context per database (#376).
 *
 * <p>A class that starts its own container, or adds its own profile or datasource properties, gets a Spring context
 * of its own again, and the run pays for another container start and another Flyway migration.
 */
class ContainerLifecycleGuardTest {

    private static final Predicate<Class<?>> SHARED_PARENT = c -> c == AbstractMySqlIntegrationTest.class
            || c == AbstractPostgreSqlIntegrationTest.class;

    @Test
    void noTestClassManagesItsOwnContainer() {
        assertThat(testClasses())
                .filteredOn(c -> c.getDeclaredAnnotation(Testcontainers.class) != null
                        || Arrays.stream(c.getDeclaredFields()).anyMatch(f -> f.isAnnotationPresent(Container.class)))
                .isEmpty();
    }

    @Test
    void everyDatabaseIntegrationTestExtendsItsSharedParent() {
        assertThat(testClasses())
                .filteredOn(c -> c.getSimpleName().endsWith("MySQLIntegrationTest"))
                .isNotEmpty()
                .allMatch(AbstractMySqlIntegrationTest.class::isAssignableFrom);
        assertThat(testClasses())
                .filteredOn(c -> c.getSimpleName().endsWith("PostgreSQLIntegrationTest"))
                .isNotEmpty()
                .allMatch(AbstractPostgreSqlIntegrationTest.class::isAssignableFrom);
    }

    @Test
    void onlyTheSharedParentsConfigureTheirContext() {
        assertThat(testClasses())
                .filteredOn(c -> AbstractMySqlIntegrationTest.class.isAssignableFrom(c)
                        || AbstractPostgreSqlIntegrationTest.class.isAssignableFrom(c))
                .filteredOn(SHARED_PARENT.negate())
                // Declared, not inherited: @ActiveProfiles is @Inherited, so every subclass "has" the parent's
                .filteredOn(c -> c.getDeclaredAnnotation(ActiveProfiles.class) != null
                        || Arrays.stream(c.getDeclaredMethods())
                                .anyMatch(m -> m.isAnnotationPresent(DynamicPropertySource.class)))
                .isEmpty();
    }

    /** Every class under {@code org.greenbuttonalliance.espi.common}, abstract and nested ones included. */
    private static List<Class<?>> testClasses() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                return true;
            }
        };
        scanner.addIncludeFilter((reader, factory) -> true);
        return scanner.findCandidateComponents("org.greenbuttonalliance.espi.common").stream()
                .<Class<?>>map(definition -> load(definition.getBeanClassName()))
                .toList();
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name, false, ContainerLifecycleGuardTest.class.getClassLoader());
        }
        catch (ClassNotFoundException e) {
            throw new IllegalStateException(name, e);
        }
    }
}
