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
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.greenbuttonalliance.espi.common.service.RetailCustomerService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.validation.BindingResult;
import org.springframework.validation.Errors;
import org.springframework.validation.ValidationUtils;
import org.springframework.validation.Validator;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;

import java.util.UUID;

@Controller
@PreAuthorize("hasRole('ROLE_CUSTODIAN')")
public class RetailCustomerController {

	/** The bounds of {@code RetailCustomerEntity.username}'s {@code @Size}. */
	private static final int USERNAME_MIN = 4;
	private static final int USERNAME_MAX = 30;

	@Autowired
	private RetailCustomerService service;

	@Autowired
	private RetailCustomerFactory retailCustomerFactory;

	@Autowired
	private PasswordEncoder customerPasswordEncoder;

	public void setService(RetailCustomerService service) {
		this.service = service;
	}

	public void setCustomerPasswordEncoder(PasswordEncoder customerPasswordEncoder) {
		this.customerPasswordEncoder = customerPasswordEncoder;
	}

	@InitBinder
	protected void initBinder(WebDataBinder binder) {
		binder.setValidator(new RetailCustomerValidator());
	}

	@GetMapping("/custodian/retailcustomers")
	public String index(ModelMap model) {
		model.put("customers", service.findAll());

		return "custodian/retailcustomers/index";
	}

	@GetMapping("/custodian/retailcustomers/form")
	public String form(ModelMap model) {
		model.put("retailCustomer", new RetailCustomerEntity());
		model.put("formAction", "/custodian/retailcustomers/create");
		model.put("editMode", false);

		return "custodian/retailcustomers/form";
	}

	/**
	 * Creates a RetailCustomer through {@link RetailCustomerFactory} (#368): a customer ({@code ROLE_USER}) is keyed
	 * by the billing party id the admin enters, any other account by {@code "user:" + username}. The id is derived
	 * from that key, so a duplicate is found before the save. Neither the party id nor a database message is ever
	 * put in a message or a log line.
	 */
	@PostMapping("/custodian/retailcustomers/create")
	public String create(
			@ModelAttribute("retailCustomer") @Valid RetailCustomerEntity form,
			BindingResult result,
			@RequestParam(name = "partyId", required = false) String partyId,
			ModelMap model) {
		boolean customer = isCustomer(form.getRole());
		if (customer && (partyId == null || partyId.isBlank())) {
			result.rejectValue("partyId", "field.required", "Billing party id is required for a customer");
		}
		if (result.hasErrors()) {
			return createForm(model, partyId);
		}

		RetailCustomerEntity retailCustomer;
		try {
			retailCustomer = customer
					? retailCustomerFactory.customer(partyId, form.getUsername(), form.getFirstName(),
							form.getLastName(), form.getEmail())
					: retailCustomerFactory.account(form.getUsername(), form.getFirstName(), form.getLastName(),
							form.getEmail(), form.getRole());
		}
		catch (IllegalArgumentException e) {
			result.rejectValue(customer ? "partyId" : "username", "partyId.invalid", customer
					? "Billing party id must be at most 64 characters, must not contain a space or a control"
							+ " character, and must not start with \"user:\""
					: "Username is not valid");
			return createForm(model, partyId);
		}
		if (service.findById(retailCustomer.getId()) != null) {
			if (customer) {
				result.rejectValue("partyId", "partyId.duplicate", "A customer with that billing party id already exists");
			}
			else {
				result.rejectValue("username", "username.duplicate", "That username is already taken");
			}
			return createForm(model, partyId);
		}

		// BCrypt-hash the raw password before persistence; the form submits cleartext
		// over the (presumed-TLS) admin chain, the DB stores the bcrypt hash.
		retailCustomer.setPassword(customerPasswordEncoder.encode(form.getPassword()));
		retailCustomer.setEnabled(form.getEnabled() != null ? form.getEnabled() : Boolean.TRUE);
		try {
			service.save(retailCustomer);
		}
		catch (DataIntegrityViolationException e) {
			// The party id was checked above, so this is the unique username. The exception's message names the
			// constraint's values: never log or show it.
			result.rejectValue("username", "username.duplicate", "That username is already taken");
			return createForm(model, partyId);
		}
		return "redirect:/custodian/retailcustomers";
	}

	private static boolean isCustomer(String role) {
		return role == null || role.isBlank() || RetailCustomerEntity.ROLE_USER.equals(role);
	}

	private static boolean isAccount(RetailCustomerEntity retailCustomer) {
		return retailCustomer.getPartyId().regionMatches(true, 0, RetailCustomerFactory.ACCOUNT_PARTY_ID_PREFIX, 0,
				RetailCustomerFactory.ACCOUNT_PARTY_ID_PREFIX.length());
	}

	private static String createForm(ModelMap model, String partyId) {
		model.put("formAction", "/custodian/retailcustomers/create");
		model.put("editMode", false);
		model.put("partyId", partyId);
		return "custodian/retailcustomers/form";
	}

	@GetMapping("/custodian/retailcustomers/{retailCustomerId}/edit")
	public String edit(@PathVariable UUID retailCustomerId, ModelMap model) {
		RetailCustomerEntity retailCustomer = service.findById(retailCustomerId);
		if (retailCustomer == null) {
			return "redirect:/custodian/retailcustomers";
		}
		// Never round-trip the stored (hashed) password to the edit form.
		retailCustomer.setPassword(null);
		model.put("retailCustomer", retailCustomer);
		model.put("formAction", "/custodian/retailcustomers/" + retailCustomerId + "/update");
		model.put("editMode", true);
		model.put("partyId", retailCustomer.getPartyId());
		return "custodian/retailcustomers/form";
	}

