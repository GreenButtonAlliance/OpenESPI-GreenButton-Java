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

import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.greenbuttonalliance.espi.common.service.RetailCustomerService;
import org.greenbuttonalliance.espi.thirdparty.web.BaseController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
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
public class RetailCustomerController extends BaseController {

	/** The entity's {@code @Size} bounds on the username. */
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

	public RetailCustomerService getService() {
		return this.service;
	}

	@InitBinder
	protected void initBinder(WebDataBinder binder) {
		binder.setValidator(new RetailCustomerValidator());
	}

	@RequestMapping(value = "/custodian/retailcustomers", method = RequestMethod.GET)
	public String index(ModelMap model) {
		model.put("customers", service.findAll());

		return "retailcustomers/index";
	}

	@RequestMapping(value = "/custodian/retailcustomers/form", method = RequestMethod.GET)
	public String form(ModelMap model) {
		model.put("retailCustomer", new RetailCustomerEntity());

		return "retailcustomers/form";
	}

	/**
	 * Creates a Third Party user through {@link RetailCustomerFactory} (#368): keyed by {@code "user:" + username},
	 * its id derived from that key, so a duplicate is found before the save. Neither the key nor a database message
	 * is put in a message or a log line.
	 */
	@RequestMapping(value = "/custodian/retailcustomers", method = RequestMethod.POST)
	public String create(
			@ModelAttribute("retailCustomer") @Valid RetailCustomerEntity form,
			BindingResult result) {
		if (result.hasErrors()) {
			return "retailcustomers/form";
		}
		RetailCustomerEntity retailCustomer;
		try {
			retailCustomer = retailCustomerFactory.account(form.getUsername(), form.getFirstName(),
					form.getLastName(), form.getEmail(), form.getRole());
		}
		catch (IllegalArgumentException e) {
			result.rejectValue("username", "username.invalid", "Username is not valid");
			return "retailcustomers/form";
		}
		if (service.findById(retailCustomer.getId()) != null) {
			result.rejectValue("username", "username.duplicate", "That username is already taken");
			return "retailcustomers/form";
		}
		// Store the BCrypt hash, never the submitted cleartext: form login checks the hash, as on the DC form.
		retailCustomer.setPassword(customerPasswordEncoder.encode(form.getPassword()));
		retailCustomer.setEnabled(form.getEnabled() != null ? form.getEnabled() : Boolean.TRUE);
		try {
			service.save(retailCustomer);
			return "redirect:/custodian/retailcustomers";
		}
		catch (DataIntegrityViolationException e) {
			// The key was checked above, so this is the unique username. The exception's message names the
			// constraint's values: never log or show it.
			result.rejectValue("username", "username.duplicate", "That username is already taken");
			return "retailcustomers/form";
		}
	}

	public void setRetailCustomerFactory(RetailCustomerFactory retailCustomerFactory) {
		this.retailCustomerFactory = retailCustomerFactory;
	}

	public void setCustomerPasswordEncoder(PasswordEncoder customerPasswordEncoder) {
		this.customerPasswordEncoder = customerPasswordEncoder;
	}

	@RequestMapping(value = "/custodian/retailcustomers/{retailCustomerId}", method = RequestMethod.GET)
	public String show(@PathVariable UUID retailCustomerId, ModelMap model) {
		RetailCustomerEntity retailCustomer = service.findById(retailCustomerId);
		model.put("retailCustomer", retailCustomer);
		return "/custodian/retailcustomers/show";
	}

	public static class RetailCustomerValidator implements Validator {

		public boolean supports(@SuppressWarnings("rawtypes") Class clazz) {
			return RetailCustomerEntity.class.isAssignableFrom(clazz);
		}

		public void validate(Object target, Errors errors) {
			// Required and within the entity's bounds, measured on the username as stored (without its invisible
			// characters at either end), so that a bad username is a form error rather than a failed save (as on
			// the DC form, #368)
			String username = CustodianIdGenerator.normalizePartyId(((RetailCustomerEntity) target).getUsername());
			if (username.isEmpty()) {
				errors.rejectValue("username", "field.required", "Username is required");
			}
			else if (username.length() < USERNAME_MIN || username.length() > USERNAME_MAX) {
				errors.rejectValue("username", "field.size",
						"Username must be between " + USERNAME_MIN + " and " + USERNAME_MAX + " characters");
			}
			ValidationUtils.rejectIfEmptyOrWhitespace(errors, "password",
					"field.required", "Password is required");
			ValidationUtils.rejectIfEmptyOrWhitespace(errors, "firstName",
					"field.required", "First name is required");
			ValidationUtils.rejectIfEmptyOrWhitespace(errors, "lastName",
					"field.required", "Last name is required");
		}
	}
}
