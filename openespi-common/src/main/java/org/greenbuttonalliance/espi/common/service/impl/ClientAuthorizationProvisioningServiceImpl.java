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

package org.greenbuttonalliance.espi.common.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.common.enums.TokenType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.SubscriptionKind;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.scope.ClientAccessTokenScope;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService;
import org.greenbuttonalliance.espi.common.service.ProvisioningRefusedException;
import org.greenbuttonalliance.espi.common.uri.EspiBatchUri;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;

/**
 * Default implementation of {@link ClientAuthorizationProvisioningService} (#202). Ids are derived from the grant key
 * ({@link CustodianIdGenerator}); a new {@link AuthorizationEntity} is persisted (not merged), and the Subscriptions go
 * through its cascade.
 */
@Slf4j
@Service
@Transactional
public class ClientAuthorizationProvisioningServiceImpl implements ClientAuthorizationProvisioningService {

	private final AuthorizationRepository authorizationRepository;
	private final ApplicationInformationRepository applicationInformationRepository;
	private final CustodianIdGenerator ids;
	private final Clock clock;

	@Value("${espi.resources.base-uri:http://localhost:8081/DataCustodian/espi/1_1/resource}")
	private String resourceBaseUri;

	@Autowired
	public ClientAuthorizationProvisioningServiceImpl(AuthorizationRepository authorizationRepository,
													  ApplicationInformationRepository applicationInformationRepository,
													  CustodianIdGenerator ids) {
		this(authorizationRepository, applicationInformationRepository, ids, Clock.systemUTC());
	}

	ClientAuthorizationProvisioningServiceImpl(AuthorizationRepository authorizationRepository,
											   ApplicationInformationRepository applicationInformationRepository,
											   CustodianIdGenerator ids, Clock clock) {
		this.authorizationRepository = authorizationRepository;
		this.applicationInformationRepository = applicationInformationRepository;
		this.ids = ids;
		this.clock = clock;
	}

	@Override
	public ClientAuthorizationResult provision(ClientAuthorizationCommand command) {
		ClientAccessTokenScope scope = validate(command);

		Optional<AuthorizationEntity> existing = authorizationRepository.findByCorrelationId(command.grantKey());
		if (existing.isPresent()) {
			return replay(existing.get(), command, scope);
		}

		ApplicationInformationEntity application = applicationInformationRepository
				.findByClientId(command.clientId())
				.orElseThrow(() -> new ProvisioningRefusedException("client_id is not registered"));

		long now = clock.instant().getEpochSecond();
		long expires = command.expiresAt().getEpochSecond();
		AuthorizationEntity authorization = new AuthorizationEntity(null, application, scope.value());
		authorization.setId(ids.authorizationId(command.grantKey()));
		authorization.setThirdParty(command.clientId());
		authorization.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		authorization.setGrantType(GrantType.CLIENT_CREDENTIALS);
		authorization.setTokenType(TokenType.BEARER); // token_type is required in espi.xsd (#412)
		authorization.setCorrelationId(command.grantKey());
		// expiresIn is epoch milliseconds, as AuthorizationEntity.isExpired() reads it; authorizedPeriod is an ESPI
		// DateTimeInterval, in seconds.
		authorization.setExpiresIn(command.expiresAt().toEpochMilli());
		authorization.setAuthorizedPeriod(new DateTimeInterval(expires - now, now));

		String resourceUri = null;
		String customerResourceUri = null;
		if (scope.energyBulk()) {
			resourceUri = bulkUri(newSubscription(SubscriptionKind.BULK, application, authorization));
			authorization.setResourceURI(resourceUri);
		}
		if (scope.retailCustomerBulk()) {
			customerResourceUri = bulkUri(newSubscription(SubscriptionKind.CUSTOMER_BULK, application, authorization));
			authorization.setCustomerResourceURI(customerResourceUri);
		}
		String authorizationUri = EspiBatchUri.authorization(resourceBaseUri, authorization.getId());
		authorization.setAuthorizationURI(authorizationUri);

		AuthorizationEntity persisted = authorizationRepository.save(authorization);
		log.info("Provisioned client authorization {} for scope {}", persisted.getId(), scope.name());
		return new ClientAuthorizationResult(persisted.getId(), authorizationUri, resourceUri, customerResourceUri);
	}

	private ClientAuthorizationResult replay(AuthorizationEntity existing, ClientAuthorizationCommand command,
											 ClientAccessTokenScope scope) {
		if (existing.getRetailCustomer() != null || !command.clientId().equals(existing.getThirdParty())
				|| !scope.value().equals(existing.getScope())) {
			log.warn("Client authorization refused: grant key is already bound to authorization {}", existing.getId());
			throw new ProvisioningRefusedException("grant_key is already bound to another grant");
		}
		log.info("Client authorization replay: returning authorization {}", existing.getId());
		return new ClientAuthorizationResult(existing.getId(), existing.getAuthorizationURI(),
				existing.getResourceURI(), existing.getCustomerResourceURI());
	}

	private ClientAccessTokenScope validate(ClientAuthorizationCommand command) {
		Objects.requireNonNull(command, "command");
		String key = command.grantKey();
		if (key == null || key.isBlank()) {
			throw new ProvisioningRefusedException("grant_key is required");
		}
		if (!key.equals(CustodianIdGenerator.normalizePartyId(key))) {
			throw new ProvisioningRefusedException("grant_key must not begin or end with a space or invisible character");
		}
		try {
			ids.authorizationId(key);
		}
		catch (IllegalArgumentException e) {
			throw new ProvisioningRefusedException("grant_key must be at most 64 characters with no space or control character");
		}
		if (command.clientId() == null || command.clientId().isBlank()) {
			throw new ProvisioningRefusedException("client_id is required");
		}
		ClientAccessTokenScope scope = ClientAccessTokenScope.of(command.scope())
				.orElseThrow(() -> new ProvisioningRefusedException("scope is not a client access token scope"));
		Instant expiresAt = command.expiresAt();
		if (expiresAt == null || !expiresAt.isAfter(clock.instant())) {
			throw new ProvisioningRefusedException("expires_at must be in the future");
		}
		return scope;
	}

	private SubscriptionEntity newSubscription(SubscriptionKind kind, ApplicationInformationEntity application,
											   AuthorizationEntity authorization) {
		SubscriptionEntity subscription = new SubscriptionEntity(ids.subscriptionId(authorization.getId(), kind));
		subscription.setApplicationInformation(application);
		subscription.setAuthorization(authorization);
		subscription.setUsagePoints(new ArrayList<>());
		authorization.getSubscriptions().add(subscription);
		return subscription;
	}

	private String bulkUri(SubscriptionEntity subscription) {
		return EspiBatchUri.batchBulk(resourceBaseUri, subscription.getId());
	}
}
