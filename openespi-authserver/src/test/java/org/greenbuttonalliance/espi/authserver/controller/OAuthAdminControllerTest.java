/*
 *
 *    Copyright (c) 2018-2026 Green Button Alliance, Inc.
 *
 *    Portions (c) 2013-2018 EnergyOS.org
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

package org.greenbuttonalliance.espi.authserver.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.greenbuttonalliance.espi.authserver.repository.AuditLogDao;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Unit tests for {@link OAuthAdminController}: revoking one access token. Its client endpoints moved to
 * {@code OAuth2ClientManagementController} (#344), tested in {@code OAuth2ClientManagementControllerTest}.
 *
 * <p>These tests use {@code MockMvcBuilders.standaloneSetup}, which installs NO Spring Security filter chain and no
 * method-security proxy, so access control cannot be asserted here. Authorization of the admin APIs is covered
 * against the real security configuration by {@code integration.AdminEndpointAuthorizationIntegrationTest} and
 * {@code integration.AdminBearerTokenIntegrationTest} (#129).</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("OAuthAdminController Tests")
class OAuthAdminControllerTest {

    @Mock
    private OAuth2AuthorizationService authorizationService;

    @Mock
    private RegisteredClientRepository registeredClientRepository;

    @Mock
    private AuditLogDao auditLog;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                new OAuthAdminController(authorizationService, registeredClientRepository, auditLog)).build();
    }

    /** #360: the token in a form body, as RFC 7009 sends it. */
    private static MockHttpServletRequestBuilder revoke(String token) {
        return post("/admin/oauth2/tokens/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("token=" + token);
    }

    @Test
    @DisplayName("Should revoke token successfully, without echoing the token, audited under the administrator")
    void shouldRevokeTokenSuccessfully() throws Exception {
        OAuth2Authorization authorization = mock(OAuth2Authorization.class);
        when(authorization.getRegisteredClientId()).thenReturn("id-tp");
        when(authorizationService.findByToken("test-token", OAuth2TokenType.ACCESS_TOKEN))
                .thenReturn(authorization);
        when(registeredClientRepository.findById("id-tp")).thenReturn(RegisteredClient.withId("id-tp")
                .clientId("tp").clientSecret("{noop}secret")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).build());

        mockMvc.perform(revoke("test-token").principal(() -> "admin-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("revoked"))
                .andExpect(jsonPath("$.message").value("Token successfully revoked"))
                // #344: an access token is never rendered
                .andExpect(content().string(not(containsString("test-token"))));

        // #344 review: the client is read before the authorization is removed; audited with the client's client_id
        // and the administrator, and the token is not recorded
        InOrder order = inOrder(registeredClientRepository, authorizationService, auditLog);
        order.verify(registeredClientRepository).findById("id-tp");
        order.verify(authorizationService).remove(authorization);
        order.verify(auditLog).record("token_revoked", "tp", "admin-1", true, Map.of("authorizations_deleted", 1));
    }

    @Test
    @DisplayName("#344 review: a client deleted meanwhile is audited as unknown, with its internal id kept apart")
    void revocationOfADeletedClientsTokenIsAuditedAsUnknown() throws Exception {
        OAuth2Authorization authorization = mock(OAuth2Authorization.class);
        when(authorization.getRegisteredClientId()).thenReturn("id-tp");
        when(authorizationService.findByToken("test-token", OAuth2TokenType.ACCESS_TOKEN)).thenReturn(authorization);

        mockMvc.perform(revoke("test-token").principal(() -> "admin-1")).andExpect(status().isOk());

        verify(authorizationService).remove(authorization);
        verify(auditLog).record("token_revoked", OAuthAdminController.UNKNOWN_CLIENT, "admin-1", true,
                Map.of("registered_client_id", "id-tp", "authorizations_deleted", 1));
    }

    @Test
    @DisplayName("#344 review: when the client cannot be read, nothing is revoked, and the failure is audited")
    void aFailedClientReadRevokesNothing() throws Exception {
        OAuth2Authorization authorization = mock(OAuth2Authorization.class);
        when(authorization.getRegisteredClientId()).thenReturn("id-tp");
        when(authorizationService.findByToken("test-token", OAuth2TokenType.ACCESS_TOKEN)).thenReturn(authorization);
        when(registeredClientRepository.findById("id-tp")).thenThrow(new RuntimeException("Database error"));

        mockMvc.perform(revoke("test-token").principal(() -> "admin-1"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Failed to revoke token"));

        verify(authorizationService, never()).remove(any());
        verify(auditLog).record("token_revoked", OAuthAdminController.UNKNOWN_CLIENT, "admin-1", false,
                Map.of("outcome", "error"));
    }

    @Test
    @DisplayName("Should return 404 when token not found for revocation, and audit the failed attempt")
    void shouldReturn404WhenTokenNotFoundForRevocation() throws Exception {
        when(authorizationService.findByToken("non-existent", OAuth2TokenType.ACCESS_TOKEN))
                .thenReturn(null);

        mockMvc.perform(revoke("non-existent").principal(() -> "admin-1"))
                .andExpect(status().isNotFound());

        verify(authorizationService, never()).remove(any());
        // #344 review: a run of guessed tokens leaves a trace; the token is not recorded
        verify(auditLog).record("token_revoked", OAuthAdminController.UNKNOWN_CLIENT, "admin-1", false,
                Map.of("outcome", "not_found"));
    }

    @Test
    @DisplayName("Should handle token revocation errors gracefully, and audit the failure")
    void shouldHandleTokenRevocationErrorsGracefully() throws Exception {
        when(authorizationService.findByToken("error-token", OAuth2TokenType.ACCESS_TOKEN))
                .thenThrow(new RuntimeException("Database error"));

        mockMvc.perform(revoke("error-token"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value("error"))
                // #344 review: the exception's text is not returned
                .andExpect(jsonPath("$.message").value("Failed to revoke token"));

        verify(auditLog).record("token_revoked", OAuthAdminController.UNKNOWN_CLIENT, null, false,
                Map.of("outcome", "error"));
    }

    @Test
    @DisplayName("#360: the token is taken only from the form body; one in the URL is refused and never looked up")
    void tokenInTheUrlIsRefused() throws Exception {
        mockMvc.perform(post("/admin/oauth2/tokens/revoke").queryParam("token", "url-token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Send the token in the form body, not in the URL"));
        mockMvc.perform(delete("/admin/oauth2/tokens/url-token"))
                .andExpect(status().is4xxClientError());
        // #344 review: an empty body gets the documented error, not Spring's default 400
        mockMvc.perform(post("/admin/oauth2/tokens/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.message").value("token is required"));
        mockMvc.perform(revoke(" "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("token is required"));

        verify(authorizationService, never()).findByToken(any(), any());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/admin/oauth2/tokens", "/admin/oauth2/authorizations"})
    @DisplayName("#344 (D1): the lists that answered with hard-coded sample data are gone")
    void sampleDataListsAreGone(String path) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().is4xxClientError());
    }
}
