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

import java.util.UUID;

/**
 * A notified URI the Third Party recognised as one it stores (GHSA-4jh5-c6xr-c68p). Every kind is recorded; none is
 * fetched on a notification yet (#400). Each kind is to be read with its own token: a customer Authorization's
 * resource URIs with that Authorization's access token, a Bulk Authorization's resource URIs and every Authorization
 * URI with the client access token, and an ApplicationInformation's registration client URI with the registration
 * access token.
 *
 * @see NotificationTargets
 */
public sealed interface NotificationTarget {

	/** The stored URI the notified URI matched (the notified URI without its query). */
	String uri();

	/** A customer Authorization's {@code resourceURI} (its {@code Batch/Subscription}). */
	record CustomerSubscription(String uri, UUID authorizationId) implements NotificationTarget {
	}

	/** A customer Authorization's {@code customerResourceURI} (its {@code Batch/RetailCustomer}). */
	record CustomerResource(String uri, UUID authorizationId) implements NotificationTarget {
	}

	/** A Bulk (client_credentials) Authorization's {@code resourceURI} or {@code customerResourceURI}. */
	record Bulk(String uri, UUID authorizationId) implements NotificationTarget {
	}

	/** An Authorization's {@code authorizationURI}. */
	record AuthorizationResource(String uri, UUID authorizationId) implements NotificationTarget {
	}

	/** An ApplicationInformation's {@code registrationClientUri}. */
	record ApplicationInformation(String uri) implements NotificationTarget {
	}
}
