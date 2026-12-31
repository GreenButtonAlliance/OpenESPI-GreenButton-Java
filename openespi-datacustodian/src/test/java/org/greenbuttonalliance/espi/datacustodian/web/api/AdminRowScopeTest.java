/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.web.api;

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.dto.atom.AtomFeedDto;
import org.greenbuttonalliance.espi.common.dto.atom.UsageAtomEntryDto;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.datacustodian.config.EspiScopeOpaqueTokenIntrospector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.opaqueToken;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Row-level scope on the ESPI admin resources (AdminCaller): a DataCustodian admin sees every record;
 * a Third Party's token (the registration access token for ApplicationInformation, the client access token for
 * Authorization) sees only its own application's records (token client_id), and nothing without a client_id;
 * another application's record is a 404.
 */
@DisplayName("Admin resources: row-level scope by client_id")
class AdminRowScopeTest extends AbstractControllerMockTest {

    @MockitoBean
    private AuthorizationRepository authorizationRepository;

    private static final String TP_A = "third_party_a";
    private static final String TP_B = "third_party_b";

    private static RequestPostProcessor dcAdmin() {
        return opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"))
                .attributes(a -> a.put("client_id", "data_custodian_admin"));
    }

    private static RequestPostProcessor tpAdmin(String clientId) {
        return opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_ThirdParty_Admin_Access"))
                .attributes(a -> {
                    if (clientId != null) {
                        a.put("client_id", clientId);
                    }
                });
    }

    /** A Third Party's registration access token (FB=36_40) as EspiScopeOpaqueTokenIntrospector maps it. */
    private static RequestPostProcessor registrationToken(String clientId) {
        return opaqueToken().authorities(new SimpleGrantedAuthority("ESPI_REGISTRATION_ACCESS_TOKEN"))
                .attributes(a -> {
                    if (clientId != null) {
                        a.put("client_id", clientId);
                        a.put("sub", clientId);
                    }
                });
    }

    /** A Third Party client access token (FB=34_35, client_credentials) as EspiScopeOpaqueTokenIntrospector maps it. */
    private static RequestPostProcessor clientAccessToken(String clientId) {
        return opaqueToken().authorities(new SimpleGrantedAuthority(EspiScopeOpaqueTokenIntrospector.CLIENT_ACCESS_TOKEN))
                .attributes(a -> {
                    if (clientId != null) {
                        a.put("client_id", clientId);
                        a.put("sub", clientId);
                    }
                });
    }

    private static ApplicationInformationEntity application(String clientId) {
        ApplicationInformationEntity app = new ApplicationInformationEntity();
        app.setId(UUID.nameUUIDFromBytes(clientId.getBytes()));
        app.setClientId(clientId);
        return app;
    }

    @Nested
    @DisplayName("ApplicationInformation (carries client_secret and registration_access_token)")
    class ApplicationInformationScope {

        private final ApplicationInformationEntity appA = application(TP_A);
        private final ApplicationInformationEntity appB = application(TP_B);

        @SuppressWarnings("unchecked")
        private List<ApplicationInformationEntity> exported(boolean maskSecrets) {
            ArgumentCaptor<List<ApplicationInformationEntity>> captor = ArgumentCaptor.forClass(List.class);
            verify(applicationInformationService).export(anyString(), captor.capture(), eq(maskSecrets), any());
            return captor.getValue();
        }

        @Test
        @DisplayName("feed: a registration access token is looked up by its own client_id, unmasked, never findAll")
        void registrationTokenFeedIsScoped() throws Exception {
            when(applicationInformationService.findByClientId(TP_A)).thenReturn(appA);

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation").with(registrationToken(TP_A)))
                    .andExpect(status().isOk());

            assertThat(exported(false)).containsExactly(appA);
            verify(applicationInformationService, never()).findAll();
        }

