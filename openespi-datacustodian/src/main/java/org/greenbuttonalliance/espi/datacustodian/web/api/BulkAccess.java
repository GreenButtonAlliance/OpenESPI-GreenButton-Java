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

package org.greenbuttonalliance.espi.datacustodian.web.api;

import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.SubscriptionKind;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.SubscriptionRepository;
import org.greenbuttonalliance.espi.common.scope.EspiScope;
import org.greenbuttonalliance.espi.common.scope.FunctionBlock;
import org.greenbuttonalliance.espi.common.scope.ResourceFbPolicy;
import org.greenbuttonalliance.espi.datacustodian.web.api.SubscriptionFeedAssembler.Grants;
import org.greenbuttonalliance.espi.datacustodian.web.api.scope.ScopeResolver;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Who may read a {@code Batch/Bulk/{bulkId}} feed, and whose data it holds (#256). One place for both rules, so the
 * feed (and, with #427, the Bulk notification) never disagree.
 *
 * <p><b>The Bulk</b> ({@link #find}): {@code bulkId} is a Bulk Subscription (no RetailCustomer) that #202's
 * provisioning made for a Third Party client access token's Authorization: its id is that Authorization's
 * {@code subscriptionId(…, BULK)} (energy) or {@code (…, CUSTOMER_BULK)} (Retail Customer), the Authorization is a
 * {@code client_credentials} grant with no RetailCustomer that is active (ACTIVE and not expired), and both belong
 * to one application. A client access token may read only a Bulk id of its own introspected URIs
 * ({@link ScopeResolver#bulkIds}) whose application is the token's {@code client_id}; the DataCustodian admin any
 * Bulk that passes the other checks. Anything else is empty (404), with no hint which check failed.</p>
 *
 * <p><b>The members</b> ({@link #members}): the application's live customer grants, by Authorization id. A grant is
 * live ({@link AuthorizationEntity#isLive}, #415) when it has a RetailCustomer, is ACTIVE, {@code now} lies inside
 * its {@code authorizedPeriod} (duration 0: no end) and the expiry of its latest access token, which the
 * back-channel records at provisioning and on every refresh, has not passed. It fails closed: a grant with no
 * {@code authorizedPeriod} (no term, which is not "no end") or no stored expiry is left out, since the DC could not
 * tell a grant that has ended at the AS from a live one. Each grant comes with its own Subscription
 * ({@code subscriptionId(…, ENERGY)} or {@code (…, CUSTOMER)}). In the Third Party's view a grant is in only when its parsed scope grants the Bulk's
 * Function Block (FB_35 energy, FB_67 Retail Customer: parsed, never a substring match) and the Function Blocks
 * its own token needs for that Subscription ({@link ResourceFbPolicy#usageSubscription},
 * {@link ResourceFbPolicy#customerSubscription}); in the DataCustodian admin's view (owner decision, 2026-12-28)
 * every such grant with that Subscription, Bulk consent not checked. A grant whose stored scope does not parse is
 * left out, with one WARN line naming only its Authorization id, never read as "no limits".</p>
 */
@Slf4j
@Component
@Transactional(readOnly = true)
public class BulkAccess {

	/** The two Bulks of #202: the Subscription kinds of the Bulk and of each member, and the consent FB. */
	public enum Kind {
		ENERGY(SubscriptionKind.BULK, SubscriptionKind.ENERGY, FunctionBlock.FB_35),
		RETAIL_CUSTOMER(SubscriptionKind.CUSTOMER_BULK, SubscriptionKind.CUSTOMER, FunctionBlock.FB_67);

		private final SubscriptionKind bulkKind;
		private final SubscriptionKind memberKind;
		private final FunctionBlock consent;

		Kind(SubscriptionKind bulkKind, SubscriptionKind memberKind, FunctionBlock consent) {
			this.bulkKind = bulkKind;
			this.memberKind = memberKind;
			this.consent = consent;
		}
	}

	/** A readable Bulk: its kind and the client access token's Authorization it was provisioned for. */
	public record Bulk(UUID id, Kind kind, AuthorizationEntity clientAuthorization) {
	}

	/**
	 * One customer in a Bulk: their grant, its Subscription, and what the grant releases ({@code grants} null when it
	 * releases nothing: only in the admin's view, for a grant whose own token could not read its Subscription).
	 */
	public record Member(AuthorizationEntity authorization, SubscriptionEntity subscription, Grants grants) {
	}

	private final ScopeResolver scopeResolver;
	private final SubscriptionAccess subscriptionAccess;
	private final SubscriptionRepository subscriptionRepository;
	private final AuthorizationRepository authorizationRepository;
	private final CustodianIdGenerator ids;
	private final ResourceFbPolicy policy;
	private final Clock clock = Clock.systemUTC();

	public BulkAccess(ScopeResolver scopeResolver, SubscriptionAccess subscriptionAccess,
					  SubscriptionRepository subscriptionRepository, AuthorizationRepository authorizationRepository,
					  CustodianIdGenerator ids, ResourceFbPolicy policy) {
		this.scopeResolver = scopeResolver;
		this.subscriptionAccess = subscriptionAccess;
		this.subscriptionRepository = subscriptionRepository;
		this.authorizationRepository = authorizationRepository;
		this.ids = ids;
		this.policy = policy;
	}

	/** The Bulk the caller may read, or empty: see {@link BulkAccess}. */
	public Optional<Bulk> find(UUID bulkId, Authentication authentication) {
		if (bulkId == null) {
			return Optional.empty();
		}
		boolean admin = scopeResolver.isAdmin(authentication);
		if (!admin && !scopeResolver.bulkIds(authentication).contains(bulkId)) {
			return Optional.empty();
		}
		Optional<SubscriptionEntity> found = subscriptionRepository.findById(bulkId);
		if (found.isEmpty() || found.get().getRetailCustomer() != null) {
			return Optional.empty();
		}
		SubscriptionEntity subscription = found.get();
		AuthorizationEntity authorization = subscription.getAuthorization();
		ApplicationInformationEntity application = subscription.getApplicationInformation();
		if (authorization == null || application == null || authorization.getApplicationInformation() == null
				|| !application.getId().equals(authorization.getApplicationInformation().getId())
				|| authorization.getRetailCustomer() != null
				|| authorization.getGrantType() != GrantType.CLIENT_CREDENTIALS
				|| !authorization.isActive()) {
			return Optional.empty();
		}
		Optional<Kind> kind = kindOf(bulkId, authorization.getId());
		if (kind.isEmpty()) {
			return Optional.empty();
		}
		if (!admin && !AdminCaller.clientId(authentication).map(clientId -> clientId.equals(application.getClientId()))
				.orElse(false)) {
			return Optional.empty();
		}
		return Optional.of(new Bulk(bulkId, kind.get(), authorization));
	}

	/**
	 * The Bulk's members, by Authorization id: the Third Party's view, or ({@code adminView}) the DataCustodian
	 * admin's. See {@link BulkAccess}.
	 */
	public List<Member> members(Bulk bulk, boolean adminView) {
		Kind kind = bulk.kind();
		UUID applicationId = bulk.clientAuthorization().getApplicationInformation().getId();
		Instant now = clock.instant(); // one instant for every grant of this request
		List<Member> members = new ArrayList<>();
		for (AuthorizationEntity grant : authorizationRepository.findActiveCustomerGrants(applicationId)) {
			// The live-grant rule (#415): ACTIVE, inside its term and its access token's expiry not passed. Fails
			// closed: a grant with no term (no authorizedPeriod, not "no end") or no stored expiry is left out.
			if (!grant.isLive(now)) {
				continue;
			}
			EspiScope scope;
			try {
				scope = EspiScope.parse(grant.getScope());
			} catch (IllegalArgumentException ex) {
				// The Authorization id only: never the scope text, the customer or the exception message.
				log.warn("Bulk: authorization {} has an unreadable scope and is left out", grant.getId());
				continue;
			}
			Set<Integer> fbs = scope.functionBlocks();
			if (!adminView && !(scope.containsFunctionBlock(kind.consent.getId()) && grantsSubscription(kind, fbs))) {
				continue;
			}
			UUID subscriptionId = ids.subscriptionId(grant.getId(), kind.memberKind);
			Optional<SubscriptionEntity> subscription = subscriptionRepository.findById(subscriptionId)
					.filter(s -> s.getRetailCustomer() != null && s.getAuthorization() != null
							&& grant.getId().equals(s.getAuthorization().getId()));
			if (subscription.isEmpty()) {
				continue;
			}
			// Its own token could not read this Subscription (no FB_4 and commodity FB, which REQ.21 makes
			// mandatory): in the admin's view, the grant with no data at all, never summaries on their own.
			Grants grants = grantsSubscription(kind, fbs) ? subscriptionAccess.grants(scope) : null;
			members.add(new Member(grant, subscription.get(), grants));
		}
		return members;
	}

	/** Whether these Function Blocks let the grant's own token read its Subscription of this kind. */
	private boolean grantsSubscription(Kind kind, Set<Integer> fbs) {
		return kind == Kind.ENERGY ? policy.usageSubscription(fbs) : policy.customerSubscription(fbs);
	}

	/** The Bulk's kind, recognised from the id derivation (the kind is not stored). */
	private Optional<Kind> kindOf(UUID bulkId, UUID authorizationId) {
		for (Kind kind : Kind.values()) {
			if (Objects.equals(bulkId, ids.subscriptionId(authorizationId, kind.bulkKind))) {
				return Optional.of(kind);
			}
		}
		return Optional.empty();
	}
}
