/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.thirdparty.notification;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Says which stored URIs a notification names (GHSA-4jh5-c6xr-c68p). The notification endpoint takes its BatchList
 * unauthenticated, so a URI in it is only acted on when it is, exactly, a URI the Third Party itself stored from a
 * Data Custodian's token response or registration: an active Authorization's {@code resourceURI},
 * {@code customerResourceURI} or {@code authorizationURI}, or an ApplicationInformation's
 * {@code registrationClientUri}. Any other URI is ignored.
 *
 * <p>The URI is compared without its query: a Data Custodian may add the time window of the new data
 * ({@code published-min}, {@code published-max}). The query is never sent anywhere. The database finds the
 * candidates, but its collation may ignore case or accents (MySQL's does), so each candidate is checked again with
 * {@link String#equals}, and a target always carries the stored URI, never the caller's. Whether an Authorization is
 * Bulk comes from its stored grant type, never from the shape of the URI the caller sent.</p>
 */
@Component
public class NotificationTargets {

	/** URIs per query: each is bound three times, well under every supported database's parameter limit. */
	static final int QUERY_BATCH = 500;

	private final AuthorizationRepository authorizations;
	private final ApplicationInformationRepository applications;

	public NotificationTargets(AuthorizationRepository authorizations, ApplicationInformationRepository applications) {
		this.authorizations = authorizations;
		this.applications = applications;
	}

	/**
	 * The targets of the notified URIs, in the order notified, one per stored URI; unrecognised URIs are left out.
	 */
	@Transactional(readOnly = true)
	public List<NotificationTarget> matchAll(Collection<String> notifiedUris) {
		Set<String> uris = new LinkedHashSet<>();
		for (String notified : notifiedUris) {
			String uri = withoutQuery(notified);
			if (uri != null) {
				uris.add(uri);
			}
		}

		Map<String, NotificationTarget> found = new HashMap<>();
		List<String> all = new ArrayList<>(uris);
		for (int from = 0; from < all.size(); from += QUERY_BATCH) {
			List<String> batch = all.subList(from, Math.min(all.size(), from + QUERY_BATCH));
			for (AuthorizationEntity authorization : authorizations.findAllByStatusAndAnyUriIn(
					AuthorizationEntity.STATUS_ACTIVE, batch)) {
				for (NotificationTarget target : targets(authorization)) {
					found.putIfAbsent(target.uri(), target);
				}
			}
			for (String stored : applications.findRegistrationClientUrisIn(batch)) {
				if (stored != null) {
					found.putIfAbsent(stored, new NotificationTarget.ApplicationInformation(stored));
				}
			}
		}

		// Exact equality: a lookup by the notified string, in a map keyed by the stored strings.
		Map<String, NotificationTarget> matched = new LinkedHashMap<>();
		for (String uri : uris) {
			NotificationTarget target = found.get(uri);
			if (target != null) {
				matched.putIfAbsent(uri, target);
			}
		}
		return List.copyOf(matched.values());
	}

	private static String withoutQuery(String notified) {
		if (notified == null || notified.isBlank()) {
			return null;
		}
		int query = notified.indexOf('?');
		String uri = query < 0 ? notified : notified.substring(0, query);
		return uri.isEmpty() ? null : uri;
	}

	/** Every stored URI of the Authorization, each as the target it is. */
	private static List<NotificationTarget> targets(AuthorizationEntity authorization) {
		List<NotificationTarget> targets = new ArrayList<>();
		if (authorization.getAuthorizationURI() != null) {
			targets.add(new NotificationTarget.AuthorizationResource(authorization.getAuthorizationURI(), authorization.getId()));
		}
		if (authorization.getGrantType() == GrantType.CLIENT_CREDENTIALS) {
			for (String uri : new String[]{authorization.getResourceURI(), authorization.getCustomerResourceURI()}) {
				if (uri != null) {
					targets.add(new NotificationTarget.Bulk(uri, authorization.getId()));
				}
			}
		} else if (authorization.getGrantType() == GrantType.AUTHORIZATION_CODE && authorization.getRetailCustomer() != null) {
			// a null check on the reference only: the retail customer is not loaded
			if (authorization.getResourceURI() != null) {
				targets.add(new NotificationTarget.CustomerSubscription(authorization.getResourceURI(), authorization.getId()));
			}
			if (authorization.getCustomerResourceURI() != null) {
				targets.add(new NotificationTarget.CustomerResource(authorization.getCustomerResourceURI(), authorization.getId()));
			}
		}
		return targets;
	}
}
