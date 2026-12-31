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

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.common.enums.ResponseType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.dto.usage.ApplicationInformationDto;
import org.greenbuttonalliance.espi.common.mapper.BaseMapperUtils;
import org.greenbuttonalliance.espi.common.mapper.DateTimeMapper;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.Named;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * MapStruct mapper for converting between ApplicationInformationEntity and ApplicationInformationDto.
 *
 * Maps only ApplicationInformation fields. IdentifiedObject fields are NOT part of the usage.xsd
 * definition and are handled by AtomFeedDto/AtomEntryDto.
 *
 * Handles the conversion between the JPA entity used for persistence and the DTO
 * used for JAXB XML marshalling in the Green Button API.
 *
 * Field mappings match ESPI 4.0 XSD schema sequence (espi.xsd lines 62-246).
 */
@Mapper(componentModel = "spring", uses = {
    DateTimeMapper.class,
    BaseMapperUtils.class
})
public interface ApplicationInformationMapper {

    /**
     * Converts an ApplicationInformationEntity to an ApplicationInformationDto.
     * Maps all OAuth 2.0 application registration fields for XML marshalling.
     *
     * @param entity the application information entity
     * @return the application information DTO
     */
    // XSD fields in order
    @Mapping(target = "dataCustodianId", source = "dataCustodianId")
    @Mapping(target = "dataCustodianApplicationStatus", source = "dataCustodianApplicationStatus")
    @Mapping(target = "thirdPartyApplicationDescription", source = "thirdPartyApplicationDescription")
    @Mapping(target = "thirdPartyApplicationStatus", source = "thirdPartyApplicationStatus")
    @Mapping(target = "thirdPartyApplicationType", source = "thirdPartyApplicationType")
    @Mapping(target = "thirdPartyApplicationUse", source = "thirdPartyApplicationUse")
    @Mapping(target = "thirdPartyPhone", source = "thirdPartyPhone")
    @Mapping(target = "authorizationServerUri", source = "authorizationServerUri")
    @Mapping(target = "thirdPartyNotifyURI", source = "thirdPartyNotifyUri")
    @Mapping(target = "authorizationServerAuthorizationEndpoint", source = "authorizationServerAuthorizationEndpoint")
    @Mapping(target = "authorizationServerRegistrationEndpoint", source = "authorizationServerRegistrationEndpoint")
    @Mapping(target = "authorizationServerTokenEndpoint", source = "authorizationServerTokenEndpoint")
    @Mapping(target = "dataCustodianBulkRequestURI", source = "dataCustodianBulkRequestURI")
    @Mapping(target = "dataCustodianResourceEndpoint", source = "dataCustodianResourceEndpoint")
    @Mapping(target = "thirdPartyScopeSelectionScreenURI", source = "thirdPartyScopeSelectionScreenURI")
    @Mapping(target = "thirdPartyUserPortalScreenURI", source = "thirdPartyUserPortalScreenURI")
    @Mapping(target = "clientSecret", source = "clientSecret")
    @Mapping(target = "logoUri", source = "logoUri")
    @Mapping(target = "clientName", source = "clientName")
    @Mapping(target = "clientUri", source = "clientUri")
    @Mapping(target = "redirectUri", source = "redirectUris", qualifiedByName = "sortedValues")
    @Mapping(target = "clientId", source = "clientId")
    @Mapping(target = "tosUri", source = "tosUri")
    @Mapping(target = "policyUri", source = "policyUri")
    @Mapping(target = "softwareId", source = "softwareId")
    @Mapping(target = "softwareVersion", source = "softwareVersion")
    @Mapping(target = "clientIdIssuedAt", source = "clientIdIssuedAt")
    @Mapping(target = "clientSecretExpiresAt", source = "clientSecretExpiresAt")
    @Mapping(target = "contacts", source = "contacts", qualifiedByName = "sortedValues")
    @Mapping(target = "tokenEndpointAuthMethod", source = "tokenEndpointAuthMethod")
    @Mapping(target = "scopes", source = "scope", qualifiedByName = "sortedValues")
    @Mapping(target = "grantTypes", source = "grantTypes", qualifiedByName = "grantTypeValues")
    @Mapping(target = "responseTypes", source = "responseTypes", qualifiedByName = "responseTypeValue")
    @Mapping(target = "registrationClientUri", source = "registrationClientUri")
    @Mapping(target = "registrationAccessToken", source = "registrationAccessToken")
    @Mapping(target = "dataCustodianScopeSelectionScreenURI", source = "dataCustodianScopeSelectionScreenURI")
    ApplicationInformationDto toDto(ApplicationInformationEntity entity);

    /**
     * Converts an ApplicationInformationDto to an ApplicationInformationEntity.
     * Maps all OAuth 2.0 application registration fields for persistence.
     *
     * @param dto the application information DTO
     * @return the application information entity
     */
    @Mapping(target = "thirdPartyNotifyUri", source = "thirdPartyNotifyURI")
    @Mapping(target = "redirectUris", source = "redirectUri", qualifiedByName = "valueSet")
    @Mapping(target = "contacts", source = "contacts", qualifiedByName = "valueSet")
    @Mapping(target = "scope", source = "scopes", qualifiedByName = "valueSet")
    @Mapping(target = "grantTypes", source = "grantTypes", qualifiedByName = "grantTypeSet")
    @Mapping(target = "responseTypes", source = "responseTypes", qualifiedByName = "responseType")
    @Mapping(target = "relatedLinkHrefs", ignore = true) // Extension field not in ESPI 4.0 XSD
    ApplicationInformationEntity toEntity(ApplicationInformationDto dto);

    /** The values in a stable order, so the exported XML does not depend on set iteration order. */
    @Named("sortedValues")
    default List<String> sortedValues(Set<String> values) {
        return values == null ? new ArrayList<>() : values.stream().sorted().collect(Collectors.toList());
    }

    @Named("valueSet")
    default Set<String> valueSet(List<String> values) {
        return values == null ? new HashSet<>() : new HashSet<>(values);
    }

    /** The grant types as espi.xsd's GrantType values ({@code authorization_code}), sorted. */
    @Named("grantTypeValues")
    default List<String> grantTypeValues(Set<GrantType> grantTypes) {
        return grantTypes == null ? new ArrayList<>()
                : grantTypes.stream().map(GrantType::getValue).sorted().collect(Collectors.toList());
    }

    @Named("grantTypeSet")
    default Set<GrantType> grantTypeSet(List<String> values) {
        return values == null ? new HashSet<>()
                : values.stream().map(GrantType::fromValue).collect(Collectors.toCollection(HashSet::new));
    }

    /** The response type as espi.xsd's ResponseType value ({@code code}), not the constant's name. */
    @Named("responseTypeValue")
    default String responseTypeValue(ResponseType responseType) {
        return responseType == null ? null : responseType.getValue();
    }

    @Named("responseType")
    default ResponseType responseType(String value) {
        return value == null ? null : ResponseType.fromValue(value);
    }

}
