/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.function.Predicate;

/**
 * Every line logged during a test, each with the stack trace logged with it; the ESPI loggers write {@code DEBUG} too.
 * Register it with {@code @RegisterExtension} to check what reaches the log of a deployed server, which logs at
 * {@code INFO}.
 */
public final class EspiLogs implements BeforeEachCallback, AfterEachCallback {

	private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
	private final Logger espi = (Logger) LoggerFactory.getLogger("org.greenbuttonalliance.espi");
	private ListAppender<ILoggingEvent> appender;
	private Level previousLevel;

	@Override
	public void beforeEach(ExtensionContext context) {
		previousLevel = espi.getLevel();
		espi.setLevel(Level.DEBUG);
		appender = new ListAppender<>();
		appender.start();
		root.addAppender(appender);
	}

	@Override
	public void afterEach(ExtensionContext context) {
		root.detachAppender(appender);
		espi.setLevel(previousLevel);
	}

	/** The lines a deployed server writes: {@code INFO} and above. */
	public List<String> aboveDebug() {
		return lines(event -> event.getLevel().isGreaterOrEqual(Level.INFO));
	}

	/** The lines at every level. */
	public List<String> all() {
		return lines(event -> true);
	}

	private List<String> lines(Predicate<ILoggingEvent> wanted) {
		return List.copyOf(appender.list).stream().filter(wanted)
				.map(event -> event.getFormattedMessage() + ThrowableProxyUtil.asString(event.getThrowableProxy()))
				.toList();
	}
}
