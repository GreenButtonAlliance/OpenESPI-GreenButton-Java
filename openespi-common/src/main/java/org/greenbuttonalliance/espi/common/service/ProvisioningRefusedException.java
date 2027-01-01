/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.common.service;

/**
 * A provisioning request the Data Custodian refuses for a reason it knows. The message is fixed text that names the
 * field and never a request value, because it is logged and returned to the Authorization Server (#384, #443). Any
 * other {@link IllegalArgumentException} is unexpected, and its message is neither logged nor returned.
 */
public class ProvisioningRefusedException extends IllegalArgumentException {

	/** @param message fixed text; never built from a request value or another exception's message */
	public ProvisioningRefusedException(String message) {
		super(message);
	}
}
