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

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel;

import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc tests for {@code POST /internal/backchannel/v1/authorizations/token-refreshed} (#415): the
 * AS tells the DC each refreshed access token's expiry. Every refusal is one fixed body.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TokenRefreshedControllerTest {

	private static final String URL = "/internal/backchannel/v1/authorizations/token-refreshed";
	private static final String CLIENT_ID = "as-backchannel";
	private static final String CLIENT_SECRET = "dev-only-backchannel-secret-not-for-deployment";
	private static final String VALID_BODY = """
			{"correlation_id": "corr-7f3a1c20", "expires_at": "2027-02-01T11:00:00Z"}
			""";
	private static final String FIXED_400 =
			"{\"error\":\"invalid_request\",\"error_description\":\"The request is not valid\"}";

	private static final String FIXED_404 =
			"{\"error\":\"not_found\",\"error_description\":\"The request cannot be processed\"}";
	private static final tools.jackson.databind.ObjectMapper MAPPER = new tools.jackson.databind.ObjectMapper();

	@Autowired private MockMvc mockMvc;

	@MockitoBean private SubscriptionProvisioningService provisioningService;

	@Test
	void aRecordedRefreshIs204() throws Exception {
		when(provisioningService.recordTokenRefresh(eq("corr-7f3a1c20"), eq(Instant.parse("2027-02-01T11:00:00Z")),
				any(Instant.class))).thenReturn(true);

		String body = mockMvc.perform(post(URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
				.andExpect(status().isNoContent())
				.andReturn().getResponse().getContentAsString();

		assertThat(body).isEmpty();
	}

	@Test
	void everyRefusalIsOneFixedNotFoundBody() throws Exception {
		// the service answers false for an unknown correlation id, a client Authorization, a grant that is not
		// ACTIVE and one outside its term: the controller cannot tell which, so the body cannot either
		when(provisioningService.recordTokenRefresh(any(), any(), any())).thenReturn(false);

		var response = mockMvc.perform(post(URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
				.andExpect(status().isNotFound())
				.andReturn().getResponse();

		assertThat(MAPPER.readTree(response.getContentAsString()))
				.isEqualTo(MAPPER.readTree(FIXED_404));
		assertThat(response.getContentAsString()).doesNotContain("corr-7f3a1c20");
	}

	@Test
	void withoutBackchannelCredentialsIs401() throws Exception {
		mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(provisioningService);
	}

	@Test
	void aMalformedRequestIsOneFixed400BodyThatEchoesNothing() throws Exception {
		for (String bad : new String[] {
				"{}",
				"{\"correlation_id\": \"\", \"expires_at\": \"2027-02-01T11:00:00Z\"}",
				"{\"correlation_id\": \"secret-corr\"}",
				"{\"correlation_id\": \"secret-corr\", \"expires_at\": \"not-a-date\"}",
				"{\"correlation_id\": \"" + "c".repeat(65) + "\", \"expires_at\": \"2027-02-01T11:00:00Z\"}",
				"not json"}) {
			String body = mockMvc.perform(post(URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
							.contentType(MediaType.APPLICATION_JSON).content(bad))
					.andExpect(status().isBadRequest())
					.andReturn().getResponse().getContentAsString();
			assertThat(MAPPER.readTree(body)).isEqualTo(MAPPER.readTree(FIXED_400));
		}
		verifyNoInteractions(provisioningService);
	}

	@Test
	void anExpiryAfterYear9999IsTheFixed400AndNeverReachesTheService() throws Exception {
		String body = mockMvc.perform(post(URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"correlation_id\": \"corr-7f3a1c20\", \"expires_at\": \"+1000000000-01-01T00:00:00Z\"}"))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();

		assertThat(MAPPER.readTree(body)).isEqualTo(MAPPER.readTree(FIXED_400));
		verifyNoInteractions(provisioningService);
	}

	@Test
	void theLastSecondOfYear9999IsAccepted() throws Exception {
		when(provisioningService.recordTokenRefresh(any(), any(), any())).thenReturn(true);

		mockMvc.perform(post(URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"correlation_id\": \"corr-7f3a1c20\", \"expires_at\": \"9999-12-31T23:59:59Z\"}"))
				.andExpect(status().isNoContent());
	}

	@Test
	void anUnsupportedContentTypeIsTheFixed400Body() throws Exception {
		String body = mockMvc.perform(post(URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.TEXT_PLAIN).content(VALID_BODY))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();

		assertThat(MAPPER.readTree(body)).isEqualTo(MAPPER.readTree(FIXED_400));
		verifyNoInteractions(provisioningService);
	}

	// --- token-issued: the AS saved the grant's first token -------------------------------------------------------

	private static final String ISSUED_URL = "/internal/backchannel/v1/authorizations/token-issued";

	@Test
	void anActivatedGrantIs204() throws Exception {
		when(provisioningService.activateCustomerGrant("corr-7f3a1c20")).thenReturn(true);

		String body = mockMvc.perform(post(ISSUED_URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content("{\"correlation_id\": \"corr-7f3a1c20\"}"))
				.andExpect(status().isNoContent())
				.andReturn().getResponse().getContentAsString();

		assertThat(body).isEmpty();
	}

	@Test
	void aGrantThatCannotBeActivatedIsTheFixedNotFoundBody() throws Exception {
		when(provisioningService.activateCustomerGrant(any())).thenReturn(false);

		String body = mockMvc.perform(post(ISSUED_URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content("{\"correlation_id\": \"corr-7f3a1c20\"}"))
				.andExpect(status().isNotFound())
				.andReturn().getResponse().getContentAsString();

		assertThat(MAPPER.readTree(body)).isEqualTo(MAPPER.readTree(FIXED_404));
		assertThat(body).doesNotContain("corr-7f3a1c20");
	}

	@Test
	void tokenIssuedWithoutBackchannelCredentialsIs401() throws Exception {
		mockMvc.perform(post(ISSUED_URL).contentType(MediaType.APPLICATION_JSON)
						.content("{\"correlation_id\": \"corr-7f3a1c20\"}"))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(provisioningService);
	}

	@Test
	void aMalformedTokenIssuedRequestIsTheFixed400Body() throws Exception {
		for (String bad : new String[] {"{}", "{\"correlation_id\": \"\"}",
				"{\"correlation_id\": \"" + "c".repeat(65) + "\"}", "not json"}) {
			String body = mockMvc.perform(post(ISSUED_URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
							.contentType(MediaType.APPLICATION_JSON).content(bad))
					.andExpect(status().isBadRequest())
					.andReturn().getResponse().getContentAsString();
			assertThat(MAPPER.readTree(body)).isEqualTo(MAPPER.readTree(FIXED_400));
		}
		verifyNoInteractions(provisioningService);
	}

	// --- revoked: the AS ended the grant (#429) -------------------------------------------------------------------

	private static final String REVOKED_URL = "/internal/backchannel/v1/authorizations/revoked";

	@Test
	void aRevokedGrantIs204() throws Exception {
		when(provisioningService.revokeCustomerGrant("corr-7f3a1c20")).thenReturn(true);

		String body = mockMvc.perform(post(REVOKED_URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content("{\"correlation_id\": \"corr-7f3a1c20\"}"))
				.andExpect(status().isNoContent())
				.andReturn().getResponse().getContentAsString();

		assertThat(body).isEmpty();
	}

	@Test
	void aGrantThatCannotBeRevokedIsTheFixedNotFoundBody() throws Exception {
		when(provisioningService.revokeCustomerGrant(any())).thenReturn(false);

		String body = mockMvc.perform(post(REVOKED_URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content("{\"correlation_id\": \"corr-7f3a1c20\"}"))
				.andExpect(status().isNotFound())
				.andReturn().getResponse().getContentAsString();

		assertThat(MAPPER.readTree(body)).isEqualTo(MAPPER.readTree(FIXED_404));
		assertThat(body).doesNotContain("corr-7f3a1c20");
	}

	@Test
	void revokedWithoutBackchannelCredentialsIs401() throws Exception {
		mockMvc.perform(post(REVOKED_URL).contentType(MediaType.APPLICATION_JSON)
						.content("{\"correlation_id\": \"corr-7f3a1c20\"}"))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(provisioningService);
	}

	@Test
	void aMalformedRevokedRequestIsTheFixed400Body() throws Exception {
		for (String bad : new String[] {"{}", "{\"correlation_id\": \"\"}", "{\"correlation_id\": \"  \"}",
				"{\"correlation_id\": \"" + "c".repeat(65) + "\"}", "not json"}) {
			String body = mockMvc.perform(post(REVOKED_URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
							.contentType(MediaType.APPLICATION_JSON).content(bad))
					.andExpect(status().isBadRequest())
					.andReturn().getResponse().getContentAsString();
			assertThat(MAPPER.readTree(body)).isEqualTo(MAPPER.readTree(FIXED_400));
		}
		verifyNoInteractions(provisioningService);
	}

	@Test
	void theServiceIsAskedWithTheCurrentTime() throws Exception {
		when(provisioningService.recordTokenRefresh(any(), any(), any())).thenReturn(true);
		Instant before = Instant.now();

		mockMvc.perform(post(URL).with(httpBasic(CLIENT_ID, CLIENT_SECRET))
				.contentType(MediaType.APPLICATION_JSON).content(VALID_BODY));

		var captor = org.mockito.ArgumentCaptor.forClass(Instant.class);
		verify(provisioningService).recordTokenRefresh(any(), any(), captor.capture());
		assertThat(captor.getValue()).isBetween(before, Instant.now());
	}
}
