/*
 * Copyright 2025 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.common.scope;

/**
 * The ESPI resources whose access is gated by OAuth Function Blocks (#187).
 *
 * <p>The resource-identity half of {@link ResourceFbPolicy}: each constant names a resource the Data
 * Custodian serves (usage from {@code espi.xsd}, customer from {@code customer.xsd}), and the policy maps
 * it to the FB rule that authorizes it. The endpoint gates and the choice of {@code rel="related"} links
 * refer to a resource by this one name, so the two cannot diverge.</p>
 *
 * <p>Only resources are listed. Deliberately absent:</p>
 * <ul>
 *   <li>{@code ApplicationInformation}, {@code Authorization}: OAuth metadata, not FB scoped;</li>
 *   <li>{@code Subscription}, {@code Batch}: REST API access mappings, gated as path rules
 *       ({@link ResourceFbPolicy#usageSubscription}, {@link ResourceFbPolicy#customerSubscription});</li>
 *   <li>{@code IntervalReading}: part of an {@link #INTERVAL_BLOCK}, with no id of its own.</li>
 * </ul>
 */
public enum EspiResource {

	// === Usage (espi.xsd) =========================================================================

	USAGE_POINT("UsagePoint"),
	METER_READING("MeterReading"),
	READING_TYPE("ReadingType"),
	INTERVAL_BLOCK("IntervalBlock"),
	USAGE_SUMMARY("UsageSummary"),
	ELECTRIC_POWER_QUALITY_SUMMARY("ElectricPowerQualitySummary"),

	/**
	 * The time zone parameters, in both the usage and the customer feeds. It has no Function Block of its
	 * own (a Third Party needs it to read the UTC timestamps), so it follows the usage data rule.
	 */
	LOCAL_TIME_PARAMETERS("LocalTimeParameters"),

	/** Usage ProgramIdMappings: no entity or endpoint until #168; refused until its FB rule is defined. */
	PROGRAM_ID_MAPPINGS("ProgramIdMappings"),

	// === Customer (customer.xsd): FB_51 and the resource's own FB =================================

	CUSTOMER("Customer"),                              // FB_54
	CUSTOMER_ACCOUNT("CustomerAccount"),               // FB_56
	CUSTOMER_AGREEMENT("CustomerAgreement"),           // FB_57
	SERVICE_LOCATION("ServiceLocation"),               // FB_58
	SERVICE_SUPPLIER("ServiceSupplier"),               // FB_59
	METER("Meter"),                                    // FB_60
	END_DEVICE("EndDevice"),                           // FB_61
	PROGRAM_DATE_ID_MAPPINGS("ProgramDateIdMappings"), // FB_62
	/** The billing statement, REQ.21.4.3.1.1.10; its parent is the Customer (#358). */
	STATEMENT("Statement");                            // FB_71

	private final String pathName;

	EspiResource(String pathName) {
		this.pathName = pathName;
	}

	/** @return the resource's name in a URI path and in an Atom link type, e.g. {@code MeterReading} */
	public String pathName() {
		return pathName;
	}
}