        @Test
        @DisplayName("feed: a record the lookup returns for another client_id is still left out")
        void registrationTokenFeedChecksTheOwner() throws Exception {
            // As a database that compares client_ids ignoring case could
            when(applicationInformationService.findByClientId(TP_A)).thenReturn(application("THIRD_PARTY_A"));

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation").with(registrationToken(TP_A)))
                    .andExpect(status().isOk());

            assertThat(exported(false)).isEmpty();
            verify(applicationInformationService).findByClientId(TP_A);
        }

        @Test
        @DisplayName("feed: a DataCustodian admin gets every application, masked")
        void dataCustodianAdminFeedIsUnscoped() throws Exception {
            when(applicationInformationService.findAll()).thenReturn(List.of(appA, appB));

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation").with(dcAdmin()))
                    .andExpect(status().isOk());

            assertThat(exported(true)).containsExactly(appA, appB);
        }

        @Test
        @DisplayName("feed: a registration access token without client_id gets nothing")
        void registrationTokenWithoutClientIdGetsNothing() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation").with(registrationToken(null)))
                    .andExpect(status().isOk());

            assertThat(exported(false)).isEmpty();
            verify(applicationInformationService, never()).findAll();
            verify(applicationInformationService, never()).findByClientId(any());
        }

        @Test
        @DisplayName("entry: another application's record is 404; its own is 200, unmasked")
        void registrationTokenEntryIsScoped() throws Exception {
            when(applicationInformationService.findById(appB.getId())).thenReturn(appB);
            when(applicationInformationService.findById(appA.getId())).thenReturn(appA);

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation/" + appB.getId())
                            .with(registrationToken(TP_A)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation/" + appA.getId())
                            .with(registrationToken(TP_A)))
                    .andExpect(status().isOk());

            verify(applicationInformationService).export(anyString(), eq(appA), eq(false), any());
            verify(applicationInformationService, never()).export(anyString(), eq(appB), anyBoolean(), any());
        }

        @Test
        @DisplayName("a caller with both authorities is the admin: every application, masked, its own included")
        void bothAuthoritiesReadAsTheAdmin() throws Exception {
            when(applicationInformationService.findAll()).thenReturn(List.of(appA, appB));
            when(applicationInformationService.findById(appA.getId())).thenReturn(appA);
            RequestPostProcessor both = opaqueToken()
                    .authorities(new SimpleGrantedAuthority("ESPI_REGISTRATION_ACCESS_TOKEN"),
                            new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"))
                    .attributes(a -> a.put("client_id", TP_A));

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation").with(both))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation/" + appA.getId()).with(both))
                    .andExpect(status().isOk());

