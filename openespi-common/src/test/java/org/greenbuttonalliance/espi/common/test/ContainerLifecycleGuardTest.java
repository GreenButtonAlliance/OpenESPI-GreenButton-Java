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
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.TestPropertySources;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.lifecycle.Startable;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps openespi-common's database tests on one container and one Spring context per database (#376).
 *
 * <p>A class that starts its own container, or adds its own profile, properties, beans or context settings, gets a
 * Spring context of its own again, and the run pays for another context start (and with its own container, another
 * container start and Flyway migration).
 */
class ContainerLifecycleGuardTest {

    /** Every class under {@code org.greenbuttonalliance.espi.common}, abstract and nested ones included; scanned once. */
    private static final List<Class<?>> TEST_CLASSES = scan();

    /** Class-level annotations that change a Spring test context's cache key (repeated ones sit in a container). */
    private static final Set<Class<? extends Annotation>> CONTEXT_ANNOTATIONS = Set.of(ActiveProfiles.class,
            TestPropertySource.class, TestPropertySources.class, Import.class, DirtiesContext.class,
            ContextConfiguration.class, SpringBootTest.class);

    /** Bean overrides ({@code @MockitoBean}, {@code @MockitoSpyBean}, {@code @TestBean}), on a field or the class. */
    private static final String BEAN_OVERRIDE_PACKAGE = "org.springframework.test.context.bean.override";

    /** A container field anywhere but {@link StartOnce} starts a container of its own, annotated or not. */
    @Test
    void noTestClassManagesItsOwnContainer() {
        assertThat(TEST_CLASSES)
                .filteredOn(c -> c != StartOnce.class)
                .filteredOn(c -> c.getDeclaredAnnotation(Testcontainers.class) != null
                        || Arrays.stream(c.getDeclaredFields()).anyMatch(f -> f.isAnnotationPresent(Container.class)
                                || Startable.class.isAssignableFrom(f.getType())))
                .isEmpty();
    }

    @Test
    void everyDatabaseIntegrationTestExtendsItsSharedParent() {
        assertThat(TEST_CLASSES).satisfies(
                all -> assertThat(all)
                        .filteredOn(c -> c.getSimpleName().endsWith("MySQLIntegrationTest"))
                        .isNotEmpty()
                        .allMatch(AbstractMySqlIntegrationTest.class::isAssignableFrom),
                all -> assertThat(all)
                        .filteredOn(c -> c.getSimpleName().endsWith("PostgreSQLIntegrationTest"))
                        .isNotEmpty()
                        .allMatch(AbstractPostgreSqlIntegrationTest.class::isAssignableFrom));
    }

    /** Whatever its name: a container test that skips the shared parents would set up its own database (review). */
    @Test
    void everyContainerTestExtendsASharedParent() {
        assertThat(TEST_CLASSES)
                .filteredOn(BaseTestContainersTest.class::isAssignableFrom)
                .filteredOn(c -> c != BaseTestContainersTest.class)
                .isNotEmpty()
                .allMatch(c -> AbstractMySqlIntegrationTest.class.isAssignableFrom(c)
                        || AbstractPostgreSqlIntegrationTest.class.isAssignableFrom(c));
    }

    /** Subclasses and their {@code @Nested} classes add nothing that gives them a Spring context of their own. */
    @Test
    void onlyTheSharedParentsConfigureTheirContext() {
        assertThat(TEST_CLASSES)
                .filteredOn(ContainerLifecycleGuardTest::isInContainerTest)
                .filteredOn(c -> c != BaseTestContainersTest.class
                        && c != AbstractMySqlIntegrationTest.class
                        && c != AbstractPostgreSqlIntegrationTest.class)
                .filteredOn(ContainerLifecycleGuardTest::configuresItsOwnContext)
                .isEmpty();
    }

    /** The class, or a class it is nested in, extends {@link BaseTestContainersTest}. */
    private static boolean isInContainerTest(Class<?> type) {
        return Stream.<Class<?>>iterate(type, c -> c != null, Class::getEnclosingClass)
                .anyMatch(BaseTestContainersTest.class::isAssignableFrom);
    }

    // Declared, not inherited: @ActiveProfiles is @Inherited, so every subclass "has" the parent's
    private static boolean configuresItsOwnContext(Class<?> type) {
        return Arrays.stream(type.getDeclaredAnnotations()).anyMatch(ContainerLifecycleGuardTest::changesTheContext)
                || Arrays.stream(type.getDeclaredMethods()).anyMatch(m -> m.isAnnotationPresent(DynamicPropertySource.class))
                || Arrays.stream(type.getDeclaredFields()).anyMatch(ContainerLifecycleGuardTest::overridesABean);
    }

    /** Listed, a bean override, or a Spring Boot test slice or auto-configuration ({@code @DataJpaTest}, {@code @AutoConfigure...}). */
    private static boolean changesTheContext(Annotation annotation) {
        String pkg = annotation.annotationType().getPackageName();
        return CONTEXT_ANNOTATIONS.contains(annotation.annotationType())
                || pkg.startsWith(BEAN_OVERRIDE_PACKAGE)
                || (pkg.startsWith("org.springframework.boot") && pkg.contains(".autoconfigure"));
    }

    private static boolean overridesABean(AnnotatedElement field) {
        return Arrays.stream(field.getDeclaredAnnotations())
                .anyMatch(a -> a.annotationType().getPackageName().startsWith(BEAN_OVERRIDE_PACKAGE));
    }

    private static List<Class<?>> scan() {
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
