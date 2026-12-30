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

package org.greenbuttonalliance.espi.common.mapper.usage;

import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.dto.usage.AuthorizationDto;
import org.greenbuttonalliance.espi.common.mapper.BaseMapperUtils;
import org.greenbuttonalliance.espi.common.mapper.DateTimeMapper;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.Named;

import java.time.Instant;

/**
 * MapStruct mapper for converting between AuthorizationEntity and AuthorizationDto.
 *
 * Maps only Authorization fields. IdentifiedObject fields are NOT part of the usage.xsd
 * definition and are handled by AtomFeedDto/AtomEntryDto.
 *
 * Handles the conversion between the JPA entity used for persistence and the DTO
 * used for JAXB XML marshalling in the Green Button API.
 */
@Mapper(componentModel = "spring", uses = {
    DateTimeMapper.class,
    BaseMapperUtils.class
})
public interface AuthorizationMapper {

    /**
     * Converts an AuthorizationEntity to an AuthorizationDto.
     * Maps all OAuth 2.0 and ESPI 4.0 XSD fields for XML marshalling.
     *
     * @param entity the authorization entity
     * @return the authorization DTO
     */
    // XSD-compliant fields
    @Mapping(target = "authorizedPeriod", source = "authorizedPeriod")
    @Mapping(target = "publishedPeriod", source = "publishedPeriod")
    @Mapping(target = "status", expression = "java(espiStatusCode(entity))") // reads the term or the expiry too
    @Mapping(target = "expiresIn", source = "expiresIn", qualifiedByName = "epochMillisToSeconds")
    @Mapping(target = "grantType", source = "grantType")
    @Mapping(target = "scope", source = "scope")
    @Mapping(target = "tokenType", source = "tokenType")
    @Mapping(target = "error", source = "error")
    @Mapping(target = "errorDescription", source = "errorDescription")
    @Mapping(target = "errorUri", source = "errorUri")
    @Mapping(target = "resourceURI", source = "resourceURI")
    @Mapping(target = "authorizationUri", source = "authorizationURI")
    @Mapping(target = "customerResourceURI", source = "customerResourceURI")
    // OAuth2 implementation fields (not in XSD)
    @Mapping(target = "accessToken", source = "accessToken")
    @Mapping(target = "refreshToken", source = "refreshToken")
    @Mapping(target = "authorizationCode", source = "code")
    @Mapping(target = "state", source = "state")
    @Mapping(target = "responseType", source = "responseType")
    @Mapping(target = "thirdParty", source = "thirdParty")
    @Mapping(target = "applicationInformationId", ignore = true) // Handle separately
    @Mapping(target = "retailCustomerId", ignore = true) // Handle separately
    AuthorizationDto toDto(AuthorizationEntity entity);

    /**
     * Converts an AuthorizationDto to an AuthorizationEntity.
     * Maps all OAuth 2.0 and ESPI 4.0 XSD fields for persistence.
     *
     * @param dto the authorization DTO
     * @return the authorization entity
     */
    // XSD-compliant fields
    @Mapping(target = "authorizedPeriod", source = "authorizedPeriod")
    @Mapping(target = "publishedPeriod", source = "publishedPeriod")
    @Mapping(target = "status", source = "status", qualifiedByName = "storedStatus")
    @Mapping(target = "expiresIn", source = "expiresIn", qualifiedByName = "epochSecondsToMillis")
    @Mapping(target = "grantType", source = "grantType")
    @Mapping(target = "scope", source = "scope")
    @Mapping(target = "tokenType", source = "tokenType")
    @Mapping(target = "error", source = "error")
    @Mapping(target = "errorDescription", source = "errorDescription")
    @Mapping(target = "errorUri", source = "errorUri")
    @Mapping(target = "resourceURI", source = "resourceURI")
    @Mapping(target = "authorizationURI", source = "authorizationUri")
    @Mapping(target = "customerResourceURI", source = "customerResourceURI")
    // OAuth2 implementation fields (not in XSD)
    @Mapping(target = "accessToken", source = "accessToken")
    @Mapping(target = "refreshToken", source = "refreshToken")
    @Mapping(target = "code", source = "authorizationCode")
    @Mapping(target = "state", source = "state")
    @Mapping(target = "responseType", source = "responseType")
    @Mapping(target = "thirdParty", source = "thirdParty")
    @Mapping(target = "applicationInformation", ignore = true) // Complex mapping, handle separately
    @Mapping(target = "retailCustomer", ignore = true) // Complex mapping, handle separately
    @Mapping(target = "subscriptions", ignore = true) // Aggregate children, managed via the subscription lifecycle
    @Mapping(target = "correlationId", ignore = true) // AS back-channel bookkeeping (#202), not in the XSD
    @Mapping(target = "clientRegistrationId", ignore = true) // Third Party bookkeeping (#146), not in the XSD
    AuthorizationEntity toEntity(AuthorizationDto dto);