	/** Updates the editable fields only: the party id and the id never change (#368), whatever the request carries. */
	@PostMapping("/custodian/retailcustomers/{retailCustomerId}/update")
	public String update(@PathVariable UUID retailCustomerId,
			@ModelAttribute("retailCustomer") RetailCustomerEntity form,
			BindingResult result, ModelMap model) {
		RetailCustomerEntity existing = service.findById(retailCustomerId);
		if (existing == null) {
			return "redirect:/custodian/retailcustomers";
		}
		// On edit, password is optional (blank = keep current); the other fields stay required.
		// We validate manually rather than via the create-time @Valid validator.
		rejectIfUsernameInvalid(result, form.getUsername());
		rejectIfBlank(result, "firstName", form.getFirstName(), "First name is required");
		rejectIfBlank(result, "lastName", form.getLastName(), "Last name is required");
		// A customer is keyed by its billing party id, an account by "user:" + username (#368): a role change
		// that crosses between the two would leave the row under the other kind's key.
		if (form.getRole() != null && !form.getRole().isBlank()
				&& isCustomer(form.getRole()) == isAccount(existing)) {
			result.rejectValue("role", "role.crossesKey",
					"A customer cannot become an account or an account a customer: create a new one instead");
		}
		if (result.hasErrors()) {
			model.put("formAction", "/custodian/retailcustomers/" + retailCustomerId + "/update");
			model.put("editMode", true);
			model.put("partyId", existing.getPartyId());
			return "custodian/retailcustomers/form";
		}
		// Cleaned as at create, so a pasted "jsmith " is stored as "jsmith" and can log in
		existing.setUsername(CustodianIdGenerator.normalizePartyId(form.getUsername()));
		existing.setFirstName(form.getFirstName());
		existing.setLastName(form.getLastName());
		if (form.getRole() != null && !form.getRole().isBlank()) {
			existing.setRole(form.getRole());
		}
		// Checkbox bound via th:field renders a hidden field, so a non-null value always arrives;
		// default to enabled if somehow absent.
		existing.setEnabled(form.getEnabled() != null ? form.getEnabled() : Boolean.TRUE);
		if (form.getPassword() != null && !form.getPassword().isBlank()) {
			existing.setPassword(customerPasswordEncoder.encode(form.getPassword()));
		}
		try {
			service.save(existing);
		}
		catch (DataIntegrityViolationException e) {
			// The unique username: the exception's message names the constraint's values, so never log or show it.
			result.rejectValue("username", "username.duplicate", "That username is already taken");
			model.put("formAction", "/custodian/retailcustomers/" + retailCustomerId + "/update");
			model.put("editMode", true);
			model.put("partyId", existing.getPartyId());
			return "custodian/retailcustomers/form";
		}
		return "redirect:/custodian/retailcustomers";
	}

	@PostMapping("/custodian/retailcustomers/{retailCustomerId}/delete")
	public String delete(@PathVariable UUID retailCustomerId, RedirectAttributes redirectAttributes) {
		try {
			service.deleteById(retailCustomerId);
		}
		catch (DataIntegrityViolationException e) {
			// e.g. the customer still has authorizations/usage points referencing it.
			redirectAttributes.addFlashAttribute("message",
					"Cannot delete this customer because other records still reference it.");
		}
		return "redirect:/custodian/retailcustomers";
	}

	private static void rejectIfBlank(BindingResult result, String field, String value, String message) {
		if (value == null || value.isBlank()) {
			result.rejectValue(field, "field.required", message);
		}
	}

	/**
	 * The username is required and within the entity's bounds, checked on the form so that a long username is a
	 * username error: an account's party id is {@code "user:" + username}, and its 64-character limit would otherwise
	 * report it (#368). Both are measured on the username as stored, without its invisible characters at either end.
	 */
	private static void rejectIfUsernameInvalid(Errors errors, String username) {
		String name = CustodianIdGenerator.normalizePartyId(username);
		if (name.isEmpty()) {
			errors.rejectValue("username", "field.required", "Username is required");
		}
		else if (name.length() < USERNAME_MIN || name.length() > USERNAME_MAX) {
			errors.rejectValue("username", "field.size",
					"Username must be between " + USERNAME_MIN + " and " + USERNAME_MAX + " characters");
		}
	}

	@GetMapping("/custodian/retailcustomers/{retailCustomerId}/show")
	public String show(@PathVariable UUID retailCustomerId, ModelMap model) {
		RetailCustomerEntity retailCustomer = service.findById(retailCustomerId);
		model.put("retailCustomer", retailCustomer);
		return "custodian/retailcustomers/show";
	}

	public static class RetailCustomerValidator implements Validator {

		public boolean supports(@SuppressWarnings("rawtypes") Class clazz) {
			return RetailCustomerEntity.class.isAssignableFrom(clazz);
		}

		public void validate(Object target, Errors errors) {
			rejectIfUsernameInvalid(errors, ((RetailCustomerEntity) target).getUsername());
			ValidationUtils.rejectIfEmptyOrWhitespace(errors, "password",
					"field.required", "Password is required");
			ValidationUtils.rejectIfEmptyOrWhitespace(errors, "firstName",
					"field.required", "First name is required");
			ValidationUtils.rejectIfEmptyOrWhitespace(errors, "lastName",
					"field.required", "Last name is required");
		}
	}
}