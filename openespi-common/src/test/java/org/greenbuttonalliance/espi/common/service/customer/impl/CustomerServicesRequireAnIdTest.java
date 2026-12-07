/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.common.service.customer.impl;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.greenbuttonalliance.espi.common.domain.customer.entity.CustomerAccountEntity;
import org.greenbuttonalliance.espi.common.domain.customer.entity.CustomerAgreementEntity;
import org.greenbuttonalliance.espi.common.domain.customer.entity.CustomerEntity;
import org.greenbuttonalliance.espi.common.domain.customer.entity.EndDeviceEntity;
import org.greenbuttonalliance.espi.common.domain.customer.entity.MeterEntity;
import org.greenbuttonalliance.espi.common.domain.customer.entity.ServiceLocationEntity;
import org.greenbuttonalliance.espi.common.repositories.customer.CustomerAccountRepository;
import org.greenbuttonalliance.espi.common.repositories.customer.CustomerAgreementRepository;
import org.greenbuttonalliance.espi.common.repositories.customer.CustomerRepository;
import org.greenbuttonalliance.espi.common.repositories.customer.EndDeviceRepository;
import org.greenbuttonalliance.espi.common.repositories.customer.MeterRepository;
import org.greenbuttonalliance.espi.common.repositories.customer.ServiceLocationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * #372: a customer service never invents an id (random or time-salted). The creator derives it from the resource's
 * business key with CustodianIdGenerator; a new entity without one is refused and nothing is saved.
 */
@ExtendWith(MockitoExtension.class)
class CustomerServicesRequireAnIdTest {

	@Mock private CustomerAccountRepository customerAccountRepository;
	@Mock private CustomerAgreementRepository customerAgreementRepository;
	@Mock private CustomerRepository customerRepository;
	@Mock private EndDeviceRepository endDeviceRepository;
	@Mock private MeterRepository meterRepository;
	@Mock private ServiceLocationRepository serviceLocationRepository;

	@Test
	void aNewEntityWithoutAnIdIsRefused() {
		CustomerAccountEntity account = new CustomerAccountEntity();
		account.setId(null);
		account.setAccountId("acct-1");
		CustomerAgreementEntity agreement = new CustomerAgreementEntity();
		agreement.setId(null);
		agreement.setAgreementId("agr-1");
		CustomerEntity customer = new CustomerEntity();
		customer.setId(null);
		EndDeviceEntity endDevice = new EndDeviceEntity();
		endDevice.setId(null);
		MeterEntity meter = new MeterEntity();
		meter.setId(null);
		meter.setSerialNumber("SN-1");
		ServiceLocationEntity location = new ServiceLocationEntity();
		location.setId(null);

		Map<String, ThrowingCallable> saves = Map.of(
				"CustomerAccount", () -> new CustomerAccountServiceImpl(customerAccountRepository).save(account),
				"CustomerAgreement", () -> new CustomerAgreementServiceImpl(customerAgreementRepository).save(agreement),
				"Customer", () -> new CustomerServiceImpl(customerRepository).save(customer),
				"EndDevice", () -> new EndDeviceServiceImpl(endDeviceRepository).save(endDevice),
				"Meter", () -> new MeterServiceImpl(meterRepository).save(meter),
				"ServiceLocation", () -> new ServiceLocationServiceImpl(serviceLocationRepository).save(location));

		assertThat(saves).allSatisfy((type, save) -> assertThatIllegalArgumentException()
				.isThrownBy(save)
				.withMessage(type + " id is required: derive it with CustodianIdGenerator (#372)"));
		verifyNoInteractions(customerAccountRepository, customerAgreementRepository, customerRepository,
				endDeviceRepository, meterRepository, serviceLocationRepository);
	}
}
