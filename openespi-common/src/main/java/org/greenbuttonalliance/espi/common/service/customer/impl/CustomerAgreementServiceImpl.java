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

package org.greenbuttonalliance.espi.common.service.customer.impl;

import lombok.RequiredArgsConstructor;
import org.greenbuttonalliance.espi.common.domain.customer.entity.CustomerAgreementEntity;
import org.greenbuttonalliance.espi.common.repositories.customer.CustomerAgreementRepository;
import org.greenbuttonalliance.espi.common.service.customer.CustomerAgreementService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Service implementation for CustomerAgreement management.
 *
 * Provides business logic for customer agreement operations including contract terms,
 * service agreements, and agreement lifecycle management.
 * Per Phase 24 guidelines, only ID-based operations on indexed fields are supported.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class CustomerAgreementServiceImpl implements CustomerAgreementService {

    private final CustomerAgreementRepository customerAgreementRepository;

    @Override
    @Transactional(readOnly = true)
    public List<CustomerAgreementEntity> findAll() {
        return customerAgreementRepository.findAll();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CustomerAgreementEntity> findById(UUID id) {
        return customerAgreementRepository.findById(id);
    }

    @Override
    public CustomerAgreementEntity save(CustomerAgreementEntity customerAgreement) {
        // #372: the creator derives the id (CustodianIdGenerator.customerAgreementId, qualified by its supplier)
        if (customerAgreement.getId() == null) {
            throw new IllegalArgumentException(
                    "CustomerAgreement id is required: derive it with CustodianIdGenerator (#372)");
        }
        return customerAgreementRepository.save(customerAgreement);
    }

    @Override
    public void deleteById(UUID id) {
        customerAgreementRepository.deleteById(id);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsById(UUID id) {
        return customerAgreementRepository.existsById(id);
    }

    @Override
    @Transactional(readOnly = true)
    public long count() {
        return customerAgreementRepository.count();
    }
}
