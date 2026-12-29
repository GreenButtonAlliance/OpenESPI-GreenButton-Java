/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.web.api;

import org.greenbuttonalliance.espi.datacustodian.web.api.SubscriptionFeedAssembler.Range;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * The four REQ.21.6.2.8 range parameters of the Batch feeds ({@code Batch/Subscription}, {@code Batch/Bulk}): one
 * parser, so both feeds accept and refuse the same values.
 */
final class EspiRangeParameters {

	/** {@code YYYY-MM-DDThh:mm:ss[.fraction]Z}: UTC, ending with Z and nothing after it. */
	private static final Pattern UTC_TIMESTAMP =
			Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z");

	private EspiRangeParameters() {
	}

	/**
	 * The request's range; each value may be null.
	 *
	 * @throws EspiBadRequestException (400) for a value that is not a UTC timestamp ending in {@code Z}, or a
	 *                                 {@code -min} after its {@code -max}
	 */
	static Range parse(String publishedMin, String publishedMax, String updatedMin, String updatedMax) {
		Range range = new Range(utc("published-min", publishedMin), utc("published-max", publishedMax),
				utc("updated-min", updatedMin), utc("updated-max", updatedMax));
		if (reversed(range.publishedMin(), range.publishedMax()) || reversed(range.updatedMin(), range.updatedMax())) {
			throw new EspiBadRequestException("A -min query parameter is after its -max");
		}
		return range;
	}

	private static boolean reversed(Instant min, Instant max) {
		return min != null && max != null && min.isAfter(max);
	}

	/**
	 * A query timestamp: a GBA timestamp that is not epoch seconds is UTC and ends with {@code Z}, with nothing
	 * after it ({@code 2026-11-01T00:00:00Z}, optionally with fractional seconds). A value without {@code Z}, or
	 * with an offset such as {@code +00:00}, is a 400.
	 */
	private static Instant utc(String name, String value) {
		if (value == null) {
			return null;
		}
		if (!UTC_TIMESTAMP.matcher(value).matches()) {
			throw new EspiBadRequestException(name + " must be a UTC timestamp ending in Z, e.g. 2026-11-01T00:00:00Z");
		}
		try {
			return Instant.parse(value);
		} catch (DateTimeParseException ex) {
			throw new EspiBadRequestException(name + " is not a valid timestamp");
		}
	}
}
