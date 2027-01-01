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

package org.greenbuttonalliance.espi.authserver.backchannel;

import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.handoff.ConfiguredSecretGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.function.Supplier;
import tools.jackson.databind.json.JsonMapper;

/**
 * AS&rarr;DC back-channel client. Calls {@code POST /internal/backchannel/v1/subscriptions} on the
 * Data Custodian with the grant context the AS gathered from the customer's Authorization Screen
 * choices; receives the canonical resource URIs the AS surfaces in the OAuth2 token response. For a
 * Third Party client access token ({@code client_credentials}, #202) it calls
 * {@code POST /internal/backchannel/v1/client-authorizations} instead ({@link #provisionClient}). A Third Party's
 * registration is recorded with {@code POST /internal/backchannel/v1/application-information}
 * ({@link #registerApplication}, #251), and its later registration access tokens with
 * {@code POST /internal/backchannel/v1/registration-tokens} ({@link #replaceRegistrationToken}). Each refresh of a
 * customer grant posts the new access token's expiry to
 * {@code POST /internal/backchannel/v1/authorizations/token-refreshed} ({@link #tokenRefreshed}, #415), and once the
 * AS has saved a customer grant's first token it posts {@code POST /internal/backchannel/v1/authorizations/token-issued}
 * ({@link #tokenIssued}, #415) so the DC makes the grant, provisioned PENDING, ACTIVE.
 *
 * <h2>Transport</h2>
 * <ul>
 *   <li>Spring {@link RestClient} (synchronous, blocking) &mdash; the back-channel call sits on the
 *       TP's token-exchange wait path, no reactive composition needed.</li>
 *   <li>HTTP Basic auth with the credential pair the DC's
 *       {@code BackchannelSecurityConfiguration} expects ({@code espi.backchannel.client-id} /
 *       {@code espi.backchannel.client-secret} must match on both sides).</li>
 *   <li>5s connect timeout, 10s read timeout. Anything slower than that means DC is unhealthy and
 *       failing the token-exchange is the correct response &mdash; better than a long-hanging TP.</li>
 *   <li>No retry here. The token endpoint is itself a TP retry point; adding an inner retry doubles the
 *       worst-case latency for marginal reliability gain. ({@code revoked} is retried by the AS's outbox, #429.)</li>
 * </ul>
 *
 * <h2>Error contract</h2>
 * Any failure &mdash; network, timeout, 4xx, 5xx, parse &mdash; surfaces as
 * {@link DataCustodianBackchannelException}. The caller at token-mint translates this into an
 * OAuth2 {@code server_error} so the TP receives a standard error and no token is issued.
 */
