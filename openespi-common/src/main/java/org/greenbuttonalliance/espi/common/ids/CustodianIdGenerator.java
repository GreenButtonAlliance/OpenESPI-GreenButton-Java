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

import org.greenbuttonalliance.espi.common.service.EspiIdGeneratorService;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * UUID v5 ids per the GBA <a href="https://www.greenbuttonalliance.org/generating-persistent-uuids">persistent
 * UUID procedure</a> (#368, #372): a custodian namespace, the v5 UUID of the custodian's domain in the RFC 4122 DNS
 * namespace, and each id built in it from a stable business key. The ids are permanent, repeatable and unique.
 * <p>
 * Every ESPI resource id is {@code v5(custodianNamespace, "<Type>:" + nameSecret + ":" + key)}, one method per
 * resource; the keys are in {@code docs/superpowers/specs/2026-12-05-372-custodian-resource-ids-design.md}. The
 * secret keeps a short key (a party, account or meter number) from being found by hashing every candidate, so it
 * is permanent once ids are published. A key that contains a parent id uses the parent's stored id.
 */
public class CustodianIdGenerator {

	/** RFC 4122 name space for fully qualified domain names. */
	static final UUID DNS_NAMESPACE = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8");

	/** Longest party id accepted, the {@code retail_customers.party_id} column length. */
	public static final int MAX_PARTY_ID_LENGTH = 64;

	/** Longest supplied key accepted, where no stored column needs longer (the spec's 64-character rule). */
	static final int MAX_KEY_LENGTH = 64;

	/** Longest account or agreement number: the {@code account_id} / {@code agreement_id} column length. */
	static final int MAX_ACCOUNT_NUMBER_LENGTH = 256;

	/** Longest Third Party client id: the {@code application_information.client_id} column length. */
	static final int MAX_CLIENT_ID_LENGTH = 255;

	private final UUID custodianNamespace;
	private final String nameSecret;

	public CustodianIdGenerator(EspiIdProperties properties) {
		// EspiIdProperties has already normalized both (trimmed; domain lowercased, no trailing dot)
		this.custodianNamespace = EspiIdGeneratorService.uuid5(DNS_NAMESPACE, properties.custodianDomain());
		this.nameSecret = properties.nameSecret();
	}

	/** The custodian namespace every id of this custodian is built in. */
	public UUID custodianNamespace() {
		return custodianNamespace;
	}

	/**
	 * A party id as it is keyed: without the invisible characters a paste can bring at either end (any Unicode
	 * space, including the non-breaking ones, a control character or a format character such as a byte-order mark
	 * or zero-width space). {@code null} becomes {@code ""}. Nothing inside the id is changed (#368).
	 */
	public static String normalizePartyId(String partyId) {
		if (partyId == null) {
			return "";
		}
		// By code point, not char: a format character above U+FFFF (e.g. U+E0001) is two UTF-16 units
		int start = 0;
		int end = partyId.length();
		while (start < end && isInvisible(partyId.codePointAt(start))) {
			start += Character.charCount(partyId.codePointAt(start));
		}
		while (end > start && isInvisible(partyId.codePointBefore(end))) {
			end -= Character.charCount(partyId.codePointBefore(end));
		}
		return partyId.substring(start, end);
	}

	private static boolean isInvisible(int codePoint) {
		return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
				|| Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.FORMAT;
	}

	/**
	 * The RetailCustomer id for a party id. The party id is normalized with {@link #normalizePartyId}; it is never
	 * logged or put in a message.
	 *
	 * @throws IllegalArgumentException if the party id is blank, longer than {@value #MAX_PARTY_ID_LENGTH}
	 *                                  characters, or has a space, control or format character inside it
	 */
	public UUID retailCustomerId(String partyId) {
		return id("RetailCustomer", requireKey("partyId", partyId));
	}

	/**
	 * A DC Authorization: one per token issuance. The grant key is the AS's correlation id for an
	 * authorization_code grant, or the AS's record id of a client or registration access token (#202, #251).
	 */
	public UUID authorizationId(String grantKey) {
		return id("Authorization", requireKey("grantKey", grantKey));
	}

	/** One of an Authorization's Subscriptions: {@code {Authorization id}:{kind}}. */
	public UUID subscriptionId(UUID authorizationId, SubscriptionKind kind) {
		requireParent("authorizationId", authorizationId);
		if (kind == null) {
			throw new IllegalArgumentException("kind is required");
		}
		return id("Subscription", authorizationId + ":" + kind.key());
	}

	/** A Third Party's registration, by its OAuth {@code client_id}. */
	public UUID applicationInformationId(String clientId) {
		return id("ApplicationInformation", requireKey("clientId", clientId, MAX_CLIENT_ID_LENGTH));
	}

	/** A UsagePoint, by the utility's service point key. */
	public UUID usagePointId(String servicePointKey) {
		return id("UsagePoint", requireKey("servicePointKey", servicePointKey));
	}

	/** A ReadingType, by the utility's reading type key. */
	public UUID readingTypeId(String readingTypeKey) {
		return id("ReadingType", requireKey("readingTypeKey", readingTypeKey));
	}

	/**
	 * A MeterReading: one logical data channel at the service point, {@code {UsagePoint id}:{channel key}}. The
	 * channel key is the meter data management system's; a meter exchange continues the same MeterReading.
	 */
	public UUID meterReadingId(UUID usagePointId, String channelKey) {
		requireParent("usagePointId", usagePointId);
		return id("MeterReading", usagePointId + ":" + requireKey("channelKey", channelKey));
	}

	/** An IntervalBlock: {@code {MeterReading id}:{interval start}}, the start in epoch seconds. */
	public UUID intervalBlockId(UUID meterReadingId, long intervalStart) {
		requireParent("meterReadingId", meterReadingId);
		return id("IntervalBlock", meterReadingId + ":" + intervalStart);
	}

	/**
	 * A UsageSummary: {@code {UsagePoint id}:{series key}:{billing period start}}, the start in epoch seconds. The
	 * series key, supplied by the creator (for example {@code billing} or {@code billing-tariff-a}), keeps summaries
	 * that start together apart. The period's length is not part of the key: it varies with the billing date and
	 * grows while the period is current, and the id must not change with it.
	 */
	public UUID usageSummaryId(UUID usagePointId, String seriesKey, long billingPeriodStart) {
		requireParent("usagePointId", usagePointId);
		return id("UsageSummary", usagePointId + ":" + requireKey("seriesKey", seriesKey) + ":" + billingPeriodStart);
	}

	/**
	 * An ElectricPowerQualitySummary: {@code {UsagePoint id}:{series key}:{summary interval start}}, the start in epoch
	 * seconds. The series key (for example {@code epqs-daily} or {@code epqs-monthly}) keeps summaries that start
	 * together apart; the interval's length is not part of the key.
	 */
	public UUID electricPowerQualitySummaryId(UUID usagePointId, String seriesKey, long summaryIntervalStart) {
		requireParent("usagePointId", usagePointId);
		return id("ElectricPowerQualitySummary",
				usagePointId + ":" + requireKey("seriesKey", seriesKey) + ":" + summaryIntervalStart);
	}

	/** A LocalTimeParameters (TimeConfiguration), by the utility's time configuration key. */
	public UUID localTimeParametersId(String timeConfigurationKey) {
		return id("LocalTimeParameters", requireKey("timeConfigurationKey", timeConfigurationKey));
	}

	/** A Customer, by the utility's customer number. */
	public UUID customerId(String customerNumber) {
		return id("Customer", requireKey("customerNumber", customerNumber));
	}

	/**
	 * A ServiceSupplier, by {@code {scheme}:{number}}: {@code eia:{EIA utility number}} for a US electric utility
	 * or retailer, otherwise a registry id such as {@code mrets:{id}} or {@code utility:{the utility's own code}}.
	 * The scheme keeps numbering systems from colliding.
	 */
	public UUID serviceSupplierId(String supplierKey) {
		String key = requireKey("supplierKey", supplierKey);
		if (!SUPPLIER_KEY.matcher(key).matches()) {
			throw new IllegalArgumentException("supplierKey must be {scheme}:{number}, such as eia:{EIA utility number}");
		}
		return id("ServiceSupplier", key);
	}

	/** A CustomerAccount, qualified by its supplier: {@code {ServiceSupplier id}:{accountId}}. */
	public UUID customerAccountId(UUID serviceSupplierId, String accountId) {
		requireParent("serviceSupplierId", serviceSupplierId);
		return id("CustomerAccount", serviceSupplierId + ":"
				+ requireKey("accountId", accountId, MAX_ACCOUNT_NUMBER_LENGTH));
	}

	/** A CustomerAgreement, qualified by its supplier: {@code {ServiceSupplier id}:{agreementId}}. */
	public UUID customerAgreementId(UUID serviceSupplierId, String agreementId) {
		requireParent("serviceSupplierId", serviceSupplierId);
		return id("CustomerAgreement", serviceSupplierId + ":"
				+ requireKey("agreementId", agreementId, MAX_ACCOUNT_NUMBER_LENGTH));
	}

	/** A ServiceLocation, by the utility's premise or location key. */
	public UUID serviceLocationId(String locationKey) {
		return id("ServiceLocation", requireKey("locationKey", locationKey));
	}

	/** A Meter, by the utility's device or asset id; a swapped meter is a new Meter. */
	public UUID meterId(String deviceId) {
		return id("Meter", requireKey("deviceId", deviceId));
	}

	/** An EndDevice, by the utility's device or asset id; a swapped device is a new EndDevice. */
	public UUID endDeviceId(String deviceId) {
		return id("EndDevice", requireKey("deviceId", deviceId));
	}

	/** A Statement: {@code {CustomerAccount id}:{issue date-time}}, the instant as ISO-8601 UTC. */
	public UUID statementId(UUID customerAccountId, Instant issueDateTime) {
		requireParent("customerAccountId", customerAccountId);
		if (issueDateTime == null) {
			throw new IllegalArgumentException("issueDateTime is required");
		}
		return id("Statement", customerAccountId + ":" + issueDateTime);
	}

	/** A ProgramDateIdMappings, by the utility's mapping key. */
	public UUID programDateIdMappingsId(String mappingKey) {
		return id("ProgramDateIdMappings", requireKey("mappingKey", mappingKey));
	}

	/** A feed's id, from its self href. A feed is not a resource: its id need not repeat, but it is v5. */
	public UUID feedId(String feedHref) {
		if (feedHref == null || feedHref.isBlank()) {
			throw new IllegalArgumentException("feedHref is required");
		}
		return id("Feed", feedHref);
	}

	/**
	 * The Third Party's own Authorization row for one client registration and, for authorization_code, one
	 * principal ({@code null} for client_credentials): key {@code registrationId} or
	 * {@code registrationId:principalName}.
	 */
	public UUID clientAuthorizationId(String registrationId, String principalName) {
		String key = requireKey("registrationId", registrationId);
		if (key.indexOf(':') >= 0) {
			// The separator below: ("reg:alice", null) and ("reg", "alice") must not give one name
			throw new IllegalArgumentException("registrationId must not contain ':'");
		}
		if (principalName != null) {
			key = key + ":" + requireKey("principalName", principalName);
		}
		// Its own <Type>: a Third Party row never shares a name with a DC grant's Authorization
		return id("ClientAuthorization", key);
	}

	private static final Pattern SUPPLIER_KEY = Pattern.compile("[a-z][a-z0-9-]*:\\S+");

	/** The one naming rule (#372): {@code v5(custodianNamespace, "<Type>:" + nameSecret + ":" + key)}. */
	private UUID id(String type, String key) {
		return EspiIdGeneratorService.uuid5(custodianNamespace, type + ":" + nameSecret + ":" + key);
	}

	/**
	 * A key the utility supplies, normalized with {@link #normalizePartyId}. Messages name the field, never the value.
	 *
	 * @throws IllegalArgumentException if blank, longer than {@value #MAX_KEY_LENGTH} characters, or with a
	 *                                  space, control or format character inside
	 */
	private static String requireKey(String field, String value) {
		return requireKey(field, value, MAX_KEY_LENGTH);
	}

	/** As {@link #requireKey(String, String)}, for a key stored in a longer column (at most {@code maxLength}). */
	private static String requireKey(String field, String value, int maxLength) {
		String key = normalizePartyId(value);
		if (key.isEmpty()) {
			throw new IllegalArgumentException(field + " is required");
		}
		if (key.codePointCount(0, key.length()) > maxLength) {
			throw new IllegalArgumentException(field + " is longer than " + maxLength + " characters");
		}
		if (key.codePoints().anyMatch(CustodianIdGenerator::isInvisible)) {
			throw new IllegalArgumentException(field + " must not contain a space or a control character");
		}
		return key;
	}

	private static void requireParent(String field, UUID parentId) {
		if (parentId == null) {
			throw new IllegalArgumentException(field + " is required");
		}
	}
}
