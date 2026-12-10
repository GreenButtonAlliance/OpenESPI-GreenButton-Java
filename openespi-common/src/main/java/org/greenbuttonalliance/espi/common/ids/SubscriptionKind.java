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

package org.greenbuttonalliance.espi.common.ids;

import java.util.Locale;

/**
 * Which of an Authorization's Subscriptions an id is for (#372): the energy data subscription, the customer (FB_51)
 * subscription, the Bulk subscription of a client or registration access token (#202, #251), or the Retail Customer
 * Bulk subscription of a client access token (#202).
 */
public enum SubscriptionKind {
	ENERGY, CUSTOMER, BULK, CUSTOMER_BULK;

	/**
	 * The kind as it appears in the Subscription id's name: {@code energy}, {@code customer}, {@code bulk} or
	 * {@code customer_bulk}.
	 */
	public String key() {
		return name().toLowerCase(Locale.ROOT);
	}
}
