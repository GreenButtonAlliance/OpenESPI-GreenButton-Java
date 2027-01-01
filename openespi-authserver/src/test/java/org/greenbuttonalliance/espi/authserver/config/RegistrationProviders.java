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

import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.registration.EspiClientRegistrationProvider;
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.transaction.PlatformTransactionManager;

/** #251: more registration providers, wired as the endpoint's own, to stand for more AS instances on one database. */
public final class RegistrationProviders {

	private RegistrationProviders() {
	}

	/** A provider as another AS instance has it: the same database, its own single-use registry. */
	public static EspiClientRegistrationProvider ofAnotherInstance(ApplicationContext context) {
		return context.getBean(AuthorizationServerConfig.class).clientRegistrationProvider(
				context.getBean(RegisteredClientRepository.class), context.getBean(OAuth2AuthorizationService.class),
				context.getBean(PasswordEncoder.class), context.getBean(ClientMetadataValidator.class),
				context.getBean(RegistrationMetadataDao.class), context.getBean(DataCustodianBackchannelClient.class),
				context.getBean(JdbcTemplate.class), context.getBean(PlatformTransactionManager.class),
				context.getBean(AuthorizationServerSettings.class));
	}
}
