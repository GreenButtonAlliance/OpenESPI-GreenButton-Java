/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.registration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.RegistrationTokenBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** #251: the order of work of a renewal, what a failure leaves behind, and what it says and logs. */
@DisplayName("Renewal of the registration access token (#251)")
class RegistrationTokenRenewalTest {

	private static final String CLIENT_ID = "163310ec-44e2-54ed-b035-ae16a66f2607";
	private static final String REGISTERED_ID = "0dd6e6f6-c7c1-5816-9fb8-0dfd52c4c10c";
	private static final String AUTHORIZATION_ID = "6cec41a1-6ff3-590e-bed6-83277497c33c";
	private static final String TOKEN = "new-token-value";
	private static final String DC_TEXT = "dc-body-marker";
	private static final String ROW_TEXT = "failing row contains (" + TOKEN + ")";

	private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
	private final RegisteredClientAdminDao clients = mock(RegisteredClientAdminDao.class);
	private final OAuth2AuthorizationService authorizations = mock(OAuth2AuthorizationService.class);
	private final DataCustodianBackchannelClient dataCustodian = mock(DataCustodianBackchannelClient.class);
	private final RegistrationTokenRenewal renewal = new RegistrationTokenRenewal(
			new TransactionTemplate(transactions), clients, authorizations, dataCustodian);

	private final OAuth2Authorization authorization = authorization();

	private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
	private final Logger renewalLogger = (Logger) LoggerFactory.getLogger(RegistrationTokenRenewal.class);
	private final Level renewalLevel = renewalLogger.getLevel();
	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

	@BeforeEach
	void setUp() {
		when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
		when(clients.lockByClientId(CLIENT_ID)).thenReturn(Optional.of(REGISTERED_ID));
		when(clients.authorizationExists(AUTHORIZATION_ID)).thenReturn(true);
		when(dataCustodian.replaceRegistrationToken(any())).thenReturn(new ApplicationInformationBackchannelResponse(
				"https://dc.example/ai", "https://dc.example/authorization"));
		renewalLogger.setLevel(Level.DEBUG);
		logs.start();
		root.addAppender(logs);
	}

	@AfterEach
	void detach() {
		root.detachAppender(logs);
		renewalLogger.setLevel(renewalLevel);
	}

	@Test
	@DisplayName("one transaction: the client's lock first, then the own token, the Data Custodian, and the others")
	void orderOfWork() {
		assertThat(renewal.renew(CLIENT_ID, authorization)).isEqualTo(Map.of(
				"resourceURI", "https://dc.example/ai", "authorizationURI", "https://dc.example/authorization"));

		ArgumentCaptor<OAuth2Authorization> saved = ArgumentCaptor.forClass(OAuth2Authorization.class);
		var order = inOrder(transactions, clients, dataCustodian, authorizations);
		order.verify(transactions).getTransaction(any());
		order.verify(clients).lockByClientId(CLIENT_ID);
		order.verify(clients).authorizationExists(AUTHORIZATION_ID);
		order.verify(dataCustodian).replaceRegistrationToken(any());
		order.verify(clients).deleteOtherRegistrationTokens(REGISTERED_ID, AUTHORIZATION_ID);
		order.verify(authorizations).save(saved.capture());
		order.verify(transactions).commit(any());
		order.verifyNoMoreInteractions();
		assertThat(saved.getValue())
				.returns(AUTHORIZATION_ID, OAuth2Authorization::getId)
				.satisfies(stored -> assertThat(stored.getAccessToken().getClaims()).isEqualTo(Map.of(
						"sub", CLIENT_ID, "resourceURI", "https://dc.example/ai",
						"authorizationURI", "https://dc.example/authorization")));
	}

	@Test
	@DisplayName("a token no longer stored is server_error: no Data Custodian call, nothing to remove, one line with the"
			+ " client id")
	void aRemovedTokenIsRefused() {
		when(clients.authorizationExists(AUTHORIZATION_ID)).thenReturn(false);

		assertServerError(failureOf(authorization));
		assertServerError(failureOf(null)); // removed even before the token endpoint looked it up

		verifyNoInteractions(dataCustodian, authorizations);
		assertThat(linesFrom(Level.INFO)).hasSize(2)
				.allSatisfy(line -> assertThat(line).contains(CLIENT_ID, "no longer stored").doesNotContain(TOKEN));
	}

	@Test
	@DisplayName("a client deleted meanwhile is server_error, and the Data Custodian is not called")
	void aDeletedClientIsRefused() {
		when(clients.lockByClientId(CLIENT_ID)).thenReturn(Optional.empty());

		assertServerError(failureOf(authorization));

		verifyNoInteractions(dataCustodian);
	}

	@Test
	@DisplayName("a Data Custodian failure removes the own token after the rollback; the others stay")
	void aDataCustodianFailureRemovesTheOwnToken() {
		dataCustodianFails();

		assertServerError(failureOf(authorization));

		var order = inOrder(transactions, authorizations);
		order.verify(transactions).rollback(any());
		order.verify(authorizations).remove(authorization);
		verify(clients, never()).deleteOtherRegistrationTokens(any(), any());
		verify(transactions, never()).commit(any());
	}

