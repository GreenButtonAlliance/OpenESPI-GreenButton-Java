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

import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.TokenIssuedBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link EspiTokenResponseSuccessHandler}'s activation of a customer grant (#415): after the code
 * exchange of a customer grant is saved, the DC is told {@code token-issued}; never for a refresh or another grant.
 * An unknown outcome is asked once more; only a certain refusal, for an authorization with no refresh token, takes back
 * the token.
 */
class EspiTokenResponseSuccessHandlerTest {

	private static final String TOKEN_VALUE = "opaque-access-token-value";
	private static final String CORRELATION_ID = "corr-7f3a1c20";

	private final OAuth2AuthorizationService authorizationService = mock(OAuth2AuthorizationService.class);
	private final DataCustodianBackchannelClient backchannelClient = mock(DataCustodianBackchannelClient.class);
	private final EspiTokenResponseSuccessHandler handler =
			new EspiTokenResponseSuccessHandler(authorizationService, backchannelClient);

	private RegisteredClient client;
	private OAuth2AccessToken accessToken;

	@BeforeEach
	void setUp() {
		client = RegisteredClient.withId("rc-1")
				.clientId("third-party")
				.clientSecret("{noop}secret")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://tp.example/callback")
				.build();
		Instant now = Instant.now();
		accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, TOKEN_VALUE, now, now.plusSeconds(3600),
				Set.of("FB=1_3_4_5_15"));
	}

	/** A customer grant's saved authorization, with a refresh token (every CMD-certified Third Party has one). */
	private OAuth2Authorization customerGrant() {
		return customerGrantBuilder()
				.refreshToken(new OAuth2RefreshToken("opaque-refresh-token-value", Instant.now()))
				.build();
	}

	/** A customer grant whose client registered no {@code refresh_token}. */
	private OAuth2Authorization customerGrantWithoutRefreshToken() {
		return customerGrantBuilder().build();
	}

	private OAuth2Authorization.Builder customerGrantBuilder() {
		return OAuth2Authorization.withRegisteredClient(client)
				.principalName("customer")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB=1_3_4_5_15")
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, CORRELATION_ID)
				.token(accessToken);
	}

	private MockHttpServletResponse respond(String grantType) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth2/token");
		request.setParameter(OAuth2ParameterNames.GRANT_TYPE, grantType);
		MockHttpServletResponse response = new MockHttpServletResponse();
		OAuth2ClientAuthenticationToken principal =
				new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret");
		handler.onAuthenticationSuccess(request, response,
				new OAuth2AccessTokenAuthenticationToken(client, principal, accessToken, null, Map.of()));
		return response;
	}

	@Test
	@DisplayName("a customer grant's code exchange: token-issued with its correlation id, before the response is written")
	void codeExchangeOfACustomerGrantActivatesIt() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(customerGrant());

		MockHttpServletResponse response = respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());

		var order = inOrder(authorizationService, backchannelClient);
		order.verify(authorizationService).findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN);
		order.verify(backchannelClient).tokenIssued(new TokenIssuedBackchannelRequest(CORRELATION_ID));
		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(response.getContentAsString()).contains(TOKEN_VALUE);
	}

	@Test
	@DisplayName("a refresh never calls token-issued (token-refreshed already activates)")
	void refreshDoesNotCallTokenIssued() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(customerGrant());

		respond(AuthorizationGrantType.REFRESH_TOKEN.getValue());

		verify(backchannelClient, never()).tokenIssued(any());
	}

	@Test
	@DisplayName("a code exchange with no customer grant context, or no saved authorization, calls nothing")
	void noGrantContextCallsNothing() throws Exception {
		OAuth2Authorization plain = OAuth2Authorization.withRegisteredClient(client)
				.principalName("customer")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.token(accessToken)
				.build();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(plain, (OAuth2Authorization) null);

		respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());
		respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());

		verify(backchannelClient, never()).tokenIssued(any());
	}

	/** The DC refused the call: a 4xx answered, so it certainly did not activate. */
	private static DataCustodianBackchannelException refused(String message) {
		return new DataCustodianBackchannelException(message, false, true);
	}

	/** The outcome is unknown: a read timeout or a reset after sending, a 5xx, or an unexpected 2xx. */
	private static DataCustodianBackchannelException unknownOutcome(String message) {
		return new DataCustodianBackchannelException(message);
	}

	@Test
	@DisplayName("with no refresh token, a certain refusal (404, 400, no connection) removes the authorization and refuses the exchange, without a second call")
	void certainRefusalWithoutARefreshTokenFailsClosed() {
		OAuth2Authorization saved = customerGrantWithoutRefreshToken();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(saved);
		doThrow(new DataCustodianBackchannelException("DC back-channel 404: gone", true))
				.doThrow(refused("DC back-channel 400: bad"))
				.doThrow(new DataCustodianBackchannelException("DC back-channel transport failure: refused",
						new java.net.ConnectException("refused"), true))
				.when(backchannelClient).tokenIssued(any());

		for (int i = 0; i < 3; i++) {
			assertThatThrownBy(() -> respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue()))
					.isInstanceOfSatisfying(OAuth2AuthenticationException.class, e -> assertThat(e.getError())
							.returns(OAuth2ErrorCodes.SERVER_ERROR, OAuth2Error::getErrorCode)
							.extracting(OAuth2Error::getDescription).asString().doesNotContain("gone", "bad", "refused"));
		}
		verify(backchannelClient, times(3)).tokenIssued(any());
		verify(authorizationService, times(3)).remove(saved);
	}

	@Test
	@DisplayName("with no refresh token, an unknown outcome is asked once more; a 204 then returns the token")
	void unknownOutcomeIsRetriedOnce() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN))
				.thenReturn(customerGrantWithoutRefreshToken());
		doThrow(unknownOutcome("DC back-channel transport failure: Read timed out"))
				.doNothing()
				.when(backchannelClient).tokenIssued(any());

		MockHttpServletResponse response = respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());

		assertThat(response.getContentAsString()).contains(TOKEN_VALUE);
		verify(backchannelClient, times(2)).tokenIssued(new TokenIssuedBackchannelRequest(CORRELATION_ID));
		verify(authorizationService, never()).remove(any());
	}

	@Test
	@DisplayName("with no refresh token, an outcome still unknown after the second call keeps the token (the DC may have activated)")
	void unknownOutcomeTwiceKeepsTheToken() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN))
				.thenReturn(customerGrantWithoutRefreshToken());
		doThrow(unknownOutcome("DC back-channel 502: proxy"))
				.doThrow(unknownOutcome("DC back-channel token-issued answered 200, expected 204"))
				.when(backchannelClient).tokenIssued(any());

		MockHttpServletResponse response = respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());

		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(response.getContentAsString()).contains(TOKEN_VALUE).doesNotContain("proxy");
		verify(backchannelClient, times(2)).tokenIssued(any());
		verify(authorizationService, never()).remove(any());
	}

	@Test
	@DisplayName("with no refresh token, an unknown outcome then a certain refusal (revoked meanwhile) fails closed")
	void unknownOutcomeThenRefusalFailsClosed() {
		OAuth2Authorization saved = customerGrantWithoutRefreshToken();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(saved);
		doThrow(unknownOutcome("DC back-channel 500: boom"))
				.doThrow(new DataCustodianBackchannelException("DC back-channel 404: gone", true))
				.when(backchannelClient).tokenIssued(any());

		assertThatThrownBy(() -> respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue()))
				.isInstanceOf(OAuth2AuthenticationException.class);
		verify(backchannelClient, times(2)).tokenIssued(any());
		verify(authorizationService).remove(saved);
	}

	@Test
	@DisplayName("with no refresh token, the exchange is refused even when removing the authorization fails")
	void activationFailureWithoutARefreshTokenFailsClosedWhenRemovalFails() {
		OAuth2Authorization saved = customerGrantWithoutRefreshToken();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(saved);
		doThrow(refused("DC back-channel 400: bad"))
				.when(backchannelClient).tokenIssued(any());
		doThrow(new IllegalStateException("database down")).when(authorizationService).remove(saved);

		assertThatThrownBy(() -> respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue()))
				.isInstanceOf(OAuth2AuthenticationException.class);
	}

	@Test
	@DisplayName("with no refresh token, a successful activation returns the token")
	void activationWithoutARefreshTokenReturnsTheToken() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN))
				.thenReturn(customerGrantWithoutRefreshToken());

		MockHttpServletResponse response = respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());

		assertThat(response.getContentAsString()).contains(TOKEN_VALUE);
		verify(authorizationService, never()).remove(any());
	}

	@Test
	@DisplayName("with a refresh token, a failed or refused activation still returns the saved token (the first refresh activates)")
	void activationFailureStillReturnsTheToken() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(customerGrant());
		doThrow(unknownOutcome("DC back-channel 500: boom"))
				.doThrow(unknownOutcome("DC back-channel 500: boom"))
				.doThrow(new DataCustodianBackchannelException("DC back-channel 404: gone", true))
				.when(backchannelClient).tokenIssued(any());

		for (int i = 0; i < 2; i++) {
			MockHttpServletResponse response = respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());
			assertThat(response.getStatus()).isEqualTo(200);
			assertThat(response.getContentAsString()).contains(TOKEN_VALUE).doesNotContain("boom", "gone");
		}
		verify(backchannelClient, times(3)).tokenIssued(any()); // the unknown outcome asked twice, the 404 once
		verify(authorizationService, never()).remove(any());
	}
}
