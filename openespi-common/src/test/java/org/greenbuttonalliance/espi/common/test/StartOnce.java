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
 * <p>If the start fails, the first caller gets the original exception and every later caller an
 * {@link IllegalStateException} with it as the cause, so each test class in the run reports why the database is
 * missing. A static-initializer holder would give the later classes a bare {@code NoClassDefFoundError}.
 */
final class StartOnce<T extends Startable> {

    private final Supplier<T> factory;
    private T container;
    private RuntimeException failure;

    StartOnce(Supplier<T> factory) {
        this.factory = factory;
    }

    synchronized T get() {
        if (failure != null) {
            throw new IllegalStateException("The container failed to start earlier in this run", failure);
        }
        if (container == null) {
            try {
                T started = factory.get();
                started.start();
                container = started;
            }
            catch (RuntimeException e) {
                failure = e;
                throw e;
            }
        }
        return container;
    }
}
