/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.web.custodian;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationCommand;
import org.greenbuttonalliance.espi.datacustodian.TestIds;
import org.greenbuttonalliance.espi.datacustodian.web.custodian.OAuthTokenController.TokenView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The custodian's OAuth token list ({@code /custodian/oauth/tokens}) with a client access token's Authorization
 * (#202), which has no RetailCustomer: the page renders and lists it with no customer.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@WithMockUser(username = "test-admin", roles = "CUSTODIAN")
@DisplayName("Custodian OAuth token list (#202)")
class OAuthTokenControllerTest {

	private static final String CLIENT_ID = "oauth-tokens-client";

	@Autowired private MockMvc mockMvc;
	@Autowired private ApplicationInformationRepository applicationInformationRepository;
	@Autowired private ClientAuthorizationProvisioningService clientAuthorizations;
	@Autowired private AuthorizationRepository authorizationRepository;

	@Test
	@DisplayName("a client access token's Authorization is listed ACTIVE with no customer, and the page renders")
	void listsAClientAuthorization() throws Exception {
		ApplicationInformationEntity application = TestIds.withUniqueId(new ApplicationInformationEntity());
		application.setClientId(CLIENT_ID);
		application.setDataCustodianId("data_custodian");
		application.setGrantTypes(new HashSet<>(Set.of(GrantType.CLIENT_CREDENTIALS)));
		applicationInformationRepository.saveAndFlush(application);
		UUID authorizationId = clientAuthorizations.provision(new ClientAuthorizationCommand(
				"8d9e0f1a-2b3c-5d4e-9f5a-6b7c8d9e0f1a", CLIENT_ID, "FB=34_35_66_67",
				Instant.now().plusSeconds(3_600))).authorizationId();

		// A fresh client Authorization is not expired: its expiresIn is epoch milliseconds, as isExpired() reads it.
		assertThat(authorizationRepository.findById(authorizationId)).hasValueSatisfying(authorization ->
				assertThat(authorization).returns(false, AuthorizationEntity::isExpired)
						.returns(true, AuthorizationEntity::isActive));

		@SuppressWarnings("unchecked")
		List<TokenView> tokens = (List<TokenView>) mockMvc.perform(get("/custodian/oauth/tokens"))
				.andExpect(status().isOk())
				.andReturn().getModelAndView().getModel().get("tokens");

		assertThat(tokens).filteredOn(token -> CLIENT_ID.equals(token.thirdParty()))
				.singleElement()
				.returns("—", TokenView::customer)
				.returns("FB=34_35_66_67", TokenView::scope)
				.returns("ACTIVE", TokenView::status)
				.returns("CLIENT_CREDENTIALS", TokenView::grantType);
	}
}
