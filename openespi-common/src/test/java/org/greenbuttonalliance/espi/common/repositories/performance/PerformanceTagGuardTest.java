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

package org.greenbuttonalliance.espi.common.repositories.performance;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PerformanceConstraintTest} is a load test with timing assertions: it runs only in the {@code performance}
 * group (its own CI job, or {@code -Dgroups=performance}), and keeps one Spring context for all its methods (#376).
 */
class PerformanceTagGuardTest {

    @Test
    void thePerformanceTestIsTaggedAndKeepsItsContext() {
        assertThat(PerformanceConstraintTest.class)
                .hasAnnotation(Tag.class)
                .matches(c -> !c.isAnnotationPresent(DirtiesContext.class), "has no @DirtiesContext");
        assertThat(PerformanceConstraintTest.class.getAnnotation(Tag.class))
                .extracting(Tag::value)
                .isEqualTo("performance");
    }
}
