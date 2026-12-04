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

package org.greenbuttonalliance.espi.datacustodian.web.custodian;

import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.validation.BindingResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The DataCustodian admin form creates a RetailCustomer from its billing party id (#368): the id is the UUID v5 of
 * the party id, the party id is required, never changes on edit, and never appears in a message or a log line.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithMockUser(username = "test-admin", roles = "CUSTODIAN")
@ExtendWith(OutputCaptureExtension.class)
class RetailCustomerControllerPartyIdTest {

	private static final String FORM_VIEW = "custodian/retailcustomers/form";

	@Autowired private MockMvc mockMvc;
	@Autowired private RetailCustomerRepository repository;
	@Autowired private CustodianIdGenerator ids;

	@Test
	void createRequiresAPartyIdForACustomer() throws Exception {
		long before = repository.count();

		mockMvc.perform(create("pid-blank", " "))
				.andExpect(status().isOk())
				.andExpect(view().name(FORM_VIEW))
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "partyId"));
		mockMvc.perform(create("pid-missing", null))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "partyId"));

		assertThat(repository.count()).isEqualTo(before);
	}

	@Test
	void createDerivesTheIdFromThePartyId() throws Exception {
		mockMvc.perform(create("pid-derive", " 4800000000999 "))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));

		UUID expected = ids.retailCustomerId("4800000000999");
		assertThat(repository.findById(expected)).hasValueSatisfying(saved -> assertThat(saved)
				.extracting(RetailCustomerEntity::getPartyId, RetailCustomerEntity::getUsername)
				.containsExactly("4800000000999", "pid-derive"));
	}

	@Test
	void anAdministratorIsKeyedByItsUsername() throws Exception {
		mockMvc.perform(create("pid-admin", null, RetailCustomerEntity.ROLE_CUSTODIAN))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));

		assertThat(repository.findById(ids.retailCustomerId("user:pid-admin")))
				.hasValueSatisfying(saved -> assertThat(saved.getPartyId()).isEqualTo("user:pid-admin"));
	}

	@Test
	void aBillingPartyIdStartingWithUserIsRejected() throws Exception {
		mockMvc.perform(create("pid-prefix", "USER:someone"))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "partyId"));

		assertThat(repository.findByUsername("pid-prefix")).isEmpty();
	}

	@Test
	void aTooLongUsernameIsAUsernameError() throws Exception {
		MvcResult result = mockMvc.perform(create("u".repeat(31), null, RetailCustomerEntity.ROLE_CUSTODIAN))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "username"))
				.andReturn();

		assertThat(errorsOf(result).getFieldErrorCount("partyId")).isZero();
	}

	/** The length is checked on the username as stored, after its invisible characters are removed (round 2). */
	@Test
	void aUsernameTooShortOnceCleanedIsAUsernameError() throws Exception {
		// A pasted non-breaking space: String.trim() keeps it, so "bob " looked like 4 characters
		mockMvc.perform(create("bob ", "4800000000111"))
				.andExpect(status().isOk())
				.andExpect(view().name(FORM_VIEW))
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "username"));

		assertThat(repository.findById(ids.retailCustomerId("4800000000111"))).isEmpty();
	}

	@Test
	void aUsernameOfInvisibleCharactersOnlyIsRequired() throws Exception {
		// Four zero-width spaces: not blank to String.isBlank(), empty once cleaned
		MvcResult result = mockMvc.perform(create("​​​​", "4800000000112"))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "username"))
				.andReturn();

		assertThat(errorsOf(result).getFieldError("username").getDefaultMessage()).isEqualTo("Username is required");
		assertThat(repository.findById(ids.retailCustomerId("4800000000112"))).isEmpty();
	}

	/** Edit stores the username as create does, so a pasted "jsmith " can still log in (round 2, pre-existing). */
	@Test
	void editStoresTheCleanedUsername() throws Exception {
		mockMvc.perform(create("pid-clean", "4800000000113"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));
		UUID id = ids.retailCustomerId("4800000000113");

		mockMvc.perform(update(id, "u".repeat(30) + " ", RetailCustomerEntity.ROLE_USER))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));

		assertThat(repository.findById(id))
				.hasValueSatisfying(saved -> assertThat(saved.getUsername()).isEqualTo("u".repeat(30)));
	}

	@Test
	void aDuplicatePartyIdIsRefusedWithoutNamingIt(CapturedOutput output) throws Exception {
		mockMvc.perform(create("pid-dup-1", "4800000000777"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));

		MvcResult second = mockMvc.perform(create("pid-dup-2", "4800000000777"))
				.andExpect(status().isOk())
				.andExpect(view().name(FORM_VIEW))
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "partyId"))
				.andReturn();

		assertThat(errorsOf(second).getFieldError("partyId").getDefaultMessage()).doesNotContain("4800000000777");
		assertThat(output.getAll()).doesNotContain("4800000000777");
		assertThat(repository.findByUsername("pid-dup-2")).isEmpty();
	}

	/** Focus item 5 end to end: a pasted id with invisible characters around it is the same customer (M5). */
	@Test
	void aPastedPartyIdWithUnicodeSpaceFindsTheExistingCustomer() throws Exception {
		mockMvc.perform(create("pid-paste-1", "4800000000666"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));

		mockMvc.perform(create("pid-paste-2", " 4800000000666﻿"))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "partyId"));

		assertThat(repository.findByUsername("pid-paste-2")).isEmpty();
	}

	@Test
	void aPartyIdWithASpaceInsideIsRefusedWithoutNamingIt(CapturedOutput output) throws Exception {
		MvcResult result = mockMvc.perform(create("pid-inner", "4800000 000555"))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "partyId"))
				.andReturn();

		assertThat(errorsOf(result).getFieldError("partyId").getDefaultMessage())
				.contains("space")
				.doesNotContain("000555");
		assertThat(output.getAll()).doesNotContain("000555");
		assertThat(repository.findByUsername("pid-inner")).isEmpty();
	}

	/** A customer is keyed by its billing party id, an account by its username: the role cannot cross over (M3). */
	@Test
	void editCannotTurnACustomerIntoAnAccountOrBack() throws Exception {
		mockMvc.perform(create("pid-role-c", "4800000000444"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));
		mockMvc.perform(create("pid-role-a", null, RetailCustomerEntity.ROLE_CUSTODIAN))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));
		UUID customerId = ids.retailCustomerId("4800000000444");
		UUID accountId = ids.retailCustomerId("user:pid-role-a");

		mockMvc.perform(update(customerId, "pid-role-c", RetailCustomerEntity.ROLE_CUSTODIAN))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "role"));
		mockMvc.perform(update(accountId, "pid-role-a", RetailCustomerEntity.ROLE_USER))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "role"));

		assertThat(new String[] {repository.findById(customerId).orElseThrow().getRole(),
				repository.findById(accountId).orElseThrow().getRole()})
				.containsExactly(RetailCustomerEntity.ROLE_USER, RetailCustomerEntity.ROLE_CUSTODIAN);
	}

	/** Renaming to a username another row holds is a form error, not a 500 (PR #378 review, pre-existing). */
	@Test
	void editToATakenUsernameIsAUsernameErrorWithoutTheDatabaseMessage(CapturedOutput output) throws Exception {
		mockMvc.perform(create("pid-taken-a", "4800000000333"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));
		mockMvc.perform(create("pid-taken-b", "4800000000222"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));
		UUID id = ids.retailCustomerId("4800000000333");

		MvcResult result = mockMvc.perform(update(id, "pid-taken-b", RetailCustomerEntity.ROLE_USER))
				.andExpect(status().isOk())
				.andExpect(view().name(FORM_VIEW))
				.andExpect(model().attributeHasFieldErrors("retailCustomer", "username"))
				.andReturn();

		assertThat(errorsOf(result).getFieldError("username").getDefaultMessage())
				.isEqualTo("That username is already taken");
		// The database's constraint message names the duplicate value: it must not reach the log (round 2)
		assertThat(output.getAll()).doesNotContain("4800000000333").doesNotContain("pid-taken-b")
				.doesNotContain("Unique index");
		assertThat(repository.findById(id))
				.hasValueSatisfying(saved -> assertThat(saved.getUsername()).isEqualTo("pid-taken-a"));
	}

	@Test
	void editIgnoresASubmittedPartyId() throws Exception {
		mockMvc.perform(create("pid-edit", "4800000000888"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));
		UUID id = ids.retailCustomerId("4800000000888");

		mockMvc.perform(post("/custodian/retailcustomers/" + id + "/update").with(csrf())
						.param("partyId", "other")
						.param("id", UUID.randomUUID().toString())
						.param("username", "pid-edit-renamed")
						.param("firstName", "Edit")
						.param("lastName", "Customer"))
				.andExpect(redirectedUrl("/custodian/retailcustomers"));

		assertThat(repository.findById(id)).hasValueSatisfying(saved -> assertThat(saved)
				.extracting(RetailCustomerEntity::getPartyId, RetailCustomerEntity::getUsername)
				.containsExactly("4800000000888", "pid-edit-renamed"));
	}

	@Test
	void aNonUuidRetailCustomerPathSegmentIs400() throws Exception {
		// A 48-bit number, not a UUID: the old Long form of the id (#368)
		mockMvc.perform(post("/custodian/retailcustomers/169482659385044/delete").with(csrf()))
				.andExpect(status().isBadRequest());
	}

	private static MockHttpServletRequestBuilder create(String username, String partyId) {
		return create(username, partyId, RetailCustomerEntity.ROLE_USER);
	}

	private static MockHttpServletRequestBuilder create(String username, String partyId, String role) {
		MockHttpServletRequestBuilder request = post("/custodian/retailcustomers/create").with(csrf())
				.param("username", username)
				.param("password", "Secret-123")
				.param("firstName", "Party")
				.param("lastName", "Customer")
				.param("role", role);
		return partyId == null ? request : request.param("partyId", partyId);
	}

	private static MockHttpServletRequestBuilder update(UUID id, String username, String role) {
		return post("/custodian/retailcustomers/" + id + "/update").with(csrf())
				.param("username", username)
				.param("firstName", "Party")
				.param("lastName", "Customer")
				.param("role", role);
	}

	private static BindingResult errorsOf(MvcResult result) {
		return (BindingResult) result.getModelAndView().getModel()
				.get(BindingResult.MODEL_KEY_PREFIX + "retailCustomer");
	}
}
