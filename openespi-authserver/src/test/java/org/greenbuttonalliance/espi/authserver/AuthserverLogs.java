/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver;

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
 * What the AS's own loggers write during a test, at {@code DEBUG} and above, each line with the stack trace logged
 * with it. Register it with {@code @RegisterExtension} to check what reaches the log of a deployed server, which
 * logs at {@code INFO} (#462).
 */
public final class AuthserverLogs implements BeforeEachCallback, AfterEachCallback {

	private final Logger logger = (Logger) LoggerFactory.getLogger(AuthserverLogs.class.getPackageName());
	private ListAppender<ILoggingEvent> appender;
	private Level previousLevel;

	@Override
	public void beforeEach(ExtensionContext context) {
		previousLevel = logger.getLevel();
		logger.setLevel(Level.DEBUG);
		appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
	}

	@Override
	public void afterEach(ExtensionContext context) {
		logger.detachAppender(appender);
		logger.setLevel(previousLevel);
	}

	/** The lines a deployed server writes: {@code INFO} and above. */
	public List<String> aboveDebug() {
		return lines(event -> event.getLevel().isGreaterOrEqual(Level.INFO));
	}

	/** The {@code DEBUG} lines only. */
	public List<String> debug() {
		return lines(event -> event.getLevel() == Level.DEBUG);
	}

	private List<String> lines(Predicate<ILoggingEvent> wanted) {
		return List.copyOf(appender.list).stream().filter(wanted)
				.map(event -> event.getFormattedMessage() + ThrowableProxyUtil.asString(event.getThrowableProxy()))
				.toList();
	}
}
