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

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationCommand;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationResult;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ClientAuthorizationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ClientAuthorizationResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AS&rarr;DC back-channel (#202): records a Third Party client access token ({@code client_credentials}, scope
 * {@code FB=34_35}, {@code FB=66_67} or {@code FB=34_35_66_67}) as a DC Authorization with its Bulk
 * Subscription(s), and returns the URIs for the token response.
 *
 * <p><strong>Not part of the ESPI standard.</strong> Mounted under {@code /internal/backchannel/}, so the
 * back-channel security chain (HTTP Basic with the shared back-channel credential) guards it, as it does
 * {@link SubscriptionProvisioningController}.</p>
 *
 * <p>Refusals carry only the service's fixed messages, never a request value (#384): a refused command is 400, and
 * a grant key that another request has just bound (the losing save of two concurrent first calls,
 * {@link DataIntegrityViolationException}) is 409.</p>
 */
@Slf4j
@RestController
@RequestMapping("/internal/backchannel/v1/client-authorizations")
@RequiredArgsConstructor
public class ClientAuthorizationProvisioningController {

	/** The service's message for a grant key already bound, used for the concurrent case too. */
	static final String GRANT_KEY_BOUND = "grant_key is already bound to another grant";

	private final ClientAuthorizationProvisioningService provisioningService;

	@PostMapping
	public ResponseEntity<ClientAuthorizationResponse> provision(@Valid @RequestBody ClientAuthorizationRequest request) {
		ClientAuthorizationResult result = provisioningService.provision(new ClientAuthorizationCommand(
				request.grantKey(), request.clientId(), request.scope(), request.expiresAt()));

		return ResponseEntity.status(HttpStatus.CREATED).body(new ClientAuthorizationResponse(
				result.authorizationId(), result.authorizationUri(), result.resourceUri(), result.customerResourceUri()));
	}

	/** The service's messages are fixed text that never echoes the request, so they are safe to log and return. */
	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<Map<String, String>> refused(IllegalArgumentException e) {
		log.warn("Client authorization back-channel refused: {}", e.getMessage());
		return ResponseEntity.badRequest().body(error("invalid_request", e.getMessage()));
	}

	/**
	 * Two first calls with one grant key: the second save breaks the unique correlation id. The exception text names
	 * the key and the database, so neither is logged nor returned.
	 */
	@ExceptionHandler(DataIntegrityViolationException.class)
	public ResponseEntity<Map<String, String>> conflict(DataIntegrityViolationException e) {
		log.warn("Client authorization back-channel refused: {} ({})", GRANT_KEY_BOUND, e.getClass().getSimpleName());
		return ResponseEntity.status(HttpStatus.CONFLICT).body(error("invalid_request", GRANT_KEY_BOUND));
	}

	/**
	 * Any other database failure is not a conflict: 500. It is answered here rather than by Spring Boot's
	 * {@code /error}, because the DC sets {@code spring.web.error.include-message: always}, which would put the
	 * exception's text (SQL, values, the database host) in the body.
	 */
	@ExceptionHandler(DataAccessException.class)
	public ResponseEntity<Map<String, String>> databaseFailure(DataAccessException e) {
		log.error("Client authorization back-channel failed: database error ({})", e.getClass().getSimpleName());
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
				.body(error("server_error", "the client authorization could not be recorded"));
	}

	private static Map<String, String> error(String code, String description) {
		return Map.of("error", code, "error_description", description);
	}
}
