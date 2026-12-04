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

package org.greenbuttonalliance.espi.thirdparty.web.custodian;

import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.greenbuttonalliance.espi.common.service.RetailCustomerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Third Party admin form creates its users through {@link RetailCustomerFactory} (#368): an account keyed by
 * {@code "user:" + username}, its id derived from that key, and a duplicate refused before the save without naming
 * the key.
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class RetailCustomerControllerTest {

	private static final CustodianIdGenerator IDS = new CustodianIdGenerator(new EspiIdProperties(
			"thirdparty.dev.invalid", "dev-only-espi-ids-name-secret-not-for-deployment"));

	@Mock
	private RetailCustomerService service;

	private final PasswordEncoder encoder = new BCryptPasswordEncoder();

	private RetailCustomerController controller;

	@BeforeEach
	void setUp() {
		controller = new RetailCustomerController();
		controller.setService(service);
		controller.setRetailCustomerFactory(new RetailCustomerFactory(IDS));
		controller.setCustomerPasswordEncoder(encoder);
	}

	@Test
	void createKeysTheAccountByItsUsername() {
		RetailCustomerEntity form = form("alice");

		String view = controller.create(form, errors(form));

		ArgumentCaptor<RetailCustomerEntity> saved = ArgumentCaptor.forClass(RetailCustomerEntity.class);
		verify(service).save(saved.capture());
		assertThat(view).isEqualTo("redirect:/custodian/retailcustomers");
		assertThat(saved.getValue())
				.extracting(RetailCustomerEntity::getPartyId, RetailCustomerEntity::getId,
						RetailCustomerEntity::getUsername, RetailCustomerEntity::getFirstName)
				.containsExactly("user:alice", IDS.retailCustomerId("user:alice"), "alice", "Alice");
	}

	@Test
	void createStoresTheBCryptHashOfThePassword() {
		RetailCustomerEntity form = form("alice");

		controller.create(form, errors(form));

		ArgumentCaptor<RetailCustomerEntity> saved = ArgumentCaptor.forClass(RetailCustomerEntity.class);
		verify(service).save(saved.capture());
		assertThat(saved.getValue().getPassword())
				.isNotEqualTo("Secret-123")
				.satisfies(hash -> assertThat(encoder.matches("Secret-123", hash)).isTrue());
	}

	/** The account is built by the factory, so the form's flags must be copied onto it, as on the DC form (M6). */
	@Test
	void createKeepsTheSubmittedEnabledFlag() {
		RetailCustomerEntity form = form("alice");
		form.setEnabled(Boolean.FALSE);

		controller.create(form, errors(form));

		ArgumentCaptor<RetailCustomerEntity> saved = ArgumentCaptor.forClass(RetailCustomerEntity.class);
		verify(service).save(saved.capture());
		assertThat(saved.getValue().getEnabled()).isFalse();
	}

	/** The entity allows 4 to 30 characters: the form says so instead of failing at the save (PR #378 review). */
	@Test
	void aTooLongUsernameIsAUsernameError() {
		RetailCustomerEntity form = form("u".repeat(31));
		BindingResult errors = errors(form);

		new RetailCustomerController.RetailCustomerValidator().validate(form, errors);

		assertThat(errors.getFieldError("username")).isNotNull()
				.satisfies(error -> assertThat(error.getDefaultMessage()).isEqualTo(
						"Username must be between 4 and 30 characters"));
	}

	/** The length is checked on the username as stored, after its invisible characters are removed (round 2). */
	@Test
	void aUsernameTooShortOnceCleanedIsAUsernameError() {
		// A pasted non-breaking space: String.trim() keeps it, so "bob " looked like 4 characters
		RetailCustomerEntity form = form("bob ");
		BindingResult errors = errors(form);

		new RetailCustomerController.RetailCustomerValidator().validate(form, errors);

		assertThat(errors.getFieldError("username")).isNotNull()
				.satisfies(error -> assertThat(error.getDefaultMessage()).isEqualTo(
						"Username must be between 4 and 30 characters"));
	}

	@Test
	void aUsernameOfInvisibleCharactersOnlyIsRequired() {
		// Four zero-width spaces: not blank to String.isBlank(), empty once cleaned
		RetailCustomerEntity form = form("​​​​");
		BindingResult errors = errors(form);

		new RetailCustomerController.RetailCustomerValidator().validate(form, errors);

		assertThat(errors.getFieldError("username")).isNotNull()
				.satisfies(error -> assertThat(error.getDefaultMessage()).isEqualTo("Username is required"));
	}

	/** A failed save re-renders the form with a username error, never the exception's text (PR #378 review). */
	@Test
	void aFailedSaveIsAUsernameErrorWithoutTheExceptionText(CapturedOutput output) {
		when(service.save(any())).thenThrow(
				new org.springframework.dao.DataIntegrityViolationException("Duplicate entry 'user:alice'"));
		RetailCustomerEntity form = form("alice");
		BindingResult errors = errors(form);

		String view = controller.create(form, errors);

		assertThat(view).isEqualTo("retailcustomers/form");
		assertThat(errors.getFieldError("username")).isNotNull()
				.satisfies(error -> assertThat(error.getDefaultMessage()).isEqualTo("That username is already taken"));
		assertThat(output.getAll()).doesNotContain("Duplicate entry");
	}

	@Test
	void aDuplicateAccountIsRefusedBeforeTheSaveWithoutNamingIt(CapturedOutput output) {
		when(service.findById(IDS.retailCustomerId("user:alice"))).thenReturn(form("alice"));
		RetailCustomerEntity form = form("alice");
		BindingResult errors = errors(form);

		String view = controller.create(form, errors);

		verify(service, never()).save(any());
		assertThat(view).isEqualTo("retailcustomers/form");
		assertThat(errors.getFieldError("username")).isNotNull()
				.satisfies(error -> assertThat(error.getDefaultMessage()).doesNotContain("user:"));
		assertThat(output.getAll()).doesNotContain("user:alice");
	}

	private static RetailCustomerEntity form(String username) {
		RetailCustomerEntity form = new RetailCustomerEntity();
		form.setUsername(username);
		form.setPassword("Secret-123");
		form.setFirstName("Alice");
		form.setLastName("Customer");
		form.setRole(RetailCustomerEntity.ROLE_USER);
		return form;
	}

	private static BindingResult errors(RetailCustomerEntity form) {
		return new BeanPropertyBindingResult(form, "retailCustomer");
	}
}
