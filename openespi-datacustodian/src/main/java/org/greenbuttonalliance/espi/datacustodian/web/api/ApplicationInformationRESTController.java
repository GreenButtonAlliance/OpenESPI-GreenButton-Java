/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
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

package org.greenbuttonalliance.espi.datacustodian.web.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.dto.usage.ApplicationInformationDto;
import org.greenbuttonalliance.espi.common.service.ApplicationInformationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;

/**
 * Modern RESTful controller for reading ApplicationInformation resources according to the
 * Green Button Alliance ESPI (Energy Services Provider Interface) specification.
 * <p>
 * GET-only. The CRUD write endpoints (POST/PUT/DELETE) are deferred — they are admin/sandbox-DB
 * management APIs to be delivered in the separate admin-CRUD track (see issue #119 build plan).
 * <p>
 * Two callers only (#251): a Third Party's registration access token reads its own record with the real
 * {@code client_secret} and {@code registration_access_token}; the DataCustodian admin reads every record with both
 * masked. The stored Authorization's status is not consulted.
 * <p>
 * {@code SecurityConfiguration} admits the same two callers for GET. HEAD, which Spring answers with these GET
 * methods, is admin only there, as on every ESPI resource, so a registration access token gets 403 on HEAD.
 */
@RestController
@RequestMapping("/espi/1_1/resource/ApplicationInformation")
@Tag(name = "Application Information", description = "OAuth2 Application Registration and Management API")
@SecurityRequirement(name = "oauth2")
@RequiredArgsConstructor
public class ApplicationInformationRESTController {

    private final ApplicationInformationService applicationInformationService;

    /**
     * Gets the ApplicationInformation resources the caller may read.
     *
     * @return an Atom feed ({@code application/atom+xml}) of the ApplicationInformation entries
     */
    @GetMapping(produces = MediaType.APPLICATION_ATOM_XML_VALUE)
    @Operation(
        summary = "Get All ApplicationInformation",
        description = "Returns the registered applications the token may read as an Atom feed (application/atom+xml): "
                + "a registration access token its own, the Data Custodian admin all, with the secrets masked"
    )
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Successfully retrieved ApplicationInformation list",
            content = @Content(schema = @Schema(implementation = ApplicationInformationDto.class))),
        @ApiResponse(responseCode = "401", description = "Unauthorized"),
        @ApiResponse(responseCode = "403", description = "Forbidden")
    })
    @PreAuthorize("hasAnyAuthority('SCOPE_DataCustodian_Admin_Access', 'ESPI_REGISTRATION_ACCESS_TOKEN')")
    public ResponseEntity<byte[]> getAllApplicationInformation(Authentication authentication) {
        // Row-level scope (AdminCaller): ApplicationInformation carries client_secret and
        // registration_access_token, so a Third Party must only ever see its own application. Only its own record
        // is read, so no other Third Party's secrets are decrypted for it; canSee still checks the owner.
        List<ApplicationInformationEntity> readable = AdminCaller.isDataCustodianAdmin(authentication)
                ? applicationInformationService.findAll()
                : AdminCaller.clientId(authentication)
                        .map(applicationInformationService::findByClientId)
                        .map(List::of)
                        .orElse(List.of());
        List<ApplicationInformationEntity> entities = readable.stream()
                .filter(entity -> AdminCaller.canSee(authentication, entity.getClientId()))
                .toList();
        // Masked unless the caller may see the secrets of every record in the feed.
        boolean maskSecrets = !entities.stream()
                .allMatch(entity -> AdminCaller.canSeeSecrets(authentication, entity.getClientId()));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        applicationInformationService.export(ServletUriComponentsBuilder.fromCurrentRequestUri().toUriString(),
                entities, maskSecrets, out);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_ATOM_XML)
                .body(out.toByteArray());
    }

    /**
     * Gets a specific ApplicationInformation resource by ID.
     *
     * @param applicationInformationId Unique identifier for the ApplicationInformation
     * @return an Atom entry ({@code application/atom+xml}) holding the ApplicationInformation
     */
    @GetMapping(value = "/{applicationInformationId}", produces = MediaType.APPLICATION_ATOM_XML_VALUE)
    @Operation(
        summary = "Get ApplicationInformation by ID",
        description = "Returns a specific ApplicationInformation resource as an Atom entry (application/atom+xml)"
    )
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Successfully retrieved ApplicationInformation",
            content = @Content(schema = @Schema(implementation = ApplicationInformationDto.class))),
        @ApiResponse(responseCode = "404", description = "ApplicationInformation not found"),
        @ApiResponse(responseCode = "401", description = "Unauthorized"),
        @ApiResponse(responseCode = "403", description = "Forbidden")
    })
    @PreAuthorize("hasAnyAuthority('SCOPE_DataCustodian_Admin_Access', 'ESPI_REGISTRATION_ACCESS_TOKEN')")
    public ResponseEntity<byte[]> getApplicationInformation(
            @Parameter(description = "Unique identifier of the ApplicationInformation", required = true)
            @PathVariable UUID applicationInformationId,
            Authentication authentication) {

        ApplicationInformationEntity entity = applicationInformationService.findById(applicationInformationId);
        // Another application's record is reported as not found, so its existence is not disclosed.
        if (entity == null || !AdminCaller.canSee(authentication, entity.getClientId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "ApplicationInformation not found");
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        applicationInformationService.export(ServletUriComponentsBuilder.fromCurrentRequestUri().toUriString(),
                entity, !AdminCaller.canSeeSecrets(authentication, entity.getClientId()), out);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_ATOM_XML)
                .body(out.toByteArray());
    }
}
