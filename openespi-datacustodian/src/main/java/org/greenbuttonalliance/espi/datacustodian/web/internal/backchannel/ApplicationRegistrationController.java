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
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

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
 * <p>Every refusal is fixed text, never a request value (#384).</p>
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

	/** A request that fails validation or cannot be read; the exception's text can hold a secret, so only its type is logged. */
	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			HttpMediaTypeNotSupportedException.class, HttpMediaTypeNotAcceptableException.class})
	public ResponseEntity<Map<String, String>> malformed(Exception e) {
		log.debug("Registration back-channel refused: malformed request ({})", e.getClass().getSimpleName());
		return error(HttpStatus.BAD_REQUEST, "invalid_request", "The request is not valid");
	}

	/** The service's messages are fixed text that never echoes the request, so they are safe to log and return. */
	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<Map<String, String>> refused(IllegalArgumentException e) {
		log.warn("Registration back-channel refused: {}", e.getMessage());
		return error(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage());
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

	/**
	 * Any other database failure, a connection that cannot be opened included. Answered here rather than by Spring
	 * Boot's {@code /error}, which would put the exception's text in the body
	 * ({@code spring.web.error.include-message: always}).
	 */
	@ExceptionHandler({DataAccessException.class, TransactionException.class})
	public ResponseEntity<Map<String, String>> databaseFailure(Exception e) {
		log.error("Registration back-channel failed: database error ({})", e.getClass().getSimpleName());
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "server_error", "the registration could not be recorded");
	}

	private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String description) {
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("error", code, "error_description", description));
	}
}
