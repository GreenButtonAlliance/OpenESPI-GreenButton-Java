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
 *
 */

package org.greenbuttonalliance.espi.common.service.impl;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.common.enums.ResponseType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.dto.usage.ApplicationInformationDto;
import org.greenbuttonalliance.espi.common.mapper.usage.ApplicationInformationMapperImpl;
import org.greenbuttonalliance.espi.common.test.TestIds;
import org.greenbuttonalliance.espi.common.xml.EspiXmlSchemaValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("ApplicationInformationExportService Unit Tests")
public class ApplicationInformationExportServiceTest {

    private ApplicationInformationExportService exportService;
    private ApplicationInformationServiceImpl service;

    @BeforeEach
    void setUp() {
        exportService = new ApplicationInformationExportService(TestIds.GENERATOR);
        exportService.init();
        service = new ApplicationInformationServiceImpl(null, new ApplicationInformationMapperImpl(), exportService);
    }

    /** Every element the schema requires, with two redirect URIs and contacts, the three grant types and two scopes. */
    private static ApplicationInformationEntity application(String secret, String registrationToken) {
        ApplicationInformationEntity app = TestIds.withUniqueId(new ApplicationInformationEntity());
        app.setDescription("Test application");
        app.setDataCustodianId("data_custodian");
        app.setDataCustodianApplicationStatus("1");
        app.setThirdPartyNotifyUri("https://tp.example.com/espi/1_1/Notification");
        app.setAuthorizationServerAuthorizationEndpoint("https://as.example.com/oauth2/authorize");
        app.setAuthorizationServerTokenEndpoint("https://as.example.com/oauth2/token");
        app.setDataCustodianBulkRequestURI("https://dc.example.com/espi/1_1/resource/Batch/Bulk/{bulkId}");
        app.setDataCustodianResourceEndpoint("https://dc.example.com/espi/1_1/resource");
        app.setClientSecret(secret);
        app.setClientName("Test Application");
        app.setClientId("test-client-id");
        app.setSoftwareId("test-software");
        app.setSoftwareVersion("1.0");
        app.setClientIdIssuedAt(1767243600L);
        app.setClientSecretExpiresAt(0L);
        app.setTokenEndpointAuthMethod("client_secret_basic");
        app.setResponseTypes(ResponseType.CODE);
        app.setRegistrationClientUri("https://dc.example.com/espi/1_1/resource/ApplicationInformation/" + app.getId());
        app.setRegistrationAccessToken(registrationToken);
        app.setRedirectUris(new HashSet<>(Set.of("https://tp.example.com/b", "https://tp.example.com/a")));
        app.setContacts(new HashSet<>(Set.of("support@example.com", "admin@example.com")));
        app.setGrantTypes(new HashSet<>(Set.of(GrantType.REFRESH_TOKEN, GrantType.AUTHORIZATION_CODE,
                GrantType.CLIENT_CREDENTIALS)));
        app.setScope(new HashSet<>(Set.of("FB=36_40", "FB=34_35")));
        return app;
    }

    private String export(ApplicationInformationEntity app, boolean maskSecrets) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.export(app, maskSecrets, out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static List<String> valuesOf(String xml, String element) {
        Matcher matcher = Pattern.compile("<espi:" + element + ">([^<]*)</espi:" + element + ">").matcher(xml);
        List<String> values = new java.util.ArrayList<>();
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    @Test
    @DisplayName("An entry with repeated values is schema valid, one element per value, sorted")
    void exportedEntryIsSchemaValidWithRepeatedValues() {
        String xml = export(application("secret", "registration-token"), false);

        assertThat(EspiXmlSchemaValidator.instance().validate(xml).issues()).isEmpty();
        assertThat(valuesOf(xml, "redirect_uri")).containsExactly("https://tp.example.com/a", "https://tp.example.com/b");
        assertThat(valuesOf(xml, "contacts")).containsExactly("admin@example.com", "support@example.com");
        assertThat(valuesOf(xml, "grant_types"))
                .containsExactly("authorization_code", "client_credentials", "refresh_token");
        assertThat(valuesOf(xml, "scope")).containsExactly("FB=34_35", "FB=36_40");
        assertThat(valuesOf(xml, "response_types")).containsExactly("code");
    }

    @Test
    @DisplayName("A masked export hides both secrets and leaves the entity unchanged")
    void maskedExportHidesBothSecrets() {
        ApplicationInformationEntity app = application("secret", "registration-token");

        String xml = export(app, true);

        assertThat(EspiXmlSchemaValidator.instance().validate(xml).issues()).isEmpty();
        assertThat(valuesOf(xml, "client_secret")).containsExactly("[PROTECTED]");
        assertThat(valuesOf(xml, "registration_access_token")).containsExactly("[PROTECTED]");
        assertThat(xml).doesNotContain("registration-token");
        assertThat(app).extracting(ApplicationInformationEntity::getClientSecret,
                ApplicationInformationEntity::getRegistrationAccessToken)
                .containsExactly("secret", "registration-token");
    }

    @Test
    @DisplayName("A masked export of a record without secrets is still schema valid")
    void maskedExportOfRecordWithoutSecretsIsSchemaValid() {
        ApplicationInformationEntity app = application(null, null);

        String xml = export(app, true);

        assertThat(EspiXmlSchemaValidator.instance().validate(xml).issues()).isEmpty();
        assertThat(valuesOf(xml, "client_secret")).containsExactly(ApplicationInformationDto.PROTECTED);
        assertThat(valuesOf(xml, "registration_access_token")).containsExactly(ApplicationInformationDto.PROTECTED);
        assertThat(app).extracting(ApplicationInformationEntity::getClientSecret,
                ApplicationInformationEntity::getRegistrationAccessToken).containsOnlyNulls();
    }

    @Test
    @DisplayName("Export ApplicationInformationDto to XML")
    void exportDto_success() {
        ApplicationInformationDto dto = new ApplicationInformationDto();
        dto.setClientId("test-client-id");
        dto.setClientName("Test Application");
        dto.setDataCustodianId("test-dc-id");

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportDto(dto, baos);

        String xml = baos.toString();
        assertNotNull(xml);
        assertTrue(xml.contains("<espi:ApplicationInformation"));
        assertTrue(xml.contains("<espi:client_id>test-client-id</espi:client_id>"));
        assertTrue(xml.contains("<espi:client_name>Test Application</espi:client_name>"));
        assertTrue(xml.contains("<espi:dataCustodianId>test-dc-id</espi:dataCustodianId>"));
    }
}
