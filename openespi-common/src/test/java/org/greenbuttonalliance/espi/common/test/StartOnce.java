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

import org.testcontainers.lifecycle.Startable;

import java.util.function.Supplier;

/**
 * A container started on the first {@link #get()} and returned to every later caller (#376).
 *
 * <p>If the start fails (an exception or an {@link Error}), it is not retried: the first caller gets the original and
 * every later caller an {@link IllegalStateException} naming the container, with the original as the cause. So each
 * Spring context that needs the database, and each application test, reports why it is missing; a static-initializer
 * holder gave them a bare {@code NoClassDefFoundError}. Classes that share one failed context get Spring's
 * "ApplicationContext failure threshold exceeded" instead: the cause is in the first class's report.
 */
final class StartOnce<T extends Startable> {

    private final String name;
    private final Supplier<T> factory;
    private T container;
    private Throwable failure;

    StartOnce(String name, Supplier<T> factory) {
        this.name = name;
        this.factory = factory;
    }

    synchronized T get() {
        if (failure != null) {
            throw new IllegalStateException("The " + name + " container failed to start earlier in this run", failure);
        }
        if (container == null) {
            try {
                T started = factory.get();
                started.start();
                container = started;
            }
            catch (RuntimeException | Error e) {
                // An Error too (e.g. ExceptionInInitializerError from the Docker client setup): never retried
                failure = e;
                throw e;
            }
        }
        return container;
    }
}