            assertThat(exported(true)).containsExactly(appA, appB);
            verify(applicationInformationService).export(anyString(), eq(appA), eq(true), any());
        }

        @Test
        @DisplayName("only the registration authority sees its own secrets, whatever other caller a rule lets through")
        void onlyTheRegistrationAuthoritySeesItsOwnSecrets() {
            assertThat(List.of(
                    canSeeSecrets(TP_A, "ESPI_REGISTRATION_ACCESS_TOKEN"),
                    canSeeSecrets(TP_B, "ESPI_REGISTRATION_ACCESS_TOKEN"),
                    canSeeSecrets(TP_A, EspiScopeOpaqueTokenIntrospector.CLIENT_ACCESS_TOKEN),
                    canSeeSecrets(TP_A, "SCOPE_ThirdParty_Admin_Access"),
                    canSeeSecrets(TP_A, "SCOPE_DataCustodian_Admin_Access")))
                    .containsExactly(true, false, false, false, false);
        }

        /** Whether a token of this client with this one authority may see the secrets of {@code TP_A}. */
        private boolean canSeeSecrets(String clientId, String authority) {
            var principal = new DefaultOAuth2AuthenticatedPrincipal(Map.of("client_id", clientId), List.of());
            return AdminCaller.canSeeSecrets(new TestingAuthenticationToken(principal, null, authority), TP_A);
        }
    }

    @Nested
    @DisplayName("Authorization")
    class AuthorizationScope {

        private AuthorizationEntity authorizationOf(String clientId) {
            AuthorizationEntity authorization = new AuthorizationEntity();
            authorization.setId(UUID.randomUUID());
            authorization.setApplicationInformation(application(clientId));
            authorization.setStatus(AuthorizationEntity.STATUS_ACTIVE);
            return authorization;
        }

        @Test
        @DisplayName("feed: a client access token is queried by its own client_id, never findAll")
        void clientAccessTokenFeedQueriesByClientId() throws Exception {
            when(authorizationRepository.findAllByApplicationClientId(eq(TP_A), any(Pageable.class)))
                    .thenReturn(new PageImpl<>(List.of(authorizationOf(TP_A))));

            mockMvc.perform(get("/espi/1_1/resource/Authorization").with(clientAccessToken(TP_A)))
                    .andExpect(status().isOk());

            verify(authorizationRepository).findAllByApplicationClientId(eq(TP_A), any(Pageable.class));
            verify(authorizationRepository, never()).findAllGranted(any(Pageable.class));
        }

        @Test
        @DisplayName("feed: a DataCustodian admin sees every granted Authorization")
        void dataCustodianAdminFeedUsesFindAllGranted() throws Exception {
            when(authorizationRepository.findAllGranted(any(Pageable.class)))
                    .thenReturn(new PageImpl<>(List.of(authorizationOf(TP_A), authorizationOf(TP_B))));

            mockMvc.perform(get("/espi/1_1/resource/Authorization").with(dcAdmin()))
                    .andExpect(status().isOk());

            verify(authorizationRepository).findAllGranted(any(Pageable.class));
        }

        @Test
        @DisplayName("feed: a client access token without client_id queries nothing")
        void clientAccessTokenWithoutClientIdQueriesNothing() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/Authorization").with(clientAccessToken(null)))
                    .andExpect(status().isOk());

            verify(authorizationRepository, never()).findAllGranted(any(Pageable.class));
            verify(authorizationRepository, never()).findAllByApplicationClientId(anyString(), any(Pageable.class));
        }

        @Test
        @DisplayName("ThirdParty_Admin_Access is not a client access token: 403 on feed and entry")
        void thirdPartyAdminScopeIsForbidden() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/Authorization").with(tpAdmin(TP_A)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/espi/1_1/resource/Authorization/" + UUID.randomUUID()).with(tpAdmin(TP_A)))
                    .andExpect(status().isForbidden());

            verify(authorizationRepository, never()).findAllByApplicationClientId(anyString(), any(Pageable.class));
        }

        @Test
        @DisplayName("entry: another application's Authorization is 404; its own is 200")
        void thirdPartyAdminEntryIsScoped() throws Exception {
            AuthorizationEntity foreign = authorizationOf(TP_B);
            AuthorizationEntity own = authorizationOf(TP_A);
            when(authorizationRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));
            when(authorizationRepository.findById(own.getId())).thenReturn(Optional.of(own));
            AtomFeedDto oneEntry = new AtomFeedDto();
            oneEntry.setEntries(List.of(new UsageAtomEntryDto()));
            when(usageExportService.buildFeed(anyString(), anyString(), any(), any())).thenReturn(oneEntry);

            mockMvc.perform(get("/espi/1_1/resource/Authorization/" + foreign.getId()).with(clientAccessToken(TP_A)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/espi/1_1/resource/Authorization/" + own.getId()).with(clientAccessToken(TP_A)))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("entry: its own PENDING Authorization is 404, never exported (#412)")
        void pendingEntryIs404() throws Exception {
            AuthorizationEntity pending = authorizationOf(TP_A);
            pending.setStatus(AuthorizationEntity.STATUS_PENDING);
            when(authorizationRepository.findById(pending.getId())).thenReturn(Optional.of(pending));

            mockMvc.perform(get("/espi/1_1/resource/Authorization/" + pending.getId()).with(clientAccessToken(TP_A)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/espi/1_1/resource/Authorization/" + pending.getId()).with(dcAdmin()))
                    .andExpect(status().isNotFound());

            verify(usageExportService, never()).buildFeed(anyString(), anyString(), any(), any());
        }
    }
}
