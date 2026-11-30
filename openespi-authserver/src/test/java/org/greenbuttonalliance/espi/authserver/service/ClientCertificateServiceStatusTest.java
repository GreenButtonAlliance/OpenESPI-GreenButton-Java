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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.greenbuttonalliance.espi.authserver.config.ClientCertificateAuthenticationConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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

		ListAppender<ILoggingEvent> log = new ListAppender<>();
		Logger logger = (Logger) LoggerFactory.getLogger(ClientCertificateService.class);
		log.start();
		logger.addAppender(log);
		try {
			assertThat(new boolean[] {service.isClientActive("active-client"), service.isClientActive("locked-client"),
					service.isClientActive("broken-client")})
					.containsExactly(true, false, false);
		} finally {
			logger.detachAppender(log);
		}
		verifyNoInteractions(jdbcTemplate);
		// #345 review: the database error is logged as a warning with its exception, not as an unknown client
		assertThat(log.list).singleElement()
				.returns(Level.WARN, ILoggingEvent::getLevel)
				.returns("Could not read the status of client broken-client; the certificate is refused",
						ILoggingEvent::getFormattedMessage)
				.extracting(event -> event.getThrowableProxy().getClassName())
				.isEqualTo(DataAccessResourceFailureException.class.getName());
	}
}
