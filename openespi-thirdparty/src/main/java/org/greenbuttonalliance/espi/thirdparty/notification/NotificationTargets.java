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

import java.util.Optional;

/**
 * Says which stored URI a notified URI is, if any (GHSA-4jh5-c6xr-c68p). The notification endpoint takes its
 * BatchList unauthenticated, so a URI in it is only acted on when it is, exactly, a URI the Third Party itself
 * stored from a Data Custodian's token response or registration: an active Authorization's {@code resourceURI},
 * {@code customerResourceURI} or {@code authorizationURI}, or an ApplicationInformation's
 * {@code registrationClientUri}. Any other URI is ignored.
 *
 * <p>The URI is compared without its query: a Data Custodian may add the time window of the new data
 * ({@code published-min}, {@code published-max}). The query is never sent anywhere. Whether an Authorization is
 * Bulk comes from its stored grant type, never from the shape of the URI the caller sent.</p>
 */
@Component
public class NotificationTargets {

	private final AuthorizationRepository authorizations;
	private final ApplicationInformationRepository applications;

	public NotificationTargets(AuthorizationRepository authorizations, ApplicationInformationRepository applications) {
		this.authorizations = authorizations;
		this.applications = applications;
	}

	@Transactional(readOnly = true)
	public Optional<NotificationTarget> match(String notifiedUri) {
		if (notifiedUri == null || notifiedUri.isBlank()) {
			return Optional.empty();
		}
		int query = notifiedUri.indexOf('?');
		String uri = query < 0 ? notifiedUri : notifiedUri.substring(0, query);
		if (uri.isEmpty()) {
			return Optional.empty();
		}
		for (AuthorizationEntity authorization : authorizations.findAllByStatusAndAnyUri(AuthorizationEntity.STATUS_ACTIVE, uri)) {
			Optional<NotificationTarget> target = classify(uri, authorization);
			if (target.isPresent()) {
				return target;
			}
		}
		return applications.existsByRegistrationClientUri(uri)
				? Optional.of(new NotificationTarget.ApplicationInformation(uri))
				: Optional.empty();
	}

	private static Optional<NotificationTarget> classify(String uri, AuthorizationEntity authorization) {
		if (uri.equals(authorization.getAuthorizationURI())) {
			return Optional.of(new NotificationTarget.AuthorizationResource(uri, authorization.getId()));
		}
		if (authorization.getGrantType() == GrantType.CLIENT_CREDENTIALS) {
			return Optional.of(new NotificationTarget.Bulk(uri, authorization.getId()));
		}
		if (authorization.getGrantType() != GrantType.AUTHORIZATION_CODE || authorization.getRetailCustomer() == null) {
			return Optional.empty();
		}
		if (uri.equals(authorization.getResourceURI())) {
			return Optional.of(new NotificationTarget.CustomerSubscription(uri, authorization.getId(),
					authorization.getRetailCustomer().getUsername()));
		}
		return Optional.of(new NotificationTarget.CustomerResource(uri, authorization.getId()));
	}
}