	@Test
	@DisplayName("a failed commit removes the own token")
	void aFailedCommitRemovesTheOwnToken() {
		doThrow(new TransactionSystemException("commit")).when(transactions).commit(any());

		assertServerError(failureOf(authorization));

		verify(authorizations).remove(authorization);
	}

	@Test
	@DisplayName("no log line above DEBUG holds the Data Custodian's text, the token or the grant key, even if the"
			+ " rollback fails")
	void theDataCustodiansTextIsAtDebugOnly() {
		dataCustodianFails();
		rollbackFails();

		assertServerError(failureOf(authorization));

		ArgumentCaptor<RegistrationTokenBackchannelRequest> sent =
				ArgumentCaptor.forClass(RegistrationTokenBackchannelRequest.class);
		verify(dataCustodian).replaceRegistrationToken(sent.capture());
		verify(authorizations).remove(authorization);
		assertThat(linesFrom(Level.INFO))
				.anySatisfy(line -> assertThat(line).contains(CLIENT_ID, "DataCustodianBackchannelException"))
				.noneSatisfy(line -> assertThat(line).containsAnyOf(DC_TEXT, TOKEN, sent.getValue().grantKey()));
		assertThat(linesFrom(Level.DEBUG)).anySatisfy(line -> assertThat(line).contains(DC_TEXT));
	}

	@Test
	@DisplayName("a database error's text, which can quote a row, is in no log line above DEBUG, even if the rollback"
			+ " fails")
	void aDatabaseErrorsTextIsAtDebugOnly() {
		doThrow(new DataIntegrityViolationException(ROW_TEXT)).when(authorizations).save(any());
		rollbackFails();

		assertServerError(failureOf(authorization));

		verify(authorizations).remove(authorization);
		assertThat(linesFrom(Level.INFO))
				.anySatisfy(line -> assertThat(line).contains("DataIntegrityViolationException"))
				.noneSatisfy(line -> assertThat(line).contains(TOKEN));
	}

	@Test
	@DisplayName("if removing the own token fails too: server_error, and one ERROR line with the authorization id only")
	void aFailedRemovalIsLoggedById() {
		dataCustodianFails();
		doThrow(new DataIntegrityViolationException(ROW_TEXT)).when(authorizations).remove(authorization);

		assertServerError(failureOf(authorization));

		assertThat(linesFrom(Level.ERROR)).singleElement().asString()
				.contains(AUTHORIZATION_ID)
				.doesNotContain(CLIENT_ID, TOKEN, DC_TEXT);
		assertThat(linesFrom(Level.INFO)).noneSatisfy(line -> assertThat(line).containsAnyOf(TOKEN, DC_TEXT));
	}

	private void dataCustodianFails() {
		when(dataCustodian.replaceRegistrationToken(any()))
				.thenThrow(new DataCustodianBackchannelException("404 NOT_FOUND: " + DC_TEXT, false, 404));
	}

	/** Spring then logs the exception that caused the rollback at ERROR, with its causes. */
	private void rollbackFails() {
		doThrow(new TransactionSystemException("rollback text")).when(transactions).rollback(any());
	}

	private OAuth2AuthenticationException failureOf(OAuth2Authorization renewed) {
		return catchThrowableOfType(OAuth2AuthenticationException.class, 
				() -> renewal.renew(CLIENT_ID, renewed));
	}

	private static void assertServerError(OAuth2AuthenticationException failure) {
		assertThat(failure).isNotNull().hasNoCause()
				.extracting(OAuth2AuthenticationException::getError)
				.returns("server_error", OAuth2Error::getErrorCode)
				.returns("The registration access token could not be renewed. Try again later.",
						OAuth2Error::getDescription);
	}

	private List<String> linesFrom(Level level) {
		return logs.list.stream().filter(line -> line.getLevel().isGreaterOrEqual(level))
				.map(line -> line.getFormattedMessage() + (line.getThrowableProxy() == null ? ""
						: ThrowableProxyUtil.asString(line.getThrowableProxy())))
				.toList();
	}

	private static OAuth2Authorization authorization() {
		RegisteredClient client = RegisteredClient.withId(REGISTERED_ID)
				.clientId(CLIENT_ID).clientSecret("{noop}hashed")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.scope("FB=36_40")
				.build();
		Instant now = Instant.now();
		return OAuth2Authorization.withRegisteredClient(client)
				.id(AUTHORIZATION_ID)
				.principalName(CLIENT_ID)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.authorizedScopes(Set.of("FB=36_40"))
				.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, TOKEN, now, now.plusSeconds(21600),
								Set.of("FB=36_40")),
						metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME,
								Map.of("sub", CLIENT_ID)))
				.build();
	}
}
