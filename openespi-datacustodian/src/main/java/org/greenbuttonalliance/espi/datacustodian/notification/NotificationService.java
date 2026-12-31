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

package org.greenbuttonalliance.espi.datacustodian.notification;

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.springframework.stereotype.Service;

import javax.xml.datatype.XMLGregorianCalendar;
import java.util.List;

@Service
public interface NotificationService {
	void notify(SubscriptionEntity subscription, XMLGregorianCalendar startDate,
			XMLGregorianCalendar endDate);

	void notify(RetailCustomerEntity retailCustomer, XMLGregorianCalendar startDate,
			XMLGregorianCalendar endDate);

	void notifyAllNeed();

	void notify(ApplicationInformationEntity applicationInformation, Long bulkId);

	/**
	 * Send an ad-hoc ESPI {@code BatchList} of resource URLs to a Third Party notification endpoint,
	 * <strong>synchronously</strong> (#177). Unlike the fire-and-forget {@code notify(...)} methods,
	 * this surfaces failures to the caller so an admin UI can report success/error.
	 *
	 * @param thirdPartyNotificationUri the Third Party endpoint to POST the BatchList to
	 * @param resourceUris              the resource URLs to include; blank entries are ignored
	 * @throws IllegalArgumentException if the URI is blank or no usable resource URL is supplied
	 * @throws NotificationNotDeliveredException if the address is refused (#456) or does not answer with a 2xx status;
	 *                                           its message is safe to show
	 */
	void notifyBatchList(String thirdPartyNotificationUri, List<String> resourceUris);

}
