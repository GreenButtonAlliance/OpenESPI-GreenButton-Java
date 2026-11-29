/*
 * Copyright 2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.authserver.service;

import org.greenbuttonalliance.espi.authserver.config.ClientCertificateAuthenticationConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * #345 review: certificate validation asks {@link ClientStatusService} whether the client is active, the same rule
 * as the token endpoint, so a running lock refuses the certificate and a timed suspension that has ended does not.
 */
@DisplayName("ClientCertificateService client status (#345 review)")
class ClientCertificateServiceStatusTest {

	private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
	private final ClientStatusService clientStatus = mock(ClientStatusService.class);
	private final ClientCertificateService service = new ClientCertificateService(jdbcTemplate,
			mock(ClientCertificateAuthenticationConfig.class), clientStatus);

	@Test
	@DisplayName("the client is active exactly when ClientStatusService says so, and a database error refuses it")
	void activeAsClientStatusServiceSays() {
		when(clientStatus.isActiveClientId("active-client")).thenReturn(true);
		when(clientStatus.isActiveClientId("locked-client")).thenReturn(false);
		when(clientStatus.isActiveClientId("broken-client"))
				.thenThrow(new DataAccessResourceFailureException("database down"));

		assertThat(new boolean[] {service.isClientActive("active-client"), service.isClientActive("locked-client"),
				service.isClientActive("broken-client")})
				.containsExactly(true, false, false);
		verifyNoInteractions(jdbcTemplate);
	}
}
