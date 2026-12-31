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

package org.greenbuttonalliance.espi.datacustodian.web.api;

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DisplayName("ApplicationInformationRESTController Mock MVC Tests")
public class ApplicationInformationRESTControllerTest extends AbstractControllerMockTest {

    @Autowired
    private ApplicationInformationRESTController controller;

    /** Calls the controller bean itself: over HTTP the URL rule refuses first, so nothing else tests these rules. */
    @Test
    @WithMockUser(authorities = "SCOPE_ThirdParty_Admin_Access")
    @DisplayName("Both methods' own @PreAuthorize refuse third party admin, without the URL rule (#251)")
    void methodSecurityRefusesThirdPartyAdmin() {
        Authentication thirdPartyAdmin = SecurityContextHolder.getContext().getAuthentication();

        assertThatExceptionOfType(AccessDeniedException.class)
                .isThrownBy(() -> controller.getAllApplicationInformation(thirdPartyAdmin));
        assertThatExceptionOfType(AccessDeniedException.class)
                .isThrownBy(() -> controller.getApplicationInformation(UUID.randomUUID(), thirdPartyAdmin));
        verifyNoInteractions(applicationInformationService);
    }

    @Nested
    @DisplayName("GET /espi/1_1/resource/ApplicationInformation")
    class GetAllApplicationInformation {

        @Test
        @DisplayName("Should return 401 Unauthorized when not authenticated")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @WithMockUser(authorities = "SCOPE_DataCustodian_Admin_Access")
        @DisplayName("Should return 200 OK with list of applications for admin")
        void shouldReturn200ForAdmin() throws Exception {
            ApplicationInformationEntity entity = new ApplicationInformationEntity();
            when(applicationInformationService.findAll()).thenReturn(List.of(entity));

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation")
                            .accept(MediaType.APPLICATION_ATOM_XML))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_ATOM_XML));

            // #247: the feed is built from the request URL (its self link and UUID v5 id)
            verify(applicationInformationService).export(
                    eq("http://localhost/espi/1_1/resource/ApplicationInformation"), anyList(), eq(true), any());
        }

        @Test
        @WithMockUser(authorities = "SCOPE_ThirdParty_Admin_Access")
        @DisplayName("Should return 403 Forbidden for third party admin (#251)")
        void shouldReturn403ForThirdPartyAdmin() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation")
                            .accept(MediaType.APPLICATION_ATOM_XML))
                    .andExpect(EspiErrorResponses.insufficientScope());

            verifyNoInteractions(applicationInformationService);
        }

        @Test
        @WithMockUser(authorities = "SCOPE_Wrong_Authority")
        @DisplayName("Should return 403 Forbidden for user without proper authority")
        void shouldReturn403ForWrongAuthority() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    @DisplayName("GET /espi/1_1/resource/ApplicationInformation/{applicationInformationId}")
    class GetApplicationInformation {

        @Test
        @DisplayName("Should return 401 Unauthorized when not authenticated")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation/" + UUID.randomUUID()))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @WithMockUser(authorities = "SCOPE_DataCustodian_Admin_Access")
        @DisplayName("Should return 200 OK when application exists and user is admin")
        void shouldReturn200WhenExists() throws Exception {
            UUID id = UUID.randomUUID();
            ApplicationInformationEntity entity = new ApplicationInformationEntity();
            when(applicationInformationService.findById(id)).thenReturn(entity);

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation/" + id)
                            .accept(MediaType.APPLICATION_ATOM_XML))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_ATOM_XML));

            // the entry's self link is the absolute request URL
            verify(applicationInformationService).export(
                    eq("http://localhost/espi/1_1/resource/ApplicationInformation/" + id),
                    any(ApplicationInformationEntity.class), eq(true), any());
        }

        @Test
        @WithMockUser(authorities = "SCOPE_ThirdParty_Admin_Access")
        @DisplayName("Should return 403 Forbidden for third party admin (#251)")
        void shouldReturn403ForThirdPartyAdmin() throws Exception {
            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation/" + UUID.randomUUID())
                            .accept(MediaType.APPLICATION_ATOM_XML))
                    .andExpect(EspiErrorResponses.insufficientScope());

            verifyNoInteractions(applicationInformationService);
        }

        @Test
        @WithMockUser(authorities = "SCOPE_DataCustodian_Admin_Access")
        @DisplayName("Should return 404 Not Found when application does not exist")
        void shouldReturn404WhenNotExists() throws Exception {
            UUID id = UUID.randomUUID();
            when(applicationInformationService.findById(id)).thenReturn(null);

            mockMvc.perform(get("/espi/1_1/resource/ApplicationInformation/" + id))
                    .andExpect(status().isNotFound());
        }
    }
}
