/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel;

import org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #251: a refused back-channel request leaves no rejected value (a client secret, an access token) in the log, even
 * where devtools' defaults apply, as in {@code mvn spring-boot:run}. Devtools adds no defaults in a test, so
 * {@link DevtoolsDefaults} adds the one that matters where devtools does: last, below {@code application.yml}.
 * While {@code WebConfiguration} has {@code @EnableWebMvc}, Boot's MVC auto-configuration, which reads the property,
 * is off; the log test then holds whatever its value, and the property keeps it holding without the annotation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = BackchannelRejectedValueLogTest.DevtoolsDefaults.class)
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("A refused back-channel request's values stay out of the log (#251)")
class BackchannelRejectedValueLogTest {

	/** Not storable (not printable ASCII), so the request is refused with the value in the validation exception. */
	private static final String REJECTED = "example-rejected-value";

	private static final String LOG_RESOLVED = "spring.mvc.log-resolved-exception";

	@Autowired private MockMvc mockMvc;
	@Autowired private Environment environment;

	@Test
	@DisplayName("application.yml overrides the devtools default")
	void applicationYmlOverridesTheDevtoolsDefault() {
		assertThat(environment.getProperty(LOG_RESOLVED, Boolean.class)).isFalse();
	}

	@Test
	@DisplayName("an invalid client_secret is not logged")
	void anInvalidClientSecretIsNotLogged(CapturedOutput output) throws Exception {
		mockMvc.perform(post("/internal/backchannel/v1/application-information")
						.with(httpBasic("as-backchannel", "dev-only-backchannel-secret-not-for-deployment"))
						.contentType(MediaType.APPLICATION_JSON)
						.content(RegistrationRequests.application().put("client_secret", REJECTED + "\u00e9").toString()))
				.andExpect(status().isBadRequest());

		assertThat(output.getAll()).doesNotContain(REJECTED);
	}

	static class DevtoolsDefaults implements ApplicationContextInitializer<ConfigurableApplicationContext> {

		@Override
		public void initialize(ConfigurableApplicationContext context) {
			context.getEnvironment().getPropertySources().addLast(
					new MapPropertySource("devtools", Map.of(LOG_RESOLVED, "true")));
		}
	}
}
