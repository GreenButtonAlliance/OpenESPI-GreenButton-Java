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
import org.testcontainers.lifecycle.Startable;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@link StartOnce}: the shared containers start once, and a failed start is reported to every caller (#376). */
class StartOnceTest {

    @Test
    void startsOnTheFirstCallOnly() {
        AtomicInteger starts = new AtomicInteger();
        StartOnce<Startable> once = new StartOnce<>("MySQL", () -> new FakeContainer(starts, null));

        assertThat(once.get()).isSameAs(once.get());
        assertThat(starts).hasValue(1);
    }

    /** Every later caller sees which container is missing and why, not a bare NoClassDefFoundError. */
    @Test
    void aFailedStartIsReportedToEveryCaller() {
        AtomicInteger starts = new AtomicInteger();
        RuntimeException dockerDown = new RuntimeException("Could not find a valid Docker environment");
        StartOnce<Startable> once = new StartOnce<>("PostgreSQL", () -> new FakeContainer(starts, dockerDown));

        assertThatThrownBy(once::get).isSameAs(dockerDown);
        assertThatIllegalStateException()
                .isThrownBy(once::get)
                .withMessageContaining("PostgreSQL container failed to start earlier in this run")
                .withCause(dockerDown);
        assertThat(starts).hasValue(1);
    }

    /** An Error (e.g. ExceptionInInitializerError from Docker client setup) is remembered too, not retried (round 2). */
    @Test
    void aStartThatFailsWithAnErrorIsNotRetried() {
        AtomicInteger starts = new AtomicInteger();
        ExceptionInInitializerError setupFailed = new ExceptionInInitializerError("Docker client setup failed");
        StartOnce<Startable> once = new StartOnce<>("MySQL", () -> new FakeContainer(starts, setupFailed));

        assertThatThrownBy(once::get).isSameAs(setupFailed);
        assertThatIllegalStateException()
                .isThrownBy(once::get)
                .withMessageContaining("MySQL container failed to start earlier in this run")
                .withCause(setupFailed);
        assertThat(starts).hasValue(1);
    }

    private record FakeContainer(AtomicInteger starts, Throwable failure) implements Startable {

        @Override
        public void start() {
            starts.incrementAndGet();
            if (failure instanceof RuntimeException e) {
                throw e;
            }
            if (failure instanceof Error e) {
                throw e;
            }
        }

        @Override
        public void stop() {
        }
    }
}
