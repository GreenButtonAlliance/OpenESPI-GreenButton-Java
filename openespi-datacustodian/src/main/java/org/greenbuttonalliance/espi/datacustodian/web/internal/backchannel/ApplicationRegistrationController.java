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

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService.ClientAlreadyRegisteredException;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService.UnknownClientException;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationResponse;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationTokenRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.BackchannelErrorAdvice.error;

/**
 * AS&rarr;DC back-channel (#251) for a Third Party's registration. Not part of the ESPI standard; same HTTP Basic
 * chain as the other {@code /internal/backchannel/} endpoints.
 * <ul>
 *   <li>{@code application-information}: the AS registered a Third Party. The DC records its ApplicationInformation
 *       and, when the AS issued one, its registration access token. A {@code client_id} already recorded is 409 and
 *       changes nothing.</li>
 *   <li>{@code registration-tokens}: the AS issued a registered Third Party a new registration access token, which
 *       replaces the former one. An unknown client is 404.</li>
 * </ul>
 *
 * <p>Every refusal is fixed text, never a request value (#384); the ones not answered here are
 * {@link BackchannelErrorAdvice}'s.</p>
 */
@Slf4j
@RestController
@RequestMapping("/internal/backchannel/v1")
@RequiredArgsConstructor
public class ApplicationRegistrationController {

	private final ApplicationRegistrationService registrationService;

	@PostMapping("/application-information")
	public ResponseEntity<ApplicationInformationResponse> register(
			@Valid @RequestBody ApplicationInformationRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(registrationService.register(request));
	}

	@PostMapping("/registration-tokens")
	public ResponseEntity<ApplicationInformationResponse> replaceToken(
			@Valid @RequestBody RegistrationTokenRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(registrationService.replaceToken(request));
	}

	@ExceptionHandler(ClientAlreadyRegisteredException.class)
	public ResponseEntity<Map<String, String>> alreadyRegistered(ClientAlreadyRegisteredException e) {
		log.warn("Registration back-channel refused: {}", e.getMessage());
		return error(HttpStatus.CONFLICT, "invalid_request", e.getMessage());
	}

	@ExceptionHandler(UnknownClientException.class)
	public ResponseEntity<Map<String, String>> unknownClient(UnknownClientException e) {
		log.warn("Registration back-channel refused: {}", e.getMessage());
		return error(HttpStatus.NOT_FOUND, "not_found", "The request cannot be processed");
	}

	/** Two requests with one grant key: the later save breaks the unique correlation id. */
	@ExceptionHandler(DataIntegrityViolationException.class)
	public ResponseEntity<Map<String, String>> boundGrantKey(DataIntegrityViolationException e) {
		log.warn("Registration back-channel refused: {} ({})",
				ClientAuthorizationProvisioningController.GRANT_KEY_BOUND, e.getClass().getSimpleName());
		return error(HttpStatus.CONFLICT, "invalid_request", ClientAuthorizationProvisioningController.GRANT_KEY_BOUND);
	}
}
