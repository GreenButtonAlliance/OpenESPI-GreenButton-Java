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

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * OAuth2 token administration.
 *
 * Endpoint:
 * - DELETE /admin/oauth2/tokens/{tokenId}: Revoke one access token, with the authorization it belongs to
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

    private final OAuth2AuthorizationService authorizationService;

    public OAuthAdminController(OAuth2AuthorizationService authorizationService) {
        this.authorizationService = authorizationService;
    }

    /**
     * Revoke a specific access token
     *
     * Immediately revokes the specified token, making it invalid for API access.
     */
    @DeleteMapping("/tokens/{tokenId}")
    public ResponseEntity<Map<String, String>> revokeToken(@PathVariable String tokenId) {
        try {
            OAuth2Authorization authorization = authorizationService.findByToken(tokenId, OAuth2TokenType.ACCESS_TOKEN);

            if (authorization == null) {
                return ResponseEntity.notFound().build();
            }

            // Remove the authorization (this effectively revokes all associated tokens)
            authorizationService.remove(authorization);

            // #344: the token value is not echoed back; access tokens are never rendered
            Map<String, String> response = new HashMap<>();
            response.put("status", "revoked");
            response.put("message", "Token successfully revoked");

            return ResponseEntity.ok(response);

        } catch (Exception e) {
            // #344 review: the exception's text (SQL, constraint names, internal ids) stays in the log
            logger.error("Failed to revoke token", e);
            Map<String, String> error = new HashMap<>();
            error.put("status", "error");
            error.put("message", "Failed to revoke token");
            return ResponseEntity.internalServerError().body(error);
        }
    }
}