@Slf4j
@Service
public class DataCustodianBackchannelClient {

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);
	private static final String SUBSCRIPTIONS_PATH = "/internal/backchannel/v1/subscriptions";
	private static final String CLIENT_AUTHORIZATIONS_PATH = "/internal/backchannel/v1/client-authorizations";
	private static final String APPLICATION_INFORMATION_PATH = "/internal/backchannel/v1/application-information";
	private static final String REGISTRATION_TOKENS_PATH = "/internal/backchannel/v1/registration-tokens";
	private static final String TOKEN_REFRESHED_PATH = "/internal/backchannel/v1/authorizations/token-refreshed";
	private static final String TOKEN_ISSUED_PATH = "/internal/backchannel/v1/authorizations/token-issued";

	private static final String REVOKED_PATH = "/internal/backchannel/v1/authorizations/revoked";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final RestClient restClient;

	/**
	 * The secret has no default (GHSA-4h4v-hh24-64hj): outside the dev profiles it must be set, at least 32
	 * characters, and not a value published in this repository ({@link ConfiguredSecretGuard}).
	 */
	@Autowired
	public DataCustodianBackchannelClient(
			@Value("${espi.backchannel.endpoint:http://localhost:8081/DataCustodian}") String endpoint,
			@Value("${espi.backchannel.client-id:as-backchannel}") String clientId,
			@Value("${espi.backchannel.client-secret:}") String clientSecret,
			Environment environment) {
		this(buildDefaultRestClient(endpoint, clientId, guarded(clientSecret, environment)));
	}

	private static String guarded(String clientSecret, Environment environment) {
		ConfiguredSecretGuard.require("espi.backchannel.client-secret", "ESPI_BACKCHANNEL_CLIENT_SECRET",
				clientSecret, ConfiguredSecretGuard.PUBLISHED_BACKCHANNEL_SECRETS, environment.getActiveProfiles());
		return clientSecret;
	}

	/** Package-private constructor for tests that need to inject a stubbed RestClient. */
	DataCustodianBackchannelClient(RestClient restClient) {
		this.restClient = restClient;
	}

	/**
	 * Call DC's back-channel and return the canonical URIs for the persisted Authorization +
	 * Subscriptions. Synchronous; blocks the caller until DC responds or the timeout fires.
	 *
	 * @throws DataCustodianBackchannelException on any transport or server failure
	 */
	public BackchannelResponse provision(BackchannelRequest request) {
		BackchannelResponse response = post(SUBSCRIPTIONS_PATH, request, BackchannelResponse.class);
		// No URIs and no grant key at INFO: the authorization id is enough to find the record at the DC.
		log.info("DC back-channel ok: client={}, authorization_id={}", request.clientId(), response.authorizationId());
		return response;
	}

	/**
	 * Record a Third Party client access token at the DC (#202): its Authorization and Bulk Subscription(s).
	 * Same authentication, timeouts and error mapping as {@link #provision}. A 400 for a missing or invalid field
	 * carries Spring Boot's default error body, not the {@code invalid_request} shape, so the body is never parsed.
	 *
	 * @throws DataCustodianBackchannelException on any transport or server failure, any non-2xx status
	 *                                           (400, 409 for a grant key already bound, 500), or an empty body
	 */
	public ClientAuthorizationBackchannelResponse provisionClient(ClientAuthorizationBackchannelRequest request) {
		ClientAuthorizationBackchannelResponse response =
				post(CLIENT_AUTHORIZATIONS_PATH, request, ClientAuthorizationBackchannelResponse.class);
		// No URIs and no grant key at INFO: the authorization id is enough to find the record at the DC.
		log.info("DC back-channel client authorization ok: client={}, scope={}, authorization_id={}",
				request.clientId(), request.scope(), response.authorizationId());
		return response;
	}

	/**
	 * Record a Third Party the AS has just registered at the DC (#251): its ApplicationInformation and, when the
	 * request carries a registration access token, that token's Authorization. Same authentication, timeouts and error
	 * mapping as {@link #provision}.
	 *
	 * @throws DataCustodianBackchannelException on any transport or server failure, any error status (a {@code 409} for
	 *                                           a client id already recorded included), or an answer without the
	 *                                           ApplicationInformation URI
	 */
	public ApplicationInformationBackchannelResponse registerApplication(
			ApplicationInformationBackchannelRequest request) {
		ApplicationInformationBackchannelResponse response =
				post(APPLICATION_INFORMATION_PATH, request, ApplicationInformationBackchannelResponse.class);
		if (!StringUtils.hasText(response.applicationInformationUri())) {
			throw new DataCustodianBackchannelException("DC back-channel returned no application_information_uri");
		}
		log.info("DC back-channel application-information ok: client={}", request.clientId());
		return response;
	}

	/**
	 * Record a registered client's new registration access token at the DC (#251), which revokes the former one's
	 * Authorization. Same authentication, timeouts and error mapping as {@link #provision}.
	 *
	 * @throws DataCustodianBackchannelException on any transport or server failure, any error status (a {@code 404} for
	 *                                           a client the DC does not know included), or an answer without both URIs
	 */
	public ApplicationInformationBackchannelResponse replaceRegistrationToken(
			RegistrationTokenBackchannelRequest request) {
		ApplicationInformationBackchannelResponse response =
				post(REGISTRATION_TOKENS_PATH, request, ApplicationInformationBackchannelResponse.class);
		if (!StringUtils.hasText(response.applicationInformationUri())
				|| !StringUtils.hasText(response.authorizationUri())) {
			throw new DataCustodianBackchannelException(
					"DC back-channel returned no application_information_uri or no authorization_uri");
		}
		log.info("DC back-channel registration-tokens ok: client={}", request.clientId());
		return response;
	}

	/**
	 * Record at the DC the expiry of the access token a refresh of a customer grant just minted (#415). Same
	 * authentication, timeouts and error mapping as {@link #provision}; the DC answers {@code 204 No Content}.
	 *
	 * @throws DataCustodianBackchannelException with {@link DataCustodianBackchannelException#isGrantEnded()}
	 *                                           {@code true} on a {@code 404} (the DC no longer has the grant), and
	 *                                           {@code false} on any other failure: transport, any other error
	 *                                           status, or a success status other than {@code 204}
	 */
	public void tokenRefreshed(TokenRefreshedBackchannelRequest request) {
		postExpectingNoContent(TOKEN_REFRESHED_PATH, request, "token-refreshed");
		// No correlation id and no expiry above DEBUG.
		log.debug("DC back-channel token-refreshed ok: correlation_id={}", request.correlationId());
	}

	/**
	 * Tell the DC that the AS has saved the first token of a customer grant, so the grant it provisioned PENDING
	 * becomes ACTIVE (#415). Same authentication, timeouts and error mapping as {@link #tokenRefreshed}; the DC
	 * answers {@code 204 No Content}.
	 *
	 * @throws DataCustodianBackchannelException with {@link DataCustodianBackchannelException#isGrantEnded()}
	 *                                           {@code true} on a {@code 404} (the DC has no such grant to activate:
	 *                                           revoked meanwhile, or unknown), and {@code false} on any other failure
	 */
	public void tokenIssued(TokenIssuedBackchannelRequest request) {
		postExpectingNoContent(TOKEN_ISSUED_PATH, request, "token-issued");
		log.debug("DC back-channel token-issued ok: correlation_id={}", request.correlationId());
	}

	/**
	 * Tell the DC that the AS ended a customer grant, so the DC ends its Authorization (#429). Same authentication,
	 * timeouts and error mapping as {@link #tokenRefreshed}; the DC answers {@code 204 No Content}.
	 *
	 * @throws DataCustodianBackchannelException with {@link DataCustodianBackchannelException#isGrantEnded()}
	 *                                           {@code true} only on the DC's own {@code 404} (it has no such grant)
	 */
	public void revoked(GrantRevokedBackchannelRequest request) {
		postExpectingNoContent(REVOKED_PATH, request, "revoked");
		log.debug("DC back-channel revoked ok: correlation_id={}", request.correlationId());
	}

	private void postExpectingNoContent(String path, Object request, String name) {
		HttpStatusCode status = call(() -> retrieve(path, request, true).toBodilessEntity().getStatusCode());
		if (status.value() != HttpStatus.NO_CONTENT.value()) {
			throw new DataCustodianBackchannelException(
					"DC back-channel " + name + " answered " + status.value() + ", expected 204", false, status.value());
		}
	}

	private <T> T post(String path, Object request, Class<T> responseType) {
		T response = call(() -> retrieve(path, request, false).body(responseType));
		if (response == null) {
			throw new DataCustodianBackchannelException(
					"DC back-channel returned empty response body");
		}
		return response;
	}

	/**
	 * POSTs {@code request} as JSON; an error status becomes a {@link DataCustodianBackchannelException}, marked
	 * grant-ended for a {@code 404} only when {@code notFoundMeansGrantEnded}.
	 */
	private RestClient.ResponseSpec retrieve(String path, Object request, boolean notFoundMeansGrantEnded) {
		return restClient.post()
				.uri(path)
				.contentType(MediaType.APPLICATION_JSON)
				.body(request)
				.retrieve()
				.onStatus(HttpStatusCode::isError, (req, resp) -> {
					int code = resp.getStatusCode().value();
					HttpStatus status = HttpStatus.resolve(code);
					String statusLabel = (status != null) ? status.toString() : String.valueOf(code);
					String body = readBodySafely(resp);
					// #429: only the DC's own fixed 404 body ends the grant; a bare 404 (proxy, wrong path) does not.
					// #436: the body never goes into the message, which callers log.
					throw new DataCustodianBackchannelException(
							"DC back-channel " + statusLabel,
							notFoundMeansGrantEnded && code == HttpStatus.NOT_FOUND.value() && isDcNotFoundBody(body),
							code);
				});
	}

	/** Whether a 404 body is JSON with {@code "error": "not_found"}, the DC's own answer; any parse failure is no. */
	private static boolean isDcNotFoundBody(String body) {
		try {
			return "not_found".equals(JSON.readTree(body).path("error").asString(null));
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** Runs a back-channel exchange, turning every transport or client failure into the one exception type. */
	private static <T> T call(Supplier<T> exchange) {
		try {
			return exchange.get();
		} catch (ResourceAccessException e) {
			throw new DataCustodianBackchannelException("DC back-channel transport failure: " + e.getMessage(), e);
		} catch (DataCustodianBackchannelException e) {
			throw e;
		} catch (RestClientException e) {
			// #436: what is left is an answer that cannot be parsed, and the parser's message quotes it. So only the
			// exception's class is kept, and not the cause, whose stack trace would bring the message back.
			throw new DataCustodianBackchannelException("DC back-channel answer could not be read ("
					+ NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName() + ")");
		}
	}

	private static String readBodySafely(org.springframework.http.client.ClientHttpResponse resp) {
		try {
			byte[] bytes = resp.getBody().readAllBytes();
			return new String(bytes, StandardCharsets.UTF_8);
		} catch (Exception e) {
			return "<unable to read body: " + e.getMessage() + ">";
		}
	}

	private static RestClient buildDefaultRestClient(String endpoint, String clientId, String clientSecret) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout((int) CONNECT_TIMEOUT.toMillis());
		factory.setReadTimeout((int) READ_TIMEOUT.toMillis());

		return basicAuthenticated(RestClient.builder().baseUrl(endpoint).requestFactory(factory),
				clientId, clientSecret).build();
	}

	/** The Basic credentials and Accept header every back-channel call sends (package-private for tests). */
	static RestClient.Builder basicAuthenticated(RestClient.Builder builder, String clientId, String clientSecret) {
		String basicAuth = "Basic " + Base64.getEncoder()
				.encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
		return builder
				.defaultHeader(HttpHeaders.AUTHORIZATION, basicAuth)
				.defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
	}
}
