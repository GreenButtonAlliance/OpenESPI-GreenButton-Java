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

import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.common.service.ProvisioningRefusedException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;

import java.util.Map;
import java.util.stream.Stream;

/**
 * The error answers every back-channel controller shares (#384, #443, #457). A failure answered here never reaches
 * Spring Boot's {@code /error}, which puts the exception's message in the body
 * ({@code spring.web.error.include-message: always}), nor Spring MVC's own resolver, which logs the rejected values of
 * an invalid request at {@code WARN}.
 *
 * <p>An exception's message can quote the request (a grant key, a token) or a stored row, so only a
 * {@link ProvisioningRefusedException}'s fixed text is logged or returned; for any other failure the log names the
 * exception's class. A controller's own {@code @ExceptionHandler} comes first, for an answer only it gives.</p>
 */
@Slf4j
@RestControllerAdvice(basePackageClasses = BackchannelErrorAdvice.class)
public class BackchannelErrorAdvice {

	private static final String OWN_PACKAGES = "org.greenbuttonalliance.";

	/** A request that fails validation or cannot be read. The answer does not say which field. */
	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			HttpMediaTypeNotSupportedException.class, HttpMediaTypeNotAcceptableException.class})
	public ResponseEntity<Map<String, String>> malformed(Exception e, HandlerMethod endpoint) {
		log.debug("Back-channel {} refused: malformed request ({})", name(endpoint), e.getClass().getSimpleName());
		return notValid();
	}

	/** A refusal the service knows. */
	@ExceptionHandler
	public ResponseEntity<Map<String, String>> refused(ProvisioningRefusedException e, HandlerMethod endpoint) {
		log.warn("Back-channel {} refused: {}", name(endpoint), e.getMessage());
		return error(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage());
	}

	/** Thrown by something else below the controller. The log says where, which is what the message would be read for. */
	@ExceptionHandler
	public ResponseEntity<Map<String, String>> unexpected(IllegalArgumentException e, HandlerMethod endpoint) {
		log.warn("Back-channel {} refused: unexpected {} at {}", name(endpoint), e.getClass().getSimpleName(), origin(e));
		return notValid();
	}

	/** A database failure, a connection that cannot be opened included. */
	@ExceptionHandler({DataAccessException.class, TransactionException.class})
	public ResponseEntity<Map<String, String>> databaseFailure(Exception e, HandlerMethod endpoint) {
		log.error("Back-channel {} failed: database error ({})", name(endpoint), e.getClass().getSimpleName());
		return notRecorded();
	}

	/** Anything else, so that no failure of an endpoint is left to {@code /error}. */
	@ExceptionHandler
	public ResponseEntity<Map<String, String>> otherFailure(Exception e, HandlerMethod endpoint) {
		log.error("Back-channel {} failed: {} at {}", name(endpoint), e.getClass().getSimpleName(), origin(e));
		return notRecorded();
	}

	private static ResponseEntity<Map<String, String>> notValid() {
		return error(HttpStatus.BAD_REQUEST, "invalid_request", "The request is not valid");
	}

	private static ResponseEntity<Map<String, String>> notRecorded() {
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "server_error", "The request could not be recorded");
	}

	static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String description) {
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("error", code, "error_description", description));
	}

	/** Such as {@code TokenRefreshedController.revoked}: from our code, never the request's path. */
	private static String name(HandlerMethod endpoint) {
		return endpoint.getBeanType().getSimpleName() + "." + endpoint.getMethod().getName();
	}

	/** The topmost line of our own code in the stack trace. */
	private static String origin(Exception e) {
		return Stream.of(e.getStackTrace())
				.filter(frame -> frame.getClassName().startsWith(OWN_PACKAGES))
				.findFirst().map(StackTraceElement::toString).orElse("an unknown place");
	}
}
