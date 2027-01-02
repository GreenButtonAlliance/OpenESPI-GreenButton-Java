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

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.common.enums.TokenType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.scope.EspiScope;
import org.greenbuttonalliance.espi.common.uri.EspiBatchUri;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.SubscriptionKind;
import org.greenbuttonalliance.espi.common.service.ProvisioningRefusedException;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Default implementation of {@link SubscriptionProvisioningService}.
 *
 * <p>Builds the {@link AuthorizationEntity} aggregate and persists it via the aggregate root:
 * {@code cascade = ALL} on {@code AuthorizationEntity.subscriptions} (PR B1) carries the
 * Subscriptions through with one {@code save}. URIs returned to the AS are absolute and use
 * {@code espi.resources.base-uri}.</p>
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class SubscriptionProvisioningServiceImpl implements SubscriptionProvisioningService {

	/** The last second of year 9999 (epoch seconds): no term may start, last or end later (#415). */
	static final long LAST_SECOND_OF_9999 = 253_402_300_799L;

	private final AuthorizationRepository authorizationRepository;
	private final ApplicationInformationRepository applicationInformationRepository;
	private final RetailCustomerRepository retailCustomerRepository;
	private final UsagePointRepository usagePointRepository;
	private final CustodianIdGenerator ids;

	/**
	 * Canonical absolute base URI for ESPI resources, used to build {@code resource_uri} and
	 * {@code authorization_uri} returned to the AS. Defaulted for unit tests; overridden in
	 * production by {@code application.yml}.
	 */
	@Value("${espi.resources.base-uri:http://localhost:8081/DataCustodian/espi/1_1/resource}")
	private String resourceBaseUri;

	@Override
	public SubscriptionProvisionResult provisionFromGrant(SubscriptionProvisionCommand command) {
		validate(command);

		EspiScope scope = parseScope(command.grantedScope());

		// #202 idempotency (defense in depth): one AS grant (correlation id) provisions exactly one
		// Authorization aggregate. A retried/repeated call returns what was already created. The ids are derived
		// from the correlation id (#372), and a new AuthorizationEntity is persisted, not merged (Persistable), so
		// without this lookup a replay would fail on the primary key instead of returning the stored grant.
		Optional<AuthorizationEntity> existing = authorizationRepository.findByCorrelationId(command.correlationId());
		if (existing.isPresent()) {
			return existingResult(existing.get(), command);
		}

		ApplicationInformationEntity application = applicationInformationRepository
				.findByClientId(command.clientId())
				.orElseThrow(() -> new ProvisioningRefusedException("Unknown client_id"));

		RetailCustomerEntity customer = retailCustomerRepository
				.findById(command.retailCustomerId())
				.orElseThrow(() -> new ProvisioningRefusedException("Unknown retail_customer_id"));

		List<UsagePointEntity> usagePoints = resolveUsagePoints(command.selectedUsagePointIds(), customer);
		boolean includesEnergy = !usagePoints.isEmpty();
		// REQ.21.6.1.2: customerResourceURI (and so the customer subscription) is produced exactly
		// when the scope includes FB_51. The PII resource FBs (54-62) keep gating the individual
		// customer resources at the resource server; they no longer trigger the subscription (#202).
		boolean includesPii = scope.includesRetailCustomerResource();

		if (!includesEnergy && !includesPii) {
			throw new ProvisioningRefusedException(
					"Grant must include at least one selected usage point OR the RetailCustomer FB_51 scope");
		}

		AuthorizationEntity authorization = newAuthorization(command, application, customer, includesPii);

		SubscriptionEntity resourceSubscription = includesEnergy
				? newSubscription(SubscriptionKind.ENERGY, application, customer, usagePoints, authorization)
				: null;
		SubscriptionEntity customerSubscription = includesPii
				? newSubscription(SubscriptionKind.CUSTOMER, application, customer, List.of(), authorization)
				: null;

		String resourceUri = resourceSubscription != null ? subscriptionUri(resourceSubscription.getId()) : null;
		if (resourceUri != null) {
			authorization.setResourceURI(resourceUri);
		}
		String authorizationUri = authorizationUri(authorization.getId());
		authorization.setAuthorizationURI(authorizationUri);

		AuthorizationEntity persisted = authorizationRepository.save(authorization);

		log.info("Provisioned authorization {} for client {} customer {} (pii={}, usagePoints={})",
				persisted.getId(), command.clientId(), command.retailCustomerId(), includesPii, usagePoints.size());
		logGrantKey(command.correlationId(), persisted.getId());

		return new SubscriptionProvisionResult(
				persisted.getId(),
				resourceSubscription != null ? resourceSubscription.getId() : null,
				customerSubscription != null ? customerSubscription.getId() : null,
				resourceUri,
				authorizationUri,
				persisted.getCustomerResourceURI()
		);
	}

	/**
	 * The one line that joins the AS's correlation id to the DC's Authorization id, which every line above DEBUG
	 * names instead: the correlation id is the grant's key, so a deployed server never logs it (#457).
	 */
	private static void logGrantKey(String correlationId, UUID authorizationId) {
		log.debug("correlation_id={} is authorization {}", correlationId, authorizationId);
	}

	/**
	 * Rebuilds the result for an Authorization already provisioned for this correlation id. The
	 * replay must come from the same client and customer; anything else is a correlation-id
	 * collision and is rejected rather than handing one grant's resources to another.
	 */
	private SubscriptionProvisionResult existingResult(AuthorizationEntity existing,
														SubscriptionProvisionCommand command) {
		logGrantKey(command.correlationId(), existing.getId());
		boolean sameClient = command.clientId().equals(existing.getThirdParty());
		boolean sameCustomer = existing.getRetailCustomer() != null
				&& command.retailCustomerId().equals(existing.getRetailCustomer().getId());
		if (!sameClient || !sameCustomer) {
			// No client or customer value is logged: the received client_id is unchecked input, and the
			// customer id is the stored Authorization's to look up.
			log.warn("Back-channel provisioning refused: the correlation_id is already bound to authorization {}"
					+ " (clientMismatch={}, customerMismatch={})", existing.getId(), !sameClient, !sameCustomer);
			throw new ProvisioningRefusedException(
					"correlation_id is already bound to another grant");
		}
		// #415: a replay is the same grant, so its term must be the stored one; only the expiry may move, later
		DateTimeInterval stored = existing.getAuthorizedPeriod();
		DateTimeInterval sent = command.authorizedPeriod();
		if (stored == null || !Objects.equals(stored.getStart(), sent.getStart())
				|| !Objects.equals(stored.getDuration(), sent.getDuration())) {
			log.warn("Back-channel provisioning refused: the correlation_id is already bound to authorization {}"
					+ " (termMismatch=true)", existing.getId());
			throw new ProvisioningRefusedException(
					"correlation_id is already bound to another grant");
		}
		// the atomic update, never a write of the loaded entity (a concurrent revoke must not be overwritten)
		authorizationRepository.extendCustomerGrantExpiry(command.correlationId(),
				clampToTerm(command.expiresAt(), stored).toEpochMilli());
		UUID resourceSubscriptionId = EspiBatchUri.subscriptionId(existing.getResourceURI())
				.map(UUID::fromString).orElse(null);
		UUID customerSubscriptionId = existing.getSubscriptions().stream()
				.map(SubscriptionEntity::getId)
				.filter(id -> !id.equals(resourceSubscriptionId))
				.findFirst()
				.orElse(null);
		log.info("Back-channel provision replay: returning existing authorization {}", existing.getId());
		return new SubscriptionProvisionResult(
				existing.getId(),
				resourceSubscriptionId,
				existing.getCustomerResourceURI() != null ? customerSubscriptionId : null,
				existing.getResourceURI(),
				existing.getAuthorizationURI(),
				existing.getCustomerResourceURI());
	}

	@Override
	public boolean recordTokenRefresh(String correlationId, Instant expiresAt, Instant now) {
		Objects.requireNonNull(expiresAt, "expiresAt");
		Objects.requireNonNull(now, "now");
		if (correlationId == null) {
			return false;
		}
		Optional<AuthorizationEntity> found = authorizationRepository.findByCorrelationId(correlationId);
		if (found.isEmpty()) {
			log.debug("Token refresh not recorded: no authorization for correlation_id={}", correlationId);
			return false;
		}
		AuthorizationEntity grant = found.get();
		// one answer for every refusal (the caller learns nothing about which check failed)
		// the status itself, never isActive() (which also asks the stored expiry, and A′ never does)
		boolean pending = grant.isPending();
		boolean active = AuthorizationEntity.STATUS_ACTIVE.equals(grant.getStatus());
		if (grant.getRetailCustomer() == null || !(pending || active) || !grant.insideTerm(now)) {
			log.debug("Token refresh not recorded: authorization {} is not a live customer grant", grant.getId());
			return false;
		}
		if (pending) {
			// a refresh token exists only once the AS saved the grant's first token: the retry of activation.
			// 0 rows when a revoke (or a concurrent activation) got there first; the update below decides.
			authorizationRepository.activatePendingCustomerGrant(correlationId);
		}
		// one statement that writes only expires_in: the loaded entity is never changed, so it is never flushed
		// over a revoke committed meanwhile (the update itself requires ACTIVE or PENDING, and a grant this path
		// found PENDING is ACTIVE by now unless revoked)
		return authorizationRepository.extendCustomerGrantExpiry(correlationId,
				clampToTerm(expiresAt, grant.getAuthorizedPeriod()).toEpochMilli()) > 0;
	}

	@Override
	public boolean activateCustomerGrant(String correlationId) {
		if (correlationId == null) {
			return false;
		}
		if (authorizationRepository.activatePendingCustomerGrant(correlationId) > 0) {
			authorizationRepository.findByCorrelationId(correlationId).ifPresent(grant ->
					log.info("Customer grant activated: the AS saved its first token (authorization id={})", grant.getId()));
			return true;
		}
		// Not PENDING: already ACTIVE (a repeated call, or a refresh activated it first) is success; anything else
		// (unknown, a client Authorization, revoked, expired) is the one refusal
		boolean active = authorizationRepository.findByCorrelationId(correlationId)
				.filter(grant -> grant.getRetailCustomer() != null
						&& AuthorizationEntity.STATUS_ACTIVE.equals(grant.getStatus()))
				.isPresent();
		if (!active) {
			log.debug("Customer grant not activated: correlation_id={} names no PENDING or ACTIVE customer grant",
					correlationId);
		}
		return active;
	}

	@Override
	@Transactional
	public boolean revokeCustomerGrant(String correlationId) {
		if (correlationId == null || correlationId.isBlank()) {
			return false;
		}
		if (authorizationRepository.revokeCustomerGrant(correlationId) > 0) {
			authorizationRepository.findByCorrelationId(correlationId).ifPresent(grant ->
					log.info("Customer grant revoked by the AS (authorization id={})", grant.getId()));
			return true;
		}
		// Not ACTIVE or PENDING: already ended (a repeated call) is success; anything else (unknown, a client
		// Authorization) is the one refusal. Status strings, never isActive(): that one checks expiry.
		boolean ended = authorizationRepository.findByCorrelationId(correlationId)
				.filter(grant -> grant.getRetailCustomer() != null
						&& (AuthorizationEntity.STATUS_REVOKED.equals(grant.getStatus())
						|| AuthorizationEntity.STATUS_EXPIRED.equals(grant.getStatus())))
				.isPresent();
		if (!ended) {
			log.debug("Customer grant not revoked: correlation_id={} names no customer grant", correlationId);
		}
		return ended;
	}

	/**
	 * Defence in depth (#415): the AS already caps a token at the term's end, so a later {@code expires_at} is
	 * stored as the end instead. Never a refusal. No end (duration 0) clamps nothing.
	 *
	 * <p>A term whose end overflows or lies past any {@link Instant} is no valid term: it has no end to clamp to,
	 * and the expiry is returned unchanged. Such a grant is never live ({@link AuthorizationEntity#insideTerm}
	 * fails closed on it), and provisioning refuses one ({@link #validate}), so the expiry stored for it grants
	 * nothing.</p>
	 */
	static Instant clampToTerm(Instant expiresAt, DateTimeInterval term) {
		if (term == null || term.getStart() == null || term.getDuration() == null || term.getDuration() <= 0) {
			return expiresAt;
		}
		Instant end;
		try {
			end = Instant.ofEpochSecond(Math.addExact(term.getStart(), term.getDuration()));
		} catch (ArithmeticException | DateTimeException outOfRange) {
			return expiresAt;
		}
		return expiresAt.isAfter(end) ? end : expiresAt;
	}

	private void validate(SubscriptionProvisionCommand command) {
		Objects.requireNonNull(command, "command");
		// #372: the Authorization id is derived from the grant's correlation id; there is no fallback
		if (command.correlationId() == null || command.correlationId().isBlank()) {
			throw new ProvisioningRefusedException("correlation_id is required");
		}
		// The id ignores invisible characters at the ends but the correlation id lookup does not: a padded replay
		// would miss the lookup yet derive another grant's ids (checkpoint 2). Messages never echo the value.
		if (!command.correlationId().equals(CustodianIdGenerator.normalizePartyId(command.correlationId()))) {
			throw new ProvisioningRefusedException("correlation_id must not begin or end with a space or invisible character");
		}
		try {
			ids.authorizationId(command.correlationId());
		}
		catch (IllegalArgumentException e) {
			throw new ProvisioningRefusedException(
					"correlation_id must be at most 64 characters with no space or control character");
		}
		if (command.clientId() == null || command.clientId().isBlank()) {
			throw new ProvisioningRefusedException("client_id is required");
		}
		if (command.grantedScope() == null || command.grantedScope().isBlank()) {
			throw new ProvisioningRefusedException("granted_scope is required");
		}
		if (command.retailCustomerId() == null) {
			throw new ProvisioningRefusedException("retail_customer_id is required");
		}
		// #415: a grant without a term fails closed everywhere, so none is provisioned; duration 0 (no end) is a term
		DateTimeInterval period = command.authorizedPeriod();
		if (period == null || period.getStart() == null || period.getDuration() == null
				|| period.getStart() < 0 || period.getDuration() < 0) {
			throw new ProvisioningRefusedException("authorized_period is required");
		}
		// No term ends after year 9999 (as the AS's GrantTerm), so start + duration never overflows anywhere, and
		// none lasts longer than espi.xsd's UInt32 duration, so its export stays valid
		if (period.getStart() > LAST_SECOND_OF_9999 || period.getDuration() > DateTimeInterval.MAX_DURATION_SECONDS
				|| period.getStart() + period.getDuration() > LAST_SECOND_OF_9999) {
			throw new ProvisioningRefusedException("authorized_period is out of range");
		}
		if (command.expiresAt() == null) {
			throw new ProvisioningRefusedException("expires_at is required");
		}
	}

	/** The parser's message quotes the scope's value, so neither it nor its exception is passed on (#384). */
	private static EspiScope parseScope(String grantedScope) {
		try {
			return EspiScope.parse(grantedScope);
		}
		catch (IllegalArgumentException e) {
			throw new ProvisioningRefusedException("granted_scope is not a valid ESPI scope");
		}
	}

	private List<UsagePointEntity> resolveUsagePoints(List<UUID> usagePointIds, RetailCustomerEntity customer) {
		if (usagePointIds == null || usagePointIds.isEmpty()) {
			return List.of();
		}
		List<UsagePointEntity> resolved = new ArrayList<>(usagePointIds.size());
		for (UUID id : usagePointIds) {
			UsagePointEntity up = usagePointRepository.findById(id)
					.orElseThrow(() -> new ProvisioningRefusedException("Unknown usage_point_id"));
			if (up.getRetailCustomer() == null || !customer.getId().equals(up.getRetailCustomer().getId())) {
				throw new ProvisioningRefusedException("A usage_point_id does not belong to the retail_customer_id");
			}
			resolved.add(up);
		}
		return resolved;
	}

	private AuthorizationEntity newAuthorization(SubscriptionProvisionCommand command,
												 ApplicationInformationEntity application,
												 RetailCustomerEntity customer,
												 boolean includesPii) {
		AuthorizationEntity authorization = new AuthorizationEntity(customer, application, command.grantedScope());
		authorization.setId(ids.authorizationId(command.correlationId()));
		authorization.setThirdParty(command.clientId());
		// #415: PENDING until the AS has saved the grant's first token (activateCustomerGrant). The AS can still refuse
		// the token after this call, and a grant it never completed must never be live (A′: a live grant is ACTIVE
		// and inside its term, whatever its stored expiry, so an ACTIVE orphan would stay live for its whole term).
		authorization.setStatus(AuthorizationEntity.STATUS_PENDING);
		authorization.setGrantType(GrantType.AUTHORIZATION_CODE);
		authorization.setTokenType(TokenType.BEARER); // token_type is required in espi.xsd (#412)
		authorization.setCorrelationId(command.correlationId());
		authorization.setAuthorizedPeriod(new DateTimeInterval(
				command.authorizedPeriod().getDuration(), command.authorizedPeriod().getStart()));
		authorization.extendExpiry(clampToTerm(command.expiresAt(), authorization.getAuthorizedPeriod()));
		if (includesPii) {
			// Build the canonical ESPI Batch/RetailCustomer URI from the retail-customer id DC already
			// holds (#160). DC owns this value end-to-end; it is never round-tripped through the AS.
			authorization.setCustomerResourceURI(
					EspiBatchUri.batchRetailCustomer(resourceBaseUri, command.retailCustomerId()));
		}
		return authorization;
	}

	private SubscriptionEntity newSubscription(SubscriptionKind kind,
											   ApplicationInformationEntity application,
											   RetailCustomerEntity customer,
											   List<UsagePointEntity> usagePoints,
											   AuthorizationEntity authorization) {
		SubscriptionEntity subscription = new SubscriptionEntity(ids.subscriptionId(authorization.getId(), kind));
		subscription.setRetailCustomer(customer);
		subscription.setApplicationInformation(application);
		subscription.setAuthorization(authorization);
		subscription.setUsagePoints(new ArrayList<>(usagePoints));
		authorization.getSubscriptions().add(subscription);
		return subscription;
	}

	// Canonical ESPI 4.0 Batch resource URIs via the single builder/parser shared with the consumers
	// (DC ResourceValidationFilter) — see EspiBatchUri / #160. The previous "/Subscription/{id}" form
	// omitted the required "/Batch/" segment and so failed DC's own resource validation.
	private String subscriptionUri(UUID subscriptionId) {
		return EspiBatchUri.batchSubscription(resourceBaseUri, subscriptionId);
	}

	private String authorizationUri(UUID authorizationId) {
		return EspiBatchUri.authorization(resourceBaseUri, authorizationId);
	}
}
