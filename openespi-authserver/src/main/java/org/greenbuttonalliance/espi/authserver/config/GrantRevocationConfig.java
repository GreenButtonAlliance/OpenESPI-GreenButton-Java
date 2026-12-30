/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.config;

import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationProperties;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Registers the retry job for grant revocations the Data Custodian has not yet acknowledged (#429).
 *
 * <p>Active unless {@code espi.authserver.grant-revocation.enabled=false}; runs with a fixed delay of
 * {@code interval} after an {@code initial-delay}. The after-commit send does not depend on this job.</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(GrantRevocationProperties.class)
@ConditionalOnProperty(prefix = "espi.authserver.grant-revocation", name = "enabled",
		havingValue = "true", matchIfMissing = true)
public class GrantRevocationConfig implements SchedulingConfigurer {

	private static final Logger logger = LoggerFactory.getLogger(GrantRevocationConfig.class);

	private final GrantRevocationProperties properties;
	private final ObjectProvider<GrantRevocationSender> sender;

	public GrantRevocationConfig(GrantRevocationProperties properties, ObjectProvider<GrantRevocationSender> sender) {
		this.properties = properties;
		this.sender = sender;
	}

	@Override
	public void configureTasks(ScheduledTaskRegistrar registrar) {
		registrar.addFixedDelayTask(new FixedDelayTask(this::runSendDue, properties.interval(),
				properties.initialDelay()));
	}

	private void runSendDue() {
		try {
			sender.getObject().sendDue();
		}
		catch (RuntimeException e) {
			// keep the schedule alive; only the exception type is logged, its message may name the grant
			logger.error("Grant revocation retry run failed ({})", e.getClass().getSimpleName());
		}
	}
}
