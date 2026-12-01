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

import org.greenbuttonalliance.espi.authserver.repository.AuditLogDao;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OAuth2 token administration.
 *
 * Endpoint:
 * - POST /admin/oauth2/tokens/revoke (form body {@code token}): Revoke one access token, with the authorization it
 *   belongs to. It was {@code DELETE /admin/oauth2/tokens/{tokenId}}, which put the token in the URL (#360).
 *
 * The client endpoints moved to {@code OAuth2ClientManagementController} (/admin/oauth2/clients, #344). The token
 * and authorization lists that answered with hard-coded sample data were removed (#344, owner decision D1).
 *
 * Security: Requires ROLE_ADMIN or ROLE_DC_ADMIN authority
 *
 * @author Green Button Alliance
 * @version 1.0.0
 * @since Spring Boot 3.5
 */
@RestController
@RequestMapping("/admin/oauth2")
@PreAuthorize("hasRole('ADMIN') or hasRole('DC_ADMIN')")
public class OAuthAdminController {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(OAuthAdminController.class);

    /** The audit's client_id (a NOT NULL column) when the token's client is not known. */
    static final String UNKNOWN_CLIENT = "(unknown)";

    private final OAuth2AuthorizationService authorizationService;

    private final RegisteredClientRepository registeredClientRepository;

    private final AuditLogDao auditLog;

    public OAuthAdminController(OAuth2AuthorizationService authorizationService,
                                RegisteredClientRepository registeredClientRepository, AuditLogDao auditLog) {
        this.authorizationService = authorizationService;
        this.registeredClientRepository = registeredClientRepository;
        this.auditLog = auditLog;
    }

    /**
     * Revoke a specific access token, with the authorization it belongs to.
     *
     * POST /admin/oauth2/tokens/revoke, form-encoded {@code token=...}
     *
     * #360: the token is taken from the form body, as RFC 7009's {@code /oauth2/revoke} takes it, never from the
     * URL, which access logs, proxies and browser history keep. A request with a query string is refused.
     */
    @PostMapping(path = "/tokens/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, String>> revokeToken(
            @RequestBody(required = false) MultiValueMap<String, String> form, HttpServletRequest request,
            Principal principal) {
        if (request.getQueryString() != null) {
            return ResponseEntity.badRequest().body(Map.of("status", "error",
                    "message", "Send the token in the form body, not in the URL"));
        }
        // #344 review: an empty body is optional here, so it gets this endpoint's own 400 rather than Spring's
        String token = form == null ? null : form.getFirst("token");
        if (!StringUtils.hasText(token)) {
            return ResponseEntity.badRequest().body(Map.of("status", "error", "message", "token is required"));
        }
        // #344 review: every attempt is audited as token_revoked under the signed-in administrator, with the client's
        // client_id when it is known (UNKNOWN_CLIENT when not); never the token value. A failed one has success
        // false, so a run of guessed tokens leaves a trace.
        String administrator = principal == null ? null : principal.getName();
        String clientId = UNKNOWN_CLIENT;
        Map<String, Object> auditData = new LinkedHashMap<>();
        try {
            OAuth2Authorization authorization = authorizationService.findByToken(token, OAuth2TokenType.ACCESS_TOKEN);

            if (authorization == null) {
                auditData.put("outcome", "not_found");
                auditLog.record("token_revoked", clientId, administrator, false, auditData);
                return ResponseEntity.notFound().build();
            }

            // #344 review: the client is read before the authorization is removed, so a failed read revokes nothing
            // rather than answering 500 for a revocation that was done and not audited
            RegisteredClient client = registeredClientRepository.findById(authorization.getRegisteredClientId());
            if (client != null) {
                clientId = client.getClientId();
            } else {
                auditData.put("registered_client_id", authorization.getRegisteredClientId());
            }

            // Remove the authorization (this effectively revokes all associated tokens)
            authorizationService.remove(authorization);
            auditData.put("authorizations_deleted", 1);
            auditLog.record("token_revoked", clientId, administrator, true, auditData);

            // #344: the token value is not echoed back; access tokens are never rendered
            Map<String, String> response = new HashMap<>();
            response.put("status", "revoked");
            response.put("message", "Token successfully revoked");

            return ResponseEntity.ok(response);

        } catch (Exception e) {
            // #344 review: the exception's text (SQL, constraint names, internal ids) stays in the log
            logger.error("Failed to revoke token", e);
            auditData.put("outcome", "error");
            auditLog.record("token_revoked", clientId, administrator, false, auditData);
            Map<String, String> error = new HashMap<>();
            error.put("status", "error");
            error.put("message", "Failed to revoke token");
            return ResponseEntity.internalServerError().body(error);
        }
    }
}
