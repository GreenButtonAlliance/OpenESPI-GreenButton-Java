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

package org.greenbuttonalliance.espi.datacustodian.registration;

import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.common.enums.ResponseType;
import org.greenbuttonalliance.espi.common.domain.common.enums.TokenType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.scope.RegistrationAccessTokenScope;
import org.greenbuttonalliance.espi.common.uri.EspiBatchUri;
import org.greenbuttonalliance.espi.datacustodian.config.ApplicationInformationSettings;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationResponse;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationToken;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationTokenRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.sql.SQLException;
import java.time.Clock;
import java.util.HashSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Records what the Authorization Server registered (#251): the Third Party's ApplicationInformation and, when the AS
 * issued one, the registration access token with its Authorization (no RetailCustomer, no Subscription; its
 * {@code resourceURI} is the ApplicationInformation URL). A new token replaces the former one.
 *
 * <p>The client secret and the token are stored in the ApplicationInformation only, encrypted by the entity's
 * converter. Neither they nor a grant key are logged.</p>
 */
@Slf4j
@Service
@Transactional
public class ApplicationRegistrationService {

	/** {@code dataCustodianApplicationStatus} 2, Production (espi.xsd): the AS registers only vetted Third Parties. */
	private static final String PRODUCTION = "2";

	private final ApplicationInformationRepository applicationInformationRepository;
	private final AuthorizationRepository authorizationRepository;
	private final EntityManager entityManager;
	private final ApplicationInformationSettings settings;
	private final CustodianIdGenerator ids;
	private final String resourceBaseUri;
	private final String issuerUri;
	private final Clock clock;

	@Autowired
	public ApplicationRegistrationService(ApplicationInformationRepository applicationInformationRepository,
										  AuthorizationRepository authorizationRepository,
										  EntityManager entityManager,
										  ApplicationInformationSettings settings,
										  CustodianIdGenerator ids,
										  @Value("${espi.resources.base-uri}") String resourceBaseUri,
										  @Value("${espi.authorization-server.issuer-uri}") String issuerUri) {
		this(applicationInformationRepository, authorizationRepository, entityManager, settings, ids, resourceBaseUri,
				issuerUri, Clock.systemUTC());
	}

	ApplicationRegistrationService(ApplicationInformationRepository applicationInformationRepository,
								   AuthorizationRepository authorizationRepository, EntityManager entityManager,
								   ApplicationInformationSettings settings, CustodianIdGenerator ids,
								   String resourceBaseUri, String issuerUri, Clock clock) {
		this.applicationInformationRepository = applicationInformationRepository;
		this.authorizationRepository = authorizationRepository;
		this.entityManager = entityManager;
		this.settings = settings;
		this.ids = ids;
		this.resourceBaseUri = StringUtils.trimTrailingCharacter(resourceBaseUri, '/');
		this.issuerUri = StringUtils.trimTrailingCharacter(issuerUri, '/');
		this.clock = clock;
	}

	/**
	 * Records a new Third Party.
	 *
	 * @throws ClientAlreadyRegisteredException if the {@code client_id} is already recorded; nothing is changed
	 * @throws IllegalArgumentException         with a fixed message (never the value) for an unusable grant key or
	 *                                          expiry; nothing is stored
	 */
	public ApplicationInformationResponse register(ApplicationInformationRequest request) {
		if (applicationInformationRepository.existsByClientId(request.clientId())) {
			throw new ClientAlreadyRegisteredException();
		}
		ApplicationInformationEntity application = newApplication(request);
		AuthorizationEntity authorization = request.registration() == null ? null
				: newAuthorization(application.getId(), application.getClientId(), request.registration());

		insert(application);
		log.info("Recorded ApplicationInformation {}", application.getId());
		if (authorization == null) {
			return new ApplicationInformationResponse(applicationUri(application.getId()), null);
		}
		record(authorization, application);
		return new ApplicationInformationResponse(authorization.getResourceURI(), authorization.getAuthorizationURI());
	}

	/**
	 * Stores a registered Third Party's new registration access token and revokes the former one's Authorization. The
	 * ApplicationInformation row is locked first, so concurrent renewals of one client run one after the other.
	 *
	 * @throws UnknownClientException   if the DC has no ApplicationInformation for the {@code client_id}
	 * @throws IllegalArgumentException with a fixed message (never the value) for an unusable grant key or expiry;
	 *                                  nothing is changed
	 */
	public ApplicationInformationResponse replaceToken(RegistrationTokenRequest request) {
		// Compared again here, in case the column's collation ignores case (MySQL's default; the V2 script changes it)
		ApplicationInformationEntity application = applicationInformationRepository
				.findWithLockByClientId(request.clientId())
				.filter(found -> request.clientId().equals(found.getClientId()))
				.orElseThrow(UnknownClientException::new);
		UUID applicationId = application.getId();
		// Refuses an unusable grant key or expiry, so it comes before the first change
		AuthorizationEntity authorization = newAuthorization(applicationId, application.getClientId(),
				new RegistrationToken(request.grantKey(), request.accessToken(), request.expiresAt()));

		application.setRegistrationAccessToken(request.accessToken());
		int revoked = authorizationRepository.revokeActiveByApplicationInformationIdAndScope(applicationId,
				RegistrationAccessTokenScope.VALUE);
		// The revocation cleared the persistence context, so the Authorization refers to the row by a fresh reference
		record(authorization, applicationInformationRepository.getReferenceById(applicationId));
		log.info("Replaced the registration access token of ApplicationInformation {}; {} Authorization(s) revoked",
				applicationId, revoked);
		return new ApplicationInformationResponse(authorization.getResourceURI(), authorization.getAuthorizationURI());
	}

	/**
	 * Inserts the row; never {@code save()}, which would merge over a row a concurrent request has just stored under
	 * the same derived id. The unique {@code client_id} then refuses the later request.
	 */
	private void insert(ApplicationInformationEntity application) {
		entityManager.persist(application);
		try {
			applicationInformationRepository.flush();
		}
		catch (DataIntegrityViolationException e) {
			// Only the root cause's class (and SQLState) is logged, and the cause is not carried: its text can hold
			// request values
			Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
			String sqlState = cause instanceof SQLException sql ? ", SQLState " + sql.getSQLState() : "";
			log.warn("ApplicationInformation refused by the database ({}{})", cause.getClass().getName(), sqlState);
			throw new ClientAlreadyRegisteredException();
		}
	}

	private ApplicationInformationEntity newApplication(ApplicationInformationRequest request) {
		ApplicationInformationEntity application = new ApplicationInformationEntity();
		application.setId(ids.applicationInformationId(request.clientId()));

		application.setClientId(request.clientId());
		application.setClientSecret(request.clientSecret());
		application.setClientIdIssuedAt(request.clientIdIssuedAt());
		application.setClientName(request.clientName());
		application.setRedirectUris(new HashSet<>(request.redirectUris()));
		application.setGrantTypes(request.grantTypes().stream().map(GrantType::fromValue).collect(Collectors.toSet()));
		application.setScope(new HashSet<>(request.scopes()));
		application.setSoftwareId(request.softwareId());
		application.setSoftwareVersion(request.softwareVersion());
		application.setThirdPartyNotifyUri(request.thirdPartyNotifyUri());
		application.setClientUri(request.clientUri());
		application.setLogoUri(request.logoUri());
		application.setTosUri(request.tosUri());
		application.setPolicyUri(request.policyUri());
		if (request.contacts() != null) {
			application.setContacts(new HashSet<>(request.contacts()));
		}
		application.setThirdPartyApplicationDescription(request.thirdPartyApplicationDescription());
		application.setThirdPartyApplicationStatus(text(request.thirdPartyApplicationStatus()));
		application.setThirdPartyApplicationType(text(request.thirdPartyApplicationType()));
		application.setThirdPartyApplicationUse(text(request.thirdPartyApplicationUse()));
		application.setThirdPartyPhone(request.thirdPartyPhone());
		application.setThirdPartyUserPortalScreenURI(request.thirdPartyUserPortalScreenUri());
		if (request.registration() != null) {
			application.setRegistrationAccessToken(request.registration().accessToken());
		}

		application.setDataCustodianId(settings.dataCustodianId());
		application.setDataCustodianApplicationStatus(PRODUCTION);
		application.setRegistrationClientUri(applicationUri(application.getId()));
		application.setAuthorizationServerUri(issuerUri);
		application.setAuthorizationServerAuthorizationEndpoint(issuerUri + "/oauth2/authorize");
		application.setAuthorizationServerTokenEndpoint(issuerUri + "/oauth2/token");
		application.setAuthorizationServerRegistrationEndpoint(issuerUri + "/oauth2/register");
		application.setDataCustodianResourceEndpoint(resourceBaseUri);
		application.setDataCustodianBulkRequestURI(resourceBaseUri + "/Batch/Bulk");
		application.setClientSecretExpiresAt(0L);
		application.setTokenEndpointAuthMethod("client_secret_basic");
		application.setResponseTypes(ResponseType.CODE);
		return application;
	}

	/**
	 * The token's ACTIVE Authorization, not stored yet ({@link #record}). The token itself is not kept in it.
	 *
	 * @throws IllegalArgumentException with a fixed message for an unusable grant key or expiry
	 */
	private AuthorizationEntity newAuthorization(UUID applicationId, String clientId, RegistrationToken token) {
		requireUsableGrantKey(token.grantKey());
		long now = clock.instant().getEpochSecond();
		long duration = token.expiresAt().getEpochSecond() - now;
		if (duration <= 0) { // whole seconds: a duration of 0 would mean "no end" in ESPI
			throw new IllegalArgumentException("expires_at must be in the future");
		}
		if (duration > DateTimeInterval.MAX_DURATION_SECONDS) {
			throw new IllegalArgumentException("expires_at is too far in the future");
		}

		AuthorizationEntity authorization = new AuthorizationEntity(null, null, RegistrationAccessTokenScope.VALUE);
		authorization.setId(ids.authorizationId(token.grantKey()));
		authorization.setThirdParty(clientId);
		authorization.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		authorization.setGrantType(GrantType.CLIENT_CREDENTIALS);
		authorization.setTokenType(TokenType.BEARER);
		authorization.setCorrelationId(token.grantKey());
		// expiresIn is epoch milliseconds, authorizedPeriod seconds, as for a client access token's Authorization
		authorization.setExpiresIn(token.expiresAt().toEpochMilli());
		authorization.setAuthorizedPeriod(new DateTimeInterval(duration, now));
		authorization.setResourceURI(applicationUri(applicationId));
		authorization.setAuthorizationURI(EspiBatchUri.authorization(resourceBaseUri, authorization.getId()));
		return authorization;
	}

	private void record(AuthorizationEntity authorization, ApplicationInformationEntity application) {
		authorization.setApplicationInformation(application);
		authorizationRepository.save(authorization);
		log.info("Recorded registration access token Authorization {}", authorization.getId());
	}

	/** The rules of a client access token's grant key ({@code ClientAuthorizationProvisioningServiceImpl}). */
	private void requireUsableGrantKey(String grantKey) {
		if (!grantKey.equals(CustodianIdGenerator.normalizePartyId(grantKey))) {
			throw new IllegalArgumentException("grant_key must not begin or end with a space or invisible character");
		}
		try {
			ids.authorizationId(grantKey);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(
					"grant_key must be at most 64 characters with no space or control character");
		}
		if (authorizationRepository.findByCorrelationId(grantKey).isPresent()) {
			throw new IllegalArgumentException("grant_key is already bound to another grant");
		}
	}

	private String applicationUri(UUID applicationId) {
		return EspiBatchUri.applicationInformation(resourceBaseUri, applicationId);
	}

	private static String text(Integer code) {
		return code == null ? null : code.toString();
	}

	/** The {@code client_id} is already recorded. */
	public static class ClientAlreadyRegisteredException extends RuntimeException {
		ClientAlreadyRegisteredException() {
			super("client_id is already registered");
		}
	}

	/** The DC has no ApplicationInformation for the {@code client_id}. */
	public static class UnknownClientException extends RuntimeException {
		UnknownClientException() {
			super("client_id is not registered");
		}
	}
}
