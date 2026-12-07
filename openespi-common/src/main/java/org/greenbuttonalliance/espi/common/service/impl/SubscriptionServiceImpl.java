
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

package org.greenbuttonalliance.espi.common.service.impl;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.SubscriptionRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.service.ApplicationInformationService;
import org.greenbuttonalliance.espi.common.service.RetailCustomerService;
import org.greenbuttonalliance.espi.common.service.SubscriptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@Transactional(rollbackFor = { jakarta.xml.bind.JAXBException.class }, noRollbackFor = {
		jakarta.persistence.NoResultException.class,
		org.springframework.dao.EmptyResultDataAccessException.class })
public class SubscriptionServiceImpl implements SubscriptionService {

	private final Log logger = LogFactory.getLog(getClass());

	@Autowired
	private SubscriptionRepository subscriptionRepository;

	@Autowired
	private UsagePointRepository usagePointRepository;

	@Autowired
	private ApplicationInformationService applicationInformationService;

	//@Lazy // Added to break the circular dependency
	@Autowired
	private RetailCustomerService retailCustomerService;

	// #372: createSubscription (a time-salted id, no caller) was removed; the back-channel provisions Subscriptions
	// (SubscriptionProvisioningServiceImpl) with ids derived from their Authorization

	@Override
	public SubscriptionEntity findByHashedId(String hashedId) {
		return subscriptionRepository.findByHashedId(hashedId).orElse(null);
	}

	@Override
	public void setRepository(SubscriptionRepository subscriptionRepository) {
		this.subscriptionRepository = subscriptionRepository;
	}

	@Override
	public SubscriptionEntity save(SubscriptionEntity subscription) {
		return subscriptionRepository.save(subscription);
	}

	@Override
	public SubscriptionEntity findById(UUID subscriptionId) {
		return subscriptionRepository.findById(subscriptionId).orElse(null);
	}

	@Override
	public List<UUID> findUsagePointIds(UUID subscriptionId) {
		List<UUID> result = new ArrayList<UUID>();
		SubscriptionEntity subscription = findById(subscriptionId);
		if (subscription != null && subscription.getUsagePoints() != null) {
			for (UsagePointEntity up : subscription.getUsagePoints()) {
				result.add(up.getId());
			}
		}
		return result;
	}

	@Override
	public List<SubscriptionEntity> findByAuthorizationId(UUID id) {
		return subscriptionRepository.findByAuthorization_Id(id);
	}

	@Override
	public SubscriptionEntity addUsagePoint(SubscriptionEntity subscription,
			UsagePointEntity usagePoint) {
		if (subscription.getUsagePoints() == null) {
			subscription.setUsagePoints(new ArrayList<UsagePointEntity>());
		}
		subscription.getUsagePoints().add(usagePoint);
		logger.info("Added usage point " + usagePoint.getId() + " to subscription " + subscription.getId());
		return subscription;
	}

	@Override
	public UUID findRetailCustomerId(UUID subscriptionId, UUID usagePointId) {
		UUID result = null;
		SubscriptionEntity subscription = findById(subscriptionId);
		if (subscription != null && subscription.getRetailCustomer() != null) {
			result = subscription.getRetailCustomer().getId();
			if (result == null) {
				// we have a subscription that is based upon client credentials
				// now we must find the actual retail customer associated with
				// this particular usagePoint
				UsagePointEntity usagePoint = usagePointRepository.findById(usagePointId).orElse(null);
				if (usagePoint != null && usagePoint.getRetailCustomer() != null) {
					result = usagePoint.getRetailCustomer().getId();
				}
			}
		}
		return result;
	}


}
