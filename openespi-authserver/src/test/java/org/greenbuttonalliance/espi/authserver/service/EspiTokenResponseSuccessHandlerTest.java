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
import com.jayway.jsonpath.JsonPath;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.TokenIssuedBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.greenbuttonalliance.espi.authserver.registration.RegistrationTokenRenewal;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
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
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link EspiTokenResponseSuccessHandler}'s activation of a customer grant (#415, #429): after the code
 * exchange of a customer grant is saved, the DC is told {@code token-issued} exactly once; never for a refresh or
 * another grant. Owner ruling "refuse and revoke" (#429): the Third Party receives the token only after a {@code 204};
 * any failure removes the AS authorization as {@code exchange_refused} (which queues the DC revocation) and refuses the
 * exchange with {@code server_error}.
 */
class EspiTokenResponseSuccessHandlerTest {

	private static final String TOKEN_VALUE = "opaque-access-token-value";
	private static final String CORRELATION_ID = "corr-7f3a1c20";
	private static final String DC_DETAIL = "dc-private-detail";
	private static final String NOT_ACTIVATED = "The Data Custodian could not activate the grant";

	private final GrantContextEnrichingAuthorizationService authorizationService =
			mock(GrantContextEnrichingAuthorizationService.class);
	private final DataCustodianBackchannelClient backchannelClient = mock(DataCustodianBackchannelClient.class);
	private final RegistrationTokenRenewal renewal = mock(RegistrationTokenRenewal.class);
	private final EspiTokenResponseSuccessHandler handler =
			new EspiTokenResponseSuccessHandler(authorizationService, backchannelClient, renewal);

	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private final Logger logger = (Logger) LoggerFactory.getLogger(EspiTokenResponseSuccessHandler.class);
	private Level previousLevel;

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
		previousLevel = logger.getLevel();
		logger.setLevel(Level.DEBUG);
		logs.start();
		logger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		logger.detachAppender(logs);
		logger.setLevel(previousLevel);
	}

	/** A customer grant's saved authorization, with its refresh token (#429 §5a: every customer grant has one). */
	private OAuth2Authorization customerGrant() {
		return OAuth2Authorization.withRegisteredClient(client)
				.principalName("customer")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB=1_3_4_5_15")
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, CORRELATION_ID)
				.token(accessToken)
				.refreshToken(new OAuth2RefreshToken("opaque-refresh-token-value", Instant.now()))
				.build();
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
	@DisplayName("a customer grant's code exchange: one token-issued with its correlation id; a 204 returns the token and removes nothing")
	void codeExchangeOfACustomerGrantActivatesIt() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(customerGrant());

		MockHttpServletResponse response = respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());

		var order = inOrder(authorizationService, backchannelClient);
		order.verify(authorizationService).findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN);
		order.verify(backchannelClient).tokenIssued(new TokenIssuedBackchannelRequest(CORRELATION_ID));
		verify(backchannelClient, times(1)).tokenIssued(any());
		verify(authorizationService, never()).remove(any());
		verify(authorizationService, never()).remove(any(), any());
		assertThat(response.getContentAsString()).contains(TOKEN_VALUE);
		assertThat(response.getStatus()).isEqualTo(200);
	}

	@Test
	@DisplayName("a refresh never calls token-issued (token-refreshed already activates)")
	void refreshDoesNotCallTokenIssued() throws Exception {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(customerGrant());

		respond(AuthorizationGrantType.REFRESH_TOKEN.getValue());

		verify(backchannelClient, never()).tokenIssued(any());
	}

	@Test
	@DisplayName("#440: a code exchange whose authorization was removed before the answer is invalid_grant: the token no longer works, and is never sent")
	void codeExchangeOfARemovedAuthorizationIsRefused() {
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(null);

		assertThatThrownBy(() -> respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue()))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class, e -> assertThat(e.getError())
						.returns(OAuth2ErrorCodes.INVALID_GRANT, OAuth2Error::getErrorCode)
						.returns("The authorization was revoked", OAuth2Error::getDescription));
		verifyNoInteractions(backchannelClient);
	}

	@Test
	@DisplayName("a code exchange with no customer grant context calls nothing")
	void noGrantContextCallsNothing() throws Exception {
		OAuth2Authorization plain = OAuth2Authorization.withRegisteredClient(client)
				.principalName("customer")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.token(accessToken)
				.build();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(plain);

		respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());

		verify(backchannelClient, never()).tokenIssued(any());
	}

	@Test
	@DisplayName("#251: an FB=36_40 token is renewed before the response, which carries both URIs")
	void aRegistrationAccessTokenIsRenewed() throws Exception {
		accessToken = tokenWithScope("FB=36_40");
		OAuth2Authorization saved = OAuth2Authorization.withRegisteredClient(client)
				.principalName("third-party")
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.authorizedScopes(accessToken.getScopes())
				.token(accessToken)
				.build();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(saved);
		when(renewal.renew("third-party", saved)).thenReturn(Map.of("resourceURI", "https://dc.example/ai",
				"authorizationURI", "https://dc.example/authorization"));

		MockHttpServletResponse response = respond(AuthorizationGrantType.CLIENT_CREDENTIALS.getValue());

		assertThat(JsonPath.<Map<String, Object>>read(response.getContentAsString(), "$"))
				.containsEntry("access_token", TOKEN_VALUE)
				.containsEntry("scope", "FB=36_40")
				.containsEntry("resourceURI", "https://dc.example/ai")
				.containsEntry("authorizationURI", "https://dc.example/authorization");
		verifyNoInteractions(backchannelClient);
	}

	@Test
	@DisplayName("#251: an FB=36_40 token that is no longer stored is refused, and never sent")
	void aRegistrationAccessTokenRemovedMeanwhileIsRefused() {
		accessToken = tokenWithScope("FB=36_40");
		OAuth2AuthenticationException refusal = new OAuth2AuthenticationException(OAuth2ErrorCodes.SERVER_ERROR);
		when(renewal.renew("third-party", null)).thenThrow(refusal);

		assertThatThrownBy(() -> respond(AuthorizationGrantType.CLIENT_CREDENTIALS.getValue())).isSameAs(refusal);
	}

	@Test
	@DisplayName("#251: no other token is renewed")
	void noOtherTokenIsRenewed() throws Exception {
		for (String scope : Set.of("FB=34_35", "client.create", "FB=36_40;HistoryLength=1")) {
			accessToken = tokenWithScope(scope);
			respond(AuthorizationGrantType.CLIENT_CREDENTIALS.getValue());
		}

		verifyNoInteractions(renewal);
	}

	private static OAuth2AccessToken tokenWithScope(String scope) {
		Instant now = Instant.now();
		return new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, TOKEN_VALUE, now, now.plusSeconds(3600),
				Set.of(scope));
	}

	/** Every way {@code token-issued} can fail, each carrying the DC's text in its message. */
	static Stream<Arguments> activationFailures() {
		return Stream.of(
				Arguments.of("the DC's own 404", new DataCustodianBackchannelException(
						"DC back-channel 404 NOT_FOUND: " + DC_DETAIL, true, 404)),
				Arguments.of("a 500", new DataCustodianBackchannelException(
						"DC back-channel 500 INTERNAL_SERVER_ERROR: " + DC_DETAIL, false, 500)),
				Arguments.of("a read timeout", new DataCustodianBackchannelException(
						"DC back-channel transport failure: " + DC_DETAIL, new SocketTimeoutException("Read timed out"))),
				Arguments.of("an unexpected 200", new DataCustodianBackchannelException(
						"DC back-channel token-issued answered 200, expected 204 " + DC_DETAIL, false, 200)),
				Arguments.of("any other runtime failure", new IllegalStateException(DC_DETAIL)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("activationFailures")
	@DisplayName("any token-issued failure: one call, the authorization removed as exchange_refused, server_error free of the DC's text")
	void anyActivationFailureRefusesAndRevokes(String failure, RuntimeException dcFailure) {
		OAuth2Authorization saved = customerGrant();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(saved);
		doThrow(dcFailure).when(backchannelClient).tokenIssued(any());

		assertThatThrownBy(() -> respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue()))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class, e -> assertThat(e.getError())
						.returns(OAuth2ErrorCodes.SERVER_ERROR, OAuth2Error::getErrorCode)
						.returns(NOT_ACTIVATED, OAuth2Error::getDescription));
		verify(backchannelClient, times(1)).tokenIssued(new TokenIssuedBackchannelRequest(CORRELATION_ID));
		verify(authorizationService).remove(saved, GrantRevocationReason.EXCHANGE_REFUSED);
		verify(authorizationService, never()).remove(any());
		assertThat(logs.list).filteredOn(e -> e.getLevel().isGreaterOrEqual(Level.INFO))
				.isNotEmpty()
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(CORRELATION_ID, DC_DETAIL));
	}

	@Test
	@DisplayName("the exchange is refused with server_error even when removing the authorization fails, logged at ERROR")
	void activationFailureIsRefusedWhenRemovalFails() {
		OAuth2Authorization saved = customerGrant();
		when(authorizationService.findByToken(TOKEN_VALUE, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(saved);
		doThrow(new DataCustodianBackchannelException("DC back-channel 500: " + DC_DETAIL, false, 500))
				.when(backchannelClient).tokenIssued(any());
		doThrow(new IllegalStateException("database down"))
				.when(authorizationService).remove(saved, GrantRevocationReason.EXCHANGE_REFUSED);

		assertThatThrownBy(() -> respond(AuthorizationGrantType.AUTHORIZATION_CODE.getValue()))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class, e -> assertThat(e.getError())
						.returns(OAuth2ErrorCodes.SERVER_ERROR, OAuth2Error::getErrorCode)
						.returns(NOT_ACTIVATED, OAuth2Error::getDescription));
		verify(backchannelClient, times(1)).tokenIssued(any());
		assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.ERROR)
				.anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("Could not remove"))
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(CORRELATION_ID, DC_DETAIL));
	}
}
