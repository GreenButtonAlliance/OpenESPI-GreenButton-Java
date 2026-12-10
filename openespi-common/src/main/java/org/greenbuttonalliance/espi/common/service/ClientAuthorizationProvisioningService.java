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

package org.greenbuttonalliance.espi.common.service;

import java.time.Instant;
import java.util.UUID;

/**
 * Provisions the Authorization and the Bulk Subscription(s) of a Third Party's client access token
 * ({@code client_credentials}, #202). The Authorization Server calls it through the DC back-channel; the Authorization
 * has no RetailCustomer, and each Subscription has no customer and no usage points.
 */
public interface ClientAuthorizationProvisioningService {

	/**
	 * @param command the grant details from the AS
	 * @return the ids and URIs for the token response; a replay of the same grant key returns the stored ones
	 * @throws IllegalArgumentException with a fixed message (never the value) for an invalid command, an unknown
	 *                                  client or a grant key already bound to another grant
	 */
	ClientAuthorizationResult provision(ClientAuthorizationCommand command);

	/**
	 * @param grantKey  AS-supplied key of the grant; the Authorization id is derived from it and it is stored as the
	 *                  Authorization's correlation id
	 * @param clientId  OAuth2 {@code client_id} of a registered Third Party
	 * @param scope     one of the three {@link org.greenbuttonalliance.espi.common.scope.ClientAccessTokenScope} values
	 * @param expiresAt when the access token expires; must be in the future
	 */
	record ClientAuthorizationCommand(String grantKey, String clientId, String scope, Instant expiresAt) {}

	/**
	 * @param authorizationId     the Authorization's id
	 * @param authorizationUri    the Authorization resource URI
	 * @param resourceUri         the energy Bulk URI, or {@code null} when the scope has no FB_34/FB_35
	 * @param customerResourceUri the Retail Customer Bulk URI, or {@code null} when the scope has no FB_66/FB_67
	 */
	record ClientAuthorizationResult(UUID authorizationId, String authorizationUri,
									 String resourceUri, String customerResourceUri) {}
}
