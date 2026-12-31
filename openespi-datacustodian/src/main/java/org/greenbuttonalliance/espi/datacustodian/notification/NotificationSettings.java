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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.http.client.InetAddressFilter;
import org.springframework.stereotype.Component;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * Which addresses a notification may be sent to (#456): every outside address, and the internal networks the utility
 * lists in {@code espi.datacustodian.notification.allowed-networks} (comma-separated IP addresses or CIDR blocks,
 * empty by default). A Third Party chooses its notification address, so an internal one is refused unless listed.
 *
 * <p>The DC refuses to start on an entry it cannot take literally. Spring's own parser is not strict enough: it
 * accepts {@code 10.0.0}. A {@code /0} block is refused too, because it would switch the protection off.</p>
 */
@Component
public class NotificationSettings {

	static final String NETWORKS_PROPERTY = "espi.datacustodian.notification.allowed-networks";
	static final String NETWORKS_ENV_VAR = "ESPI_DATACUSTODIAN_NOTIFICATION_ALLOWED_NETWORKS";

	/** Four decimal parts; {@link InetAddress#ofLiteral} also takes the short forms, such as {@code 10.1}. */
	private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
	private static final Pattern PREFIX_LENGTH = Pattern.compile("[1-9]\\d{0,2}");

	private final InetAddressFilter addressFilter;

	public NotificationSettings(@Value("${" + NETWORKS_PROPERTY + ":}") String allowedNetworks) {
		this.addressFilter = allowedNetworks.isBlank()
				? InetAddressFilter.externalAddresses()
				: InetAddressFilter.externalAddresses().or(Arrays.stream(allowedNetworks.split(",", -1))
						.map(String::strip)
						.map(NotificationSettings::requireNetwork)
						.toArray(String[]::new));
	}

	/** Matches the addresses a notification may be sent to. */
	public InetAddressFilter addressFilter() {
		return addressFilter;
	}

	private static String requireNetwork(String entry) {
		int slash = entry.indexOf('/');
		String address = slash < 0 ? entry : entry.substring(0, slash);
		int bits = addressBits(address);
		boolean valid = bits > 0 && (slash < 0 || isPrefixLength(entry.substring(slash + 1), bits));
		if (!valid) {
			throw new IllegalStateException(NETWORKS_PROPERTY + " has an entry that is not an IP address or a CIDR"
					+ " block of at least /1: '" + entry + "' (set " + NETWORKS_ENV_VAR
					+ " to a comma-separated list such as 10.20.30.0/24, or leave it empty)");
		}
		return entry;
	}

	/** 32 or 128, or 0 when it is not a complete address. An IPv4-mapped IPv6 address is not accepted. */
	private static int addressBits(String address) {
		boolean ipv4 = IPV4.matcher(address).matches();
		if (!ipv4 && (address.indexOf(':') < 0 || address.indexOf('%') >= 0 || address.indexOf('[') >= 0)) {
			return 0;
		}
		try {
			boolean ipv6 = InetAddress.ofLiteral(address) instanceof Inet6Address;
			return ipv4 ? 32 : ipv6 ? 128 : 0;
		}
		catch (IllegalArgumentException e) {
			return 0;
		}
	}

	private static boolean isPrefixLength(String text, int max) {
		return PREFIX_LENGTH.matcher(text).matches() && Integer.parseInt(text) <= max;
	}
}
