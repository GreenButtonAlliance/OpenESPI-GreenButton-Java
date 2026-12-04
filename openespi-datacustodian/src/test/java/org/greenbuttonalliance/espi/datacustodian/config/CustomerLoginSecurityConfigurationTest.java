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

package org.greenbuttonalliance.espi.datacustodian.config;

import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for {@link CustomerLoginSecurityConfiguration}'s SecurityFilterChain — the
 * customer / custodian form login surface. Covers: unauthenticated GET renders the form, good
 * customer / admin POSTs authenticate, bad creds fail, CSRF is required, the {@code return_to}
 * parameter is honored on success.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerLoginSecurityConfigurationTest {

	private static final String ADMIN_USERNAME = "test-admin";
	private static final String CUSTOMER_USERNAME = "test-customer";
	private static final String PASSWORD = "secret123";

	@Autowired private MockMvc mockMvc;
	@Autowired private RetailCustomerRepository repository;
	@Autowired private PasswordEncoder customerPasswordEncoder;
	@Autowired private RetailCustomerFactory retailCustomerFactory;

	@BeforeEach
	void seedTestUsers() {
		if (repository.findByUsername(ADMIN_USERNAME).isEmpty()) {
			repository.save(buildUser(ADMIN_USERNAME, RetailCustomerEntity.ROLE_CUSTODIAN));
		}
		if (repository.findByUsername(CUSTOMER_USERNAME).isEmpty()) {
			repository.save(buildUser(CUSTOMER_USERNAME, RetailCustomerEntity.ROLE_USER));
		}
	}

	@Test
	void unauthenticated_get_login_renders_form() throws Exception {
		mockMvc.perform(get("/login"))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("name=\"username\"")))
				.andExpect(content().string(containsString("name=\"password\"")));
	}

	@Test
	void good_admin_credentials_authenticate() throws Exception {
		// Note: Spring Security 7 augments the Authentication with a FactorGrantedAuthority
		// (FACTOR_PASSWORD) beyond the role authorities. Don't assert exact authorities; verify
		// authenticated state + redirect, and assert the role-authority membership separately.
		mockMvc.perform(formLogin("/login").user(ADMIN_USERNAME).password(PASSWORD))
				.andExpect(authenticated().withUsername(ADMIN_USERNAME))
				.andExpect(authenticated().withAuthentication(auth ->
						org.assertj.core.api.Assertions.assertThat(auth.getAuthorities())
								.extracting(Object::toString)
								.contains(RetailCustomerEntity.ROLE_CUSTODIAN)))
				.andExpect(redirectedUrl("/custodian/home"));
	}

	@Test
	void good_customer_credentials_authenticate() throws Exception {
		// Role-aware landing (#173): a retail customer (ROLE_USER) lands on their self-service
		// authorizations page, not the custodian-only dashboard.
		mockMvc.perform(formLogin("/login").user(CUSTOMER_USERNAME).password(PASSWORD))
				.andExpect(authenticated().withUsername(CUSTOMER_USERNAME))
				.andExpect(redirectedUrl("/customer/authorizations"));
	}

	@Test
	void bad_credentials_fail() throws Exception {
		mockMvc.perform(formLogin("/login").user(ADMIN_USERNAME).password("wrong"))
				.andExpect(unauthenticated())
				.andExpect(redirectedUrl("/login?error"));
	}

	@Test
	void post_login_without_csrf_is_rejected() throws Exception {
		mockMvc.perform(post("/login")
						.param("username", ADMIN_USERNAME)
						.param("password", PASSWORD))
				.andExpect(status().isForbidden())
				.andExpect(unauthenticated());
	}

	@Test
	void return_to_path_honored_on_successful_authentication() throws Exception {
		mockMvc.perform(post("/login")
						.with(csrf())
						.param("username", ADMIN_USERNAME)
						.param("password", PASSWORD)
						.param("return_to", "/custodian/retailcustomers/form"))
				.andExpect(authenticated())
				.andExpect(redirectedUrl("/custodian/retailcustomers/form"));
	}

	@Test
	void return_to_open_redirect_is_rejected() throws Exception {
		mockMvc.perform(post("/login")
						.with(csrf())
						.param("username", ADMIN_USERNAME)
						.param("password", PASSWORD)
						.param("return_to", "//evil.example.com/steal"))
				.andExpect(authenticated())
				.andExpect(redirectedUrl("/custodian/home"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"https://evil.example.com/steal", "/\\evil.example.com/steal", "javascript:alert(1)"})
	void return_to_that_is_not_a_same_origin_path_is_ignored(String returnTo) throws Exception {
		mockMvc.perform(post("/login")
						.with(csrf())
						.param("username", ADMIN_USERNAME)
						.param("password", PASSWORD)
						.param("return_to", returnTo))
				.andExpect(authenticated())
				.andExpect(redirectedUrl("/custodian/home"));
	}

	@Test
	void customer_returns_to_the_interrupted_authorization_screen_after_login() throws Exception {
		// The AS delegation lands the unauthenticated customer on the Authorization Screen: the chain
		// saves that request and sends the browser to the login page.
		// A real query string (not .param()): the saved request rebuilds its URL from it.
		MvcResult interrupted = mockMvc.perform(get("/oauth/authorize-screen?handoff=signed-token")
						.accept(org.springframework.http.MediaType.TEXT_HTML)) // as a browser sends it
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"))
				.andReturn();
		MockHttpSession session = (MockHttpSession) interrupted.getRequest().getSession(false);

		mockMvc.perform(post("/login")
						.session(session)
						.with(csrf())
						.param("username", CUSTOMER_USERNAME)
						.param("password", PASSWORD))
				.andExpect(authenticated())
				.andExpect(redirectedUrlPattern("http://localhost/oauth/authorize-screen?handoff=signed-token*"));
	}

	private RetailCustomerEntity buildUser(String username, String role) {
		RetailCustomerEntity u = retailCustomerFactory.account(username, "First", "Last", null, role);
		u.setPassword(customerPasswordEncoder.encode(PASSWORD));
		u.setEnabled(Boolean.TRUE);
		u.setAccountLocked(Boolean.FALSE);
		return u;
	}
}
