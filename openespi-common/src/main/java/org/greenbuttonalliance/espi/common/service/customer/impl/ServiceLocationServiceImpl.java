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
import org.greenbuttonalliance.espi.common.domain.customer.entity.ServiceLocationEntity;
import org.greenbuttonalliance.espi.common.repositories.customer.ServiceLocationRepository;
import org.greenbuttonalliance.espi.common.service.customer.ServiceLocationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Service implementation for ServiceLocationEntity management.
 * 
 * Provides business logic for real estate location operations.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ServiceLocationServiceImpl implements ServiceLocationService {

    private final ServiceLocationRepository serviceLocationRepository;

    @Override
    @Transactional(readOnly = true)
    public List<ServiceLocationEntity> findAll() {
        return serviceLocationRepository.findAll();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ServiceLocationEntity> findById(UUID id) {
        return serviceLocationRepository.findById(id);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ServiceLocationEntity> findByUuid(String uuid) {
        return serviceLocationRepository.findById(UUID.fromString(uuid));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceLocationEntity> findByOutageBlock(String outageBlock) {
        return serviceLocationRepository.findByOutageBlock(outageBlock);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceLocationEntity> findByType(String type) {
        return serviceLocationRepository.findByType(type);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceLocationEntity> findByGeoInfoReference(String geoInfoReference) {
        return serviceLocationRepository.findByGeoInfoReference(geoInfoReference);
    }

    @Override
    public ServiceLocationEntity save(ServiceLocationEntity serviceLocation) {
        // Generate UUID if not present
        // #372: the creator derives the id from the premise key (CustodianIdGenerator.serviceLocationId)
        if (serviceLocation.getId() == null) {
            throw new IllegalArgumentException(
                    "ServiceLocation id is required: derive it with CustodianIdGenerator (#372)");
        }
        return serviceLocationRepository.save(serviceLocation);
    }

    @Override
    public void deleteById(UUID id) {
        serviceLocationRepository.deleteById(id);
    }

    @Override
    public ServiceLocationEntity markForInspection(UUID id, boolean needsInspection) {
        Optional<ServiceLocationEntity> optionalLocation = serviceLocationRepository.findById(id);
        if (optionalLocation.isPresent()) {
            ServiceLocationEntity location = optionalLocation.get();
            location.setNeedsInspection(needsInspection);
            return serviceLocationRepository.save(location);
        }
        throw new IllegalArgumentException("ServiceLocationEntity not found with id: " + id);
    }

    @Override
    public ServiceLocationEntity updateAccessProblem(UUID id, String accessProblem) {
        Optional<ServiceLocationEntity> optionalLocation = serviceLocationRepository.findById(id);
        if (optionalLocation.isPresent()) {
            ServiceLocationEntity location = optionalLocation.get();
            location.setSiteAccessProblem(accessProblem);
            return serviceLocationRepository.save(location);
        }
        throw new IllegalArgumentException("ServiceLocationEntity not found with id: " + id);
    }

    @Override
    @Transactional(readOnly = true)
    public long countServiceLocationEntitys() {
        return serviceLocationRepository.count();
    }
}