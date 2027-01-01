/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.web.delegate;

import org.greenbuttonalliance.espi.authserver.AuthserverLogs;
import org.greenbuttonalliance.espi.authserver.grant.GrantContext;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextSessionStore;
import org.greenbuttonalliance.espi.handoff.HandoffNonceService;
import org.greenbuttonalliance.espi.handoff.InvalidHandoffException;
import org.greenbuttonalliance.espi.authserver.service.ClientStatusService;
import org.greenbuttonalliance.espi.handoff.SignedHandoff;
import org.greenbuttonalliance.espi.handoff.SignedHandoffCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * Covers the three terminal paths through {@code /oauth2/authorize/continue}:
 *
 * <ol>
 *   <li><strong>Allow</strong> &mdash; valid return handoff with {@code consent="allow"}
 *       and a non-blank {@code approved_scope}. Should keep the delegation's grant context in the session
 *       under its correlation id (#305), sign no one in, save no consent, and 302 to
 *       {@code /oauth2/authorize} with the original TP params and the delegation's id.</li>
 *   <li><strong>Deny</strong> &mdash; valid return handoff with {@code consent="deny"}. Should
 *       301/302 to the third party's registered {@code redirect_uri} with
 *       {@code error=access_denied} per RFC 6749 &sect;4.1.2.1, including the TP's original
 *       {@code state}.</li>
 *   <li><strong>Invalid handoff</strong> &mdash; codec verification failure (expiry, signature,
 *       direction, or wrong nonce). Should render the uniform 400 error page with no information
 *       leak; downstream collaborators (nonce service, client repository) must not be touched.</li>
 * </ol>
 *
 * <p>Uses real codec + real {@link DelegationStateService} and {@link GrantContextSessionStore} for end-to-end
 * fidelity; nonce service, authorization service and registered-client repo are mocked.</p>
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
@DisplayName("AuthorizeContinueController")
class AuthorizeContinueControllerTest {

	private static final String SIGNING_KEY = "test-signing-key-must-be-at-least-32-chars-long";
	/** The DC's handoff principal: the RetailCustomer's UUID v5 id, lowercase (#368). */
	private static final String PRINCIPAL = "89b48a80-4453-5af4-beec-f80e151886f9";
	private static final String ESPI_SCOPE =
			"FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
	/** Each replay value is form-encoded (#305 review), so ';' and ':' and '/' are encoded too. */
	private static final String ESPI_SCOPE_IN_URL =
			"FB%3D4_5_15%3BIntervalDuration%3D3600%3BBlockDuration%3Dmonthly%3BHistoryLength%3D34128000";
	private static final String REPLAY_PREFIX =
			"/oauth2/authorize?response_type=code&client_id=tp-1&redirect_uri=https%3A%2F%2Ftp.example%2Fcb";

	@RegisterExtension
	final AuthserverLogs logs = new AuthserverLogs();

	@Mock
	private HandoffNonceService nonceService;
	@Mock
	private RegisteredClientRepository registeredClientRepository;
	@Mock
	private OAuth2AuthorizationService authorizationService;
	@Mock
	private ClientStatusService clientStatus;

	private static final String SECURITY_CONTEXT_KEY = HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

	private SignedHandoffCodec codec;
	private DelegationStateService delegationStateService;
	private GrantContextSessionStore grantContextSessionStore;
	private MockMvc mockMvc;
	private MockHttpSession session;

	@BeforeEach
	void setUp() {
		codec = new SignedHandoffCodec(SIGNING_KEY, new MockEnvironment());
		delegationStateService = new DelegationStateService();
		grantContextSessionStore = new GrantContextSessionStore();
		session = new MockHttpSession();

		AuthorizeContinueController controller = new AuthorizeContinueController(
				codec, nonceService, delegationStateService, registeredClientRepository,
				grantContextSessionStore, authorizationService, clientStatus);
		lenient().when(clientStatus.isActiveClientId(any())).thenReturn(true);

		// No custom view resolver: Spring's standalone setup handles "redirect:" directives natively
		// (via RedirectView), and view().name(...) assertions match against the controller's return
		// value before resolution — so the absence of a Thymeleaf engine doesn't matter.
		mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
	}

	@Nested
	@DisplayName("Allow path")
	class AllowPath {

		@Test
		@DisplayName("valid allow handoff: keeps the delegation's grant context and redirects to /oauth2/authorize")
		void allowRedirectsToAuthorizeWithTheDelegationsContext() throws Exception {
			String cid = "corr-allow-1";
			UUID usagePoint = UUID.randomUUID();
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			String token = codec.encode(allowReturn(cid, ESPI_SCOPE, List.of(usagePoint)));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session).param("handoff", token))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrl(REPLAY_PREFIX
							+ "&scope=" + ESPI_SCOPE_IN_URL
							+ "&state=tp-state-1&espi_delegation=" + cid));

			verify(nonceService).consume(any(), any());

			assertThat(grantContextSessionStore.peek(session, cid))
					.extracting(GrantContext::clientId, GrantContext::registeredClientId, GrantContext::principal,
							GrantContext::replay, GrantContext::retailCustomerId, GrantContext::approvedScope,
							GrantContext::selectedUsagePointIds)
					.containsExactly("tp-1", "client-internal-id-1", PRINCIPAL,
							new GrantContext.Replay("https://tp.example/cb", "tp-state-1", null, null),
							PRINCIPAL, ESPI_SCOPE, List.of(usagePoint));
			// #305: the customer is signed in only on the replay, never in the session.
			assertThat(session.getAttribute(SECURITY_CONTEXT_KEY)).isNull();

			// Delegation state is single-use
			assertThat(delegationStateService.consume(cid)).isNull();
			assertLoggedWithTheCorrelationIdAtDebugOnly("Continue: allow path, client_id=tp-1", cid);
		}

		@Test
		@DisplayName("#305: two delegations in one session each keep their own grant context")
		void twoDelegationsInOneSessionKeepTheirOwnContexts() throws Exception {
			String narrowed = "FB=4_5;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
			delegationStateService.save("corr-a", "tp-1", "https://tp.example/cb", "tp-a", ESPI_SCOPE);
			delegationStateService.save("corr-b", "tp-1", "https://tp.example/cb", "tp-b", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn("corr-a", ESPI_SCOPE, List.of()))))
					.andExpect(status().is3xxRedirection());
			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn("corr-b", narrowed, List.of()))))
					.andExpect(status().is3xxRedirection());

			assertThat(grantContextSessionStore.peek(session, "corr-a").approvedScope()).isEqualTo(ESPI_SCOPE);
			assertThat(grantContextSessionStore.peek(session, "corr-b").approvedScope()).isEqualTo(narrowed);
		}

		@Test
		@DisplayName("PKCE (#274): the Third Party's code_challenge and method are replayed to /oauth2/authorize")
		void allowReplaysTheThirdPartysProofKey() throws Exception {
			String cid = "corr-allow-pkce";
			String challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE, null,
					DelegationStateService.ProofKey.of(challenge, "S256"));
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of()))))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrl(REPLAY_PREFIX
							+ "&scope=" + ESPI_SCOPE_IN_URL
							+ "&state=tp-state-1&espi_delegation=" + cid
							+ "&code_challenge=" + challenge + "&code_challenge_method=S256"));

			// Only a request with this challenge is the delegation's replay (#305 review).
			assertThat(grantContextSessionStore.peek(session, cid).replay())
					.isEqualTo(new GrantContext.Replay("https://tp.example/cb", "tp-state-1", challenge, "S256"));
		}

		@Test
		@DisplayName("narrowed approved scope (#211): kept in the grant context and replayed as the effective scope")
		void narrowedApprovedScopeIsKeptAndReplayed() throws Exception {
			String cid = "corr-allow-narrow";
			String narrowed = "FB=4_5;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, narrowed, List.of()))))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrl(REPLAY_PREFIX
							+ "&scope=FB%3D4_5%3BIntervalDuration%3D3600%3BBlockDuration%3Dmonthly%3BHistoryLength%3D34128000"
							+ "&state=tp-state-1&espi_delegation=" + cid));

			assertThat(grantContextSessionStore.peek(session, cid).approvedScope()).isEqualTo(narrowed);
		}

		@Test
		@DisplayName("#335: a Third Party that left redirect_uri out gets a replay without it (RFC 6749 3.1.2.3, 4.1.3)")
		void omittedRedirectUriIsLeftOutOfTheReplay() throws Exception {
			String cid = "corr-allow-no-redirect";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE, null, null,
					false);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of()))))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrl("/oauth2/authorize?response_type=code&client_id=tp-1"
							+ "&scope=" + ESPI_SCOPE_IN_URL
							+ "&state=tp-state-1&espi_delegation=" + cid));

			// Only a request without redirect_uri is the delegation's replay.
			assertThat(grantContextSessionStore.peek(session, cid).replay())
					.isEqualTo(new GrantContext.Replay(null, "tp-state-1", null, null));
		}

		@Test
		@DisplayName("#305 review: a state and redirect_uri with '+', '/' and '=' are replayed form-encoded, never as spaces")
		void reservedCharactersAreFormEncodedInTheReplay() throws Exception {
			String cid = "corr-allow-plus";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb+x", "a+b/c==", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of()))))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrl("/oauth2/authorize?response_type=code&client_id=tp-1"
							+ "&redirect_uri=https%3A%2F%2Ftp.example%2Fcb%2Bx"
							+ "&scope=" + ESPI_SCOPE_IN_URL
							+ "&state=a%2Bb%2Fc%3D%3D&espi_delegation=" + cid));
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"FB=1_4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000", // adds FB 1
				"FB=4_5;IntervalDuration=900;BlockDuration=monthly;HistoryLength=34128000",       // changes a parameter
				"FB=4_5_15"})                                                               // drops parameters
		@DisplayName("approved scope that is not a narrowing of the request (#211): 400, nothing kept")
		void approvedScopeThatWidensTheRequestIs400(String approved) throws Exception {
			String cid = "corr-allow-widen";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, approved, List.of()))))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
			assertThat(session.getAttribute(SECURITY_CONTEXT_KEY)).isNull();
		}

		@Test
		@DisplayName("#415: the customer's term is kept on the grant context")
		void theTermIsKeptOnTheContext() throws Exception {
			String cid = "corr-term-1";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of(), PRINCIPAL, "no-end"))))
					.andExpect(status().is3xxRedirection());

			assertThat(grantContextSessionStore.peek(session, cid)).extracting(GrantContext::term).isEqualTo("no-end");
		}

		@Test
		@DisplayName("#415: a requested scope with PreferredAuthEndDate and MinAuthEndDate is approved as it is")
		void dateTermsInTheRequestedScopeStillNarrow() throws Exception {
			String cid = "corr-term-2";
			String withDates = ESPI_SCOPE + ";PreferredAuthEndDate=1830297600;MinAuthEndDate=1798761600";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", withDates);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, withDates, List.of()))))
					.andExpect(status().is3xxRedirection());

			assertThat(grantContextSessionStore.peek(session, cid)).extracting(GrantContext::approvedScope)
					.isEqualTo(withDates);
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000;MinAuthEndDate=1798761600",
				"FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000;PreferredAuthEndDate=1830297601;MinAuthEndDate=1798761600",
				"FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000;PreferredAuthEndDate=1830297600;MinAuthEndDate=1798761600;MinAuthEndDate=1"})
		@DisplayName("#415: an approved scope that drops, alters or adds a date term is the fixed 400, nothing kept")
		void changedDateTermsAre400(String approved) throws Exception {
			String cid = "corr-term-4";
			String requested = ESPI_SCOPE + ";PreferredAuthEndDate=1830297600;MinAuthEndDate=1798761600";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", requested);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, approved, List.of()))))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}

		@Test
		@DisplayName("#415: signed and zero-padded date terms the DC repeats as sent pass the narrowing check")
		void signedAndPaddedDateTermsRoundTrip() throws Exception {
			String cid = "corr-term-6";
			String dates = ";PreferredAuthEndDate=+0001830297600;MinAuthEndDate=01798761600";
			String requested = ESPI_SCOPE + dates;
			// What the DC's AuthorizeScreenService.computeApprovedScope returns when the customer narrows it.
			String approved = "FB=4_5;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000" + dates;
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", requested);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, approved, List.of()))))
					.andExpect(status().is3xxRedirection());

			assertThat(grantContextSessionStore.peek(session, cid)).extracting(GrantContext::approvedScope)
					.isEqualTo(approved);
		}

		@Test
		@DisplayName("#415: date terms in the request are compared case-insensitively on the key")
		void dateTermsCompareLoosely() throws Exception {
			String cid = "corr-term-5";
			String requested = ESPI_SCOPE + ";PreferredAuthEndDate=1830297600";
			String approved = ESPI_SCOPE + ";preferredauthenddate=1830297600";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", requested);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, approved, List.of()))))
					.andExpect(status().is3xxRedirection());
		}

		@Test
		@DisplayName("#415: a term that overflows is the fixed 400, nothing kept")
		void aTermThatCannotBecomeAnEndIs400() throws Exception {
			String term = "P999999999Y";
			String cid = "corr-term-3";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of(), PRINCIPAL, term))))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}

		@Test
		@DisplayName("#305 review: an allow for a delegation without redirect_uri is a 400, nothing kept")
		void allowWithoutRedirectUriIs400() throws Exception {
			String cid = "corr-allow-no-uri";
			delegationStateService.save(cid, "tp-1", null, "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of()))))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}

		@Test
		@DisplayName("registered client missing at /continue: 400, nothing kept")
		void clientGoneAtContinueIs400() throws Exception {
			String cid = "corr-allow-2";
			delegationStateService.save(cid, "tp-vanished", "https://tp.example/cb", "tp-state", "FB_1");
			when(registeredClientRepository.findByClientId("tp-vanished")).thenReturn(null);

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, "FB_1", List.of()))))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}

		@Test
		@DisplayName("a delegation from Spring's consent page (#299): its pending authorization is removed")
		void pendingConsentAuthorizationIsRemoved() throws Exception {
			String cid = "corr-allow-pending";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE, "pending-id");
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));
			OAuth2Authorization pending = OAuth2Authorization.withRegisteredClient(client(ESPI_SCOPE))
					.id("pending-id")
					.principalName(PRINCIPAL)
					.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
					.build();
			when(authorizationService.findById("pending-id")).thenReturn(pending);

			mockMvc.perform(get("/oauth2/authorize/continue")
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of()))))
					.andExpect(status().is3xxRedirection());

			verify(authorizationService).remove(pending);
		}

		@Test
		@DisplayName("a delegation not from the consent page touches no authorization")
		void noPendingAuthorizationNoRemoval() throws Exception {
			String cid = "corr-allow-no-pending";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));

			mockMvc.perform(get("/oauth2/authorize/continue")
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of()))))
					.andExpect(status().is3xxRedirection());

			verifyNoInteractions(authorizationService);
		}
	}

	@Nested
	@DisplayName("Deny path")
	class DenyPath {

		@Test
		@DisplayName("valid deny handoff: 302 to TP redirect_uri with error=access_denied + state, nothing kept")
		void denyRedirectsToTpWithAccessDenied() throws Exception {
			String cid = "corr-deny-1";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			String token = codec.encode(denyReturn(cid));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session).param("handoff", token))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrlPattern(
							"https://tp.example/cb?error=access_denied&error_description=*&state=tp-state-1"));

			verify(nonceService).consume(any(), any());
			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}

		@Test
		@DisplayName("#335: a deny for a Third Party that left redirect_uri out goes to its sole registered one")
		void denyWithOmittedRedirectUriGoesToTheRegisteredOne() throws Exception {
			String cid = "corr-deny-no-redirect";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE, null, null,
					false);

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(denyReturn(cid))))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrlPattern(
							"https://tp.example/cb?error=access_denied&error_description=*&state=tp-state-1"));
		}

		@ParameterizedTest(name = "state ''{0}'' -> {1}")
		@org.junit.jupiter.params.provider.CsvSource({"a+b/c==, a%2Bb%2Fc%3D%3D", "'{x}', %7Bx%7D", "a b, a%20b"})
		@DisplayName("#305 review: deny sends the TP's state strictly encoded: '+' is never read back as a space, '{' is no template")
		void denyEncodesTheStateStrictly(String tpState, String encoded) throws Exception {
			String cid = "corr-deny-encoded";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", tpState, ESPI_SCOPE);

			mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", codec.encode(denyReturn(cid))))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrl("https://tp.example/cb?error=access_denied"
							+ "&error_description=The%20customer%20did%20not%20authorize%20the%20request.&state=" + encoded));
		}

		@Test
		@DisplayName("deny with no tpState: redirects without state param")
		void denyWithoutStateOmitsStateParam() throws Exception {
			String cid = "corr-deny-2";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", null, ESPI_SCOPE);
			String token = codec.encode(denyReturn(cid));

			mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", token))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrl(
							"https://tp.example/cb?error=access_denied&error_description=The%20customer%20did%20not%20authorize%20the%20request."));
		}

		@Test
		@DisplayName("deny with no registered redirect_uri: 400 (cannot deliver access_denied)")
		void denyWithoutRedirectUriIs400() throws Exception {
			String cid = "corr-deny-3";
			delegationStateService.save(cid, "tp-no-uri", null, "tp-state", ESPI_SCOPE);
			String token = codec.encode(denyReturn(cid));

			mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", token))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));
		}

		@Test
		@DisplayName("allow with blank approved_scope falls through to deny semantics")
		void allowWithBlankApprovedScopeIsDeny() throws Exception {
			String cid = "corr-deny-4";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			String token = codec.encode(allowReturn(cid, "", List.of()));

			mockMvc.perform(get("/oauth2/authorize/continue").session(session).param("handoff", token))
					.andExpect(status().is3xxRedirection())
					.andExpect(redirectedUrlPattern(
							"https://tp.example/cb?error=access_denied&error_description=*&state=tp-state-1"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}
	}

	@Nested
	@DisplayName("Client no longer active (#345 review)")
	class InactiveClient {

		@Test
		@DisplayName("deny for a client suspended during the delegation: 400, no access_denied redirect to it")
		void denyForInactiveClientIs400() throws Exception {
			String cid = "corr-inactive-deny";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state", ESPI_SCOPE);
			when(clientStatus.isActiveClientId("tp-1")).thenReturn(false);

			mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", codec.encode(denyReturn(cid))))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));
		}

		@Test
		@DisplayName("allow for a client suspended during the delegation: 400, no replay and no grant context kept")
		void allowForInactiveClientIs400() throws Exception {
			String cid = "corr-inactive-allow";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state", ESPI_SCOPE);
			when(clientStatus.isActiveClientId("tp-1")).thenReturn(false);

			mockMvc.perform(get("/oauth2/authorize/continue").session(session)
							.param("handoff", codec.encode(allowReturn(cid, ESPI_SCOPE, List.of()))))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}
	}

	@Nested
	@DisplayName("Invalid handoff path")
	class InvalidPath {

		@Test
		@DisplayName("malformed token: 400 error/400 view, nothing else touched")
		void malformedTokenIs400() throws Exception {
			mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", "not.a.valid.token"))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			verifyNoInteractions(nonceService, registeredClientRepository);
		}

		@Test
		@DisplayName("expired token: 400")
		void expiredTokenIs400() throws Exception {
			// Manually craft an expired payload
			Instant past = Instant.now().minusSeconds(3600);
			SignedHandoff.Return expired = SignedHandoff.Return.of(
					"corr-expired", past.minusSeconds(600), past, "nonce-x",
					"42", List.of(),
					SignedHandoff.Return.CONSENT_ALLOW, "FB_1", "P1Y");
			String token = codec.encode(expired);

			mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", token))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			verifyNoInteractions(nonceService, registeredClientRepository);
		}

		@Test
		@DisplayName("nonce replay: nonceService throws InvalidHandoffException → 400")
		void nonceReplayIs400() throws Exception {
			String cid = "corr-replay";
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state", "FB_1");
			String token = codec.encode(allowReturn(cid, "FB_1", List.of()));

			org.mockito.Mockito.doThrow(new InvalidHandoffException("nonce replay"))
					.when(nonceService).consume(any(), any());

			mockMvc.perform(get("/oauth2/authorize/continue").session(session).param("handoff", token))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
			verifyNoInteractions(registeredClientRepository);
		}

		@Test
		@DisplayName("missing delegation state: 400")
		void missingStateIs400() throws Exception {
			// Don't save any state — codec decode succeeds, but state lookup fails
			String token = codec.encode(allowReturn("corr-unknown", "FB_1", List.of()));

			mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", token))
					.andExpect(status().isBadRequest())
					.andExpect(view().name("error/400"));

			assertLoggedWithTheCorrelationIdAtDebugOnly("no delegation state", "corr-unknown");
		}

		@Test
		@DisplayName("missing handoff param: 400")
		void missingHandoffParamIs400() throws Exception {
			mockMvc.perform(get("/oauth2/authorize/continue"))
					.andExpect(status().isBadRequest());
		}

		@Test
		@DisplayName("a non-UUID principal (the pre-#368 numeric form): 400, and neither the response nor the log names it")
		void aNonUuidPrincipalIsRejectedWithoutEchoingIt(CapturedOutput output) throws Exception {
			// A distinctive 48-bit number, so an incidental "42" in a timestamp cannot pass or fail the check.
			String numeric = "169482659385044";
			assertPrincipalRejected("corr-numeric", numeric, output);
		}

		@Test
		@DisplayName("an uppercase UUID principal is not the DC's canonical form: 400")
		void anUppercaseUuidPrincipalIsRejected(CapturedOutput output) throws Exception {
			assertPrincipalRejected("corr-upper", PRINCIPAL.toUpperCase(java.util.Locale.ROOT), output);
		}

		private void assertPrincipalRejected(String cid, String principal, CapturedOutput output) throws Exception {
			delegationStateService.save(cid, "tp-1", "https://tp.example/cb", "tp-state-1", ESPI_SCOPE);
			when(registeredClientRepository.findByClientId("tp-1")).thenReturn(client(ESPI_SCOPE));
			String token = codec.encode(allowReturn(cid, ESPI_SCOPE, List.of(), principal));

			String body = mockMvc.perform(get("/oauth2/authorize/continue").session(session).param("handoff", token))
					.andExpect(status().isBadRequest())
					.andReturn().getResponse().getContentAsString();

			assertThat(body).doesNotContain(principal);
			assertThat(output.getAll()).doesNotContain(principal);
			assertThat(grantContextSessionStore.peek(session, cid)).isNull();
		}
	}

	// --- Helpers ---

	/** #438: {@code text} is logged above DEBUG without the grant's correlation id, which a DEBUG line gives. */
	private void assertLoggedWithTheCorrelationIdAtDebugOnly(String text, String correlationId) {
		assertThat(logs.aboveDebug()).anyMatch(line -> line.contains(text))
				.noneMatch(line -> line.contains(correlationId));
		assertThat(logs.debug()).anyMatch(line -> line.contains(correlationId));
	}

	private static RegisteredClient client(String... scopes) {
		RegisteredClient.Builder builder = RegisteredClient.withId("client-internal-id-1")
				.clientId("tp-1")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://tp.example/cb");
		for (String scope : scopes) {
			builder.scope(scope);
		}
		return builder.build();
	}

	private static SignedHandoff.Return allowReturn(String cid, String approvedScope, List<UUID> usagePoints) {
		return allowReturn(cid, approvedScope, usagePoints, PRINCIPAL);
	}

	private static SignedHandoff.Return allowReturn(String cid, String approvedScope, List<UUID> usagePoints,
													String principal) {
		return allowReturn(cid, approvedScope, usagePoints, principal, "P1Y");
	}

	private static SignedHandoff.Return allowReturn(String cid, String approvedScope, List<UUID> usagePoints,
													String principal, String term) {
		Instant now = Instant.now();
		return SignedHandoff.Return.of(
				cid, now, now.plusSeconds(120),
				UUID.randomUUID().toString().replace("-", ""),
				principal,
				usagePoints,
				SignedHandoff.Return.CONSENT_ALLOW,
				approvedScope,
				term);
	}

	private static SignedHandoff.Return denyReturn(String cid) {
		Instant now = Instant.now();
		return SignedHandoff.Return.of(
				cid, now, now.plusSeconds(120),
				UUID.randomUUID().toString().replace("-", ""),
				PRINCIPAL,
				List.of(),
				SignedHandoff.Return.CONSENT_DENY,
				null,
				null);
	}
}
