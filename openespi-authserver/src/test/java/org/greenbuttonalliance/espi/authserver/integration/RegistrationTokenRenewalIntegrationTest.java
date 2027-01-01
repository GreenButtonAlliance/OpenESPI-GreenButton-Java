/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.integration;

import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** #251: renewal of the registration access token, on MySQL. */
@DisplayName("#251: renewal of the registration access token (MySQL)")
class RegistrationTokenRenewalIntegrationTest extends AbstractAuthserverIntegrationTest
		implements RegistrationTokenRenewalScenarios {

	@Autowired
	private ApplicationContext context;

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@Override
	public ApplicationContext context() {
		return context;
	}

	/** As in {@code application-testcontainers.yml}. */
	@Override
	public String registrarSecret() {
		return "registrar-test-secret";
	}

	@Override
	public void refreshStatistics() {
		jdbc().execute("ANALYZE TABLE oauth2_authorization");
	}
}