    /** ESPI {@code AuthorizationStatus} codes (espi.xsd): 0 Revoked, 1 Active, 2 Denied. */
    short ESPI_REVOKED = 0;
    short ESPI_ACTIVE = 1;
    short ESPI_DENIED = 2;

    /**
     * The ESPI code of an Authorization (#412, #415). A stored REVOKED or EXPIRED exports as Revoked. For an ACTIVE
     * one the rule depends on whose Authorization it is:
     * <ul>
     *   <li>A customer grant (with a RetailCustomer) is Active while it is live
     *       ({@link AuthorizationEntity#isLiveCustomerGrant}: ACTIVE and inside its term) and Revoked outside its
     *       term or with no term (owner ruling A′, 2026-12-29). Its {@code expiresIn} is only the current access
     *       token's (short) expiry, refreshed by the AS, so a grant between refreshes is still Active.</li>
     *   <li>A client access token Authorization (no RetailCustomer) exports as Revoked once its {@code expiresIn}
     *       has passed, the Authorization no longer being valid; its past {@code expires_at} tells a Third Party
     *       why (owner, 2026-12-10, #412). Nothing stores EXPIRED when it lapses.</li>
     * </ul>
     * PENDING has no code: a PENDING Authorization is not a granted one and is never exported.
     */
    @Named("espiStatusCode")
    default Short espiStatusCode(AuthorizationEntity authorization) {
        String status = authorization.getStatus();
        if (status == null) {
            return null;
        }
        return switch (status) {
            case AuthorizationEntity.STATUS_ACTIVE -> activeCode(authorization);
            case AuthorizationEntity.STATUS_REVOKED, AuthorizationEntity.STATUS_EXPIRED -> ESPI_REVOKED;
            default -> throw new IllegalArgumentException("Authorization status has no ESPI AuthorizationStatus code");
        };
    }

    /** The ESPI code of an ACTIVE Authorization: by its term for a customer grant, by its expiry otherwise. */
    private static short activeCode(AuthorizationEntity authorization) {
        boolean valid = authorization.getRetailCustomer() != null
                ? authorization.isLiveCustomerGrant(Instant.now())
                : !authorization.isExpired();
        return valid ? ESPI_ACTIVE : ESPI_REVOKED;
    }

    /** The stored status of an ESPI code (#412). Denied is stored as REVOKED: neither grants access. */
    @Named("storedStatus")
    default String storedStatus(Short code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case ESPI_ACTIVE -> AuthorizationEntity.STATUS_ACTIVE;
            case ESPI_REVOKED, ESPI_DENIED -> AuthorizationEntity.STATUS_REVOKED;
            default -> throw new IllegalArgumentException("Unknown ESPI AuthorizationStatus code");
        };
    }

    /** The entity's {@code expiresIn} is epoch milliseconds; ESPI {@code expires_at} is epoch seconds (#412). */
    @Named("epochMillisToSeconds")
    default Long epochMillisToSeconds(Long epochMillis) {
        return epochMillis == null ? null : epochMillis / 1000;
    }

    @Named("epochSecondsToMillis")
    default Long epochSecondsToMillis(Long epochSeconds) {
        return epochSeconds == null ? null : epochSeconds * 1000;
    }

}