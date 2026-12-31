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
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenSingleUseRegistry;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** #251: when a failed registration gives the single-use initial token back, and what the failure says. */
@DisplayName("Registration in one transaction with the Data Custodian (#251)")
class EspiClientRegistrationProviderTest {

	private static final String DC_TEXT = "dc-body-marker";
	private static final String CLIENT_ID = "163310ec-44e2-54ed-b035-ae16a66f2607";

	private final OAuth2AccessToken initial = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
			"initial-token-value", Instant.now(), Instant.now().plusSeconds(300));
	private final OAuth2TokenSingleUseRegistry registry = new OAuth2TokenSingleUseRegistry();
	private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
	private final RegistrationMetadataDao metadata = mock(RegistrationMetadataDao.class);
	private final DataCustodianBackchannelClient dataCustodian = mock(DataCustodianBackchannelClient.class);

	private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
	private final Logger providerLogger = (Logger) LoggerFactory.getLogger(EspiClientRegistrationProvider.class);
	private final Level providerLevel = providerLogger.getLevel();
	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

	/** Claims the initial token and answers with the readable secret, as Spring's provider does. */
	private final AuthenticationProvider spring = provider(authentication -> {
		assertThat(registry.claim(initial, null)).isTrue();
		return new OAuth2ClientRegistrationAuthenticationToken((Authentication) authentication.getPrincipal(),
				OAuth2ClientRegistration.builder().clientId(CLIENT_ID).clientSecret("readable-secret")
						.redirectUri("https://tp.example/cb").build());
	});

	@BeforeEach
	void setUp() {
		when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
		providerLogger.setLevel(Level.DEBUG);
		logs.start();
		root.addAppender(logs);
	}

	@AfterEach
	void detach() {
		root.detachAppender(logs);
		providerLogger.setLevel(providerLevel);
	}

	@Test
	@DisplayName("a Data Custodian failure is server_error, and the initial token is released after the rollback")
	void dataCustodianFailureReleasesTheClaim() {
		dataCustodianFails();
		doAnswer(rollback -> {
			assertThat(registry.claim(initial, null)).as("claimed during the rollback").isFalse();
			return null;
		}).when(transactions).rollback(any());

		assertServerError(failureOf(spring));

		verify(transactions).rollback(any());
		assertThat(registry.claim(initial, null)).as("released").isTrue();
	}

	@Test
	@DisplayName("a failure of the AS's own is the same server_error, and the initial token is released")
	void databaseFailureReleasesTheClaim() {
		doThrow(new DataIntegrityViolationException("row text")).when(metadata).insert(any(), any());

		assertServerError(failureOf(spring));

		verifyNoInteractions(dataCustodian);
		assertThat(registry.claim(initial, null)).isTrue();
	}

	@Test
	@DisplayName("a failed commit is server_error, and the initial token is released")
	void commitFailureReleasesTheClaim() {
		when(dataCustodian.registerApplication(any()))
				.thenReturn(new ApplicationInformationBackchannelResponse("https://dc.example/ai", null));
		doThrow(new TransactionSystemException("commit text")).when(transactions).commit(any());

		assertServerError(failureOf(spring));

		verify(transactions).commit(any());
		assertThat(registry.claim(initial, null)).isTrue();
	}

	@Test
	@DisplayName("when Spring refuses the request, its error stands and another request's claim is not released")
	void springsRefusalKeepsTheClaim() {
		registry.claim(initial, null); // another request holds it
		OAuth2AuthenticationException refusal = new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_TOKEN);

		assertThat(failureOf(provider(authentication -> {
			throw refusal;
		}))).isSameAs(refusal);

		verifyNoInteractions(metadata, dataCustodian);
		assertThat(registry.claim(initial, null)).isFalse();
	}

	@Test
	@DisplayName("when Spring's provider fails unexpectedly, it is server_error and the claim is not ours to release")
	void springsFailureKeepsTheClaim() {
		registry.claim(initial, null);

		assertServerError(failureOf(provider(authentication -> {
			throw new DataIntegrityViolationException("row text");
		})));

		assertThat(registry.claim(initial, null)).isFalse();
	}

	@Test
	@DisplayName("the Data Custodian's text is in no error and in no log line above DEBUG, even if the rollback fails")
	void theDataCustodiansTextIsAtDebugOnly() {
		dataCustodianFails();
		// Spring then logs the exception that caused the rollback at ERROR, with its causes
		doThrow(new TransactionSystemException("rollback text")).when(transactions).rollback(any());

		assertServerError(failureOf(spring));

		List<String> aboveDebug = logs.list.stream().filter(line -> line.getLevel().isGreaterOrEqual(Level.INFO))
				.map(EspiClientRegistrationProviderTest::text).toList();
		assertThat(aboveDebug)
				.anySatisfy(line -> assertThat(line).contains(CLIENT_ID, "DataCustodianBackchannelException"))
				.noneSatisfy(line -> assertThat(line).containsAnyOf(DC_TEXT, "readable-secret", "initial-token-value"));
		assertThat(logs.list).filteredOn(line -> line.getLevel() == Level.DEBUG)
				.anySatisfy(line -> assertThat(text(line)).contains(DC_TEXT));
	}

	private void dataCustodianFails() {
		when(dataCustodian.registerApplication(any()))
				.thenThrow(new DataCustodianBackchannelException("409 CONFLICT: " + DC_TEXT, false, 409));
	}

	private static void assertServerError(OAuth2AuthenticationException failure) {
		assertThat(failure.getError())
				.returns("server_error", OAuth2Error::getErrorCode)
				.returns("The registration could not be completed. Try again later.", OAuth2Error::getDescription);
		assertThat(failure).hasNoCause();
	}

	private OAuth2AuthenticationException failureOf(AuthenticationProvider springProvider) {
		RegisteredClient client = RegisteredClient.withId("0dd6e6f6-c7c1-5816-9fb8-0dfd52c4c10c")
				.clientId(CLIENT_ID).clientSecret("{noop}hashed").clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.redirectUri("https://tp.example/cb").scope("FB=34_35").scope("FB=36_40")
				.tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE).build())
				.build();
		EspiClientRegistrationProvider provider = new EspiClientRegistrationProvider(springProvider, registry,
				new TransactionTemplate(transactions), new InMemoryRegisteredClientRepository(client), metadata,
				new RegistrationAccessTokenIssuer(new OAuth2AccessTokenGenerator(),
						new InMemoryOAuth2AuthorizationService(),
						AuthorizationServerSettings.builder().issuer("https://as.example").build()),
				dataCustodian, "https://as.example", true);
		return catchThrowableOfType(OAuth2AuthenticationException.class, () -> provider.authenticate(request()));
	}

	private OAuth2ClientRegistrationAuthenticationToken request() {
		BearerTokenAuthentication bearer = new BearerTokenAuthentication(
				new DefaultOAuth2AuthenticatedPrincipal("espi_registrar", Map.of("sub", "espi_registrar"), List.of()),
				initial, List.of());
		return new OAuth2ClientRegistrationAuthenticationToken(bearer, OAuth2ClientRegistration.withClaims(Map.of(
				"client_name", "TP", "redirect_uris", List.of("https://tp.example/cb"), "software_id", "id",
				"software_version", "1", "thirdPartyNotifyUri", "https://tp.example/notify")).build());
	}

	private static String text(ILoggingEvent line) {
		return line.getFormattedMessage()
				+ (line.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(line.getThrowableProxy()));
	}

	private static AuthenticationProvider provider(java.util.function.UnaryOperator<Authentication> authenticate) {
		return new AuthenticationProvider() {
			@Override
			public Authentication authenticate(Authentication authentication) {
				return authenticate.apply(authentication);
			}

			@Override
			public boolean supports(Class<?> authentication) {
				return true;
			}
		};
	}
}
