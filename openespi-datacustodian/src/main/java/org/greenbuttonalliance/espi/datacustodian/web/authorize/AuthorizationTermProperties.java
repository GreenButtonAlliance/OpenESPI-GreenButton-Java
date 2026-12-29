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

package org.greenbuttonalliance.espi.datacustodian.web.authorize;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Period;
import java.util.List;

/**
 * The terms the consent screen offers the customer for a grant (#415).
 *
 * @param terms             the periods offered, in order (default {@code P1M, P3M, P1Y, P2Y})
 * @param defaultTerm       the period pre-selected when the Third Party states no preferred end
 *                          (default {@code P1Y})
 * @param noEndTermEnabled  whether a grant with no end is offered (default {@code false}); "no end"
 *                          is a chosen term (an {@code authorizedPeriod} duration of {@code 0}), not a
 *                          missing one
 */
@ConfigurationProperties("espi.authorization")
public record AuthorizationTermProperties(
		@DefaultValue({"P1M", "P3M", "P1Y", "P2Y"}) List<Period> terms,
		@DefaultValue("P1Y") Period defaultTerm,
		@DefaultValue("false") boolean noEndTermEnabled
) {

	/** The shipped defaults, for code that builds the service without Spring. */
	public static AuthorizationTermProperties defaults() {
		return new AuthorizationTermProperties(
				List.of(Period.ofMonths(1), Period.ofMonths(3), Period.ofYears(1), Period.ofYears(2)),
				Period.ofYears(1), false);
	}
}
