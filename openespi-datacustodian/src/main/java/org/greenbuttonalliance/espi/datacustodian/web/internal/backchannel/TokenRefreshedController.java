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
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.GrantRevokedRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.TokenIssuedRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.TokenRefreshedRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * AS&rarr;DC back-channel (#415, #429) for a customer grant's tokens and end. Not part of the ESPI standard; same HTTP Basic chain as
 * the other {@code /internal/backchannel/} endpoints.
 * <ul>
 *   <li>{@code token-issued}: the AS saved the grant's first token, so the PENDING grant provisioning stored becomes
 *       ACTIVE. Until then the grant is never live: the AS can still refuse the token after provisioning. The AS
 *       sends it once per code exchange; on any failure it refuses the exchange and revokes the grant
 *       ({@code revoked}).</li>
 *   <li>{@code token-refreshed}: the refresh-time check. The AS reports each refreshed access token's expiry so the
 *       DC's stored expiry follows the token, and a grant still PENDING is activated (a refresh is proof the AS issued
 *       the token); a refusal here makes the AS refuse the refresh and remove its authorization.</li>
 *   <li>{@code revoked}: the AS ended the grant (the Third Party or an administrator revoked its tokens, the client
 *       was deleted, or the AS refused a code exchange or a refresh), so the ACTIVE or PENDING grant becomes REVOKED.
 *       Idempotent: a grant already ended answers 204.</li>
 * </ul>
 *
 * <p>Every refusal (unknown correlation id, a client Authorization, a grant revoked or ended, one outside its term)
 * is the same 404 body, so the answer says nothing about which check failed.</p>
 */
@Slf4j
@RestController
@RequestMapping("/internal/backchannel/v1/authorizations")
@RequiredArgsConstructor
public class TokenRefreshedController {

	private final SubscriptionProvisioningService provisioningService;

	@PostMapping("/token-issued")
	public ResponseEntity<Map<String, String>> tokenIssued(@Valid @RequestBody TokenIssuedRequest request) {
		return provisioningService.activateCustomerGrant(request.correlationId())
				? ResponseEntity.noContent().build()
				: notFound();
	}

	@PostMapping("/token-refreshed")
	public ResponseEntity<Map<String, String>> tokenRefreshed(@Valid @RequestBody TokenRefreshedRequest request) {
		if (provisioningService.recordTokenRefresh(request.correlationId(), request.expiresAt(), Instant.now())) {
			return ResponseEntity.noContent().build();
		}
		return notFound();
	}

	@PostMapping("/revoked")
	public ResponseEntity<Map<String, String>> revoked(@Valid @RequestBody GrantRevokedRequest request) {
		return provisioningService.revokeCustomerGrant(request.correlationId())
				? ResponseEntity.noContent().build()
				: notFound();
	}

	private static ResponseEntity<Map<String, String>> notFound() {
		return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON).body(Map.of(
				"error", "not_found",
				"error_description", "The request cannot be processed"));
	}

	/** A request that fails validation or cannot be read gets one fixed body, never Boot's {@code /error}. */
	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			HttpMediaTypeNotSupportedException.class, HttpMediaTypeNotAcceptableException.class})
	public ResponseEntity<Map<String, String>> handleMalformedRequest(Exception e) {
		log.debug("Back-channel token-refreshed rejected: malformed request ({})", e.getClass().getSimpleName());
		return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(Map.of(
				"error", "invalid_request",
				"error_description", "The request is not valid"));
	}
}
