/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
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
 */

package org.greenbuttonalliance.espi.datacustodian.notification;

/**
 * A notification did not reach the Third Party (#456). The message is a fixed text that is safe to show: it never
 * holds the address or anything the receiver answered.
 */
public class NotificationNotDeliveredException extends RuntimeException {

	NotificationNotDeliveredException(String message) {
		super(message);
	}
}
