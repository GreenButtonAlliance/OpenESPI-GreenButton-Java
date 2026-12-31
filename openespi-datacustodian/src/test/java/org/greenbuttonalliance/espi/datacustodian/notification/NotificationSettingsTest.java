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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.http.client.InetAddressFilter;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.net.InetAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

@DisplayName("The internal networks a notification may reach (#456)")
class NotificationSettingsTest {

	@ParameterizedTest
	@DisplayName("nothing listed: every internal and special-purpose address is refused")
	@ValueSource(strings = {
			"127.0.0.1", "127.255.255.254", "::1", "0.0.0.0", "::",
			"10.1.2.3", "172.16.0.1", "172.31.5.10", "192.168.1.1", "fc00::1", "fd12:3456::1",
			"169.254.1.1", "fe80::1", "100.64.0.1", "224.0.0.1", "ff02::1", "255.255.255.255",
			// AWS: instance metadata over IPv4 and IPv6, and the container credentials
			"169.254.169.254", "fd00:ec2::254", "169.254.170.2",
			// The metadata address written as IPv4-mapped IPv6, and behind NAT64
			"::ffff:169.254.169.254", "64:ff9b::a9fe:a9fe"})
	void refusesInternalAddressesByDefault(String address) throws Exception {
		assertThat(allows("", address)).isFalse();
	}

	@ParameterizedTest
	@DisplayName("nothing listed: an outside address is allowed")
	@ValueSource(strings = {"8.8.8.8", "104.16.0.1", "172.32.0.1", "2606:4700::1111"})
	void allowsOutsideAddresses(String address) throws Exception {
		assertThat(allows("", address)).isTrue();
	}

	@ParameterizedTest
	@DisplayName("a listed network is allowed, and only that one")
	@CsvSource(delimiter = '|', value = {
			"10.20.30.0/24             | 10.20.30.40  | true",
			"10.20.30.0/24             | 10.20.31.1   | false",
			"10.20.30.0/24             | 127.0.0.1    | false",
			"10.20.30.0/24             | 8.8.8.8      | true",
			"10.1.2.3                  | 10.1.2.3     | true",
			"10.1.2.3                  | 10.1.2.4     | false",
			"127.0.0.0/8,::1/128       | 127.0.0.1    | true",
			"127.0.0.0/8,::1/128       | ::1          | true",
			"127.0.0.0/8 , ::1/128     | ::1          | true",
			"127.0.0.0/8,::1/128       | 10.1.2.3     | false",
			"fd12:3456::/32            | fd12:3456::9 | true"})
	void allowsListedNetworks(String networks, String address, boolean allowed) throws Exception {
		assertThat(allows(networks, address)).isEqualTo(allowed);
	}

	@ParameterizedTest
	@DisplayName("startup is refused on an entry that is not a complete address or CIDR block, or that is /0")
	@ValueSource(strings = {
			"10.0.0", "10", "10.0.0.0/33", "::1/129", "10.0.0.0/", "10.0.0.0/-1", "10.0.0.0/8/8", "10.0.0.256",
			"intranet.local", "localhost", "http://10.0.0.1", "[::1]", "fe80::1%1", "::ffff:10.0.0.0/104",
			"0.0.0.0/0", "::/0", "0.0.0.0/00", "10.0.0.0/8,,::1", "10.0.0.0/8,", ","})
	void refusesAnInvalidEntry(String networks) {
		assertThatIllegalStateException().isThrownBy(() -> new NotificationSettings(networks))
				.withMessageContaining("espi.datacustodian.notification.allowed-networks")
				.withMessageContaining("ESPI_DATACUSTODIAN_NOTIFICATION_ALLOWED_NETWORKS");
	}

	@Test
	@DisplayName("a blank setting is the same as an empty one")
	void acceptsABlankSetting() throws Exception {
		assertThat(allows("  ", "10.1.2.3")).isFalse();
	}

	@ParameterizedTest
	@DisplayName("the configuration files: no profile allows no internal address, the dev profiles only this computer")
	@CsvSource({"'', false", "local, true", "dev-mysql, true", "dev-postgresql, true", "test, true"})
	void configurationFiles(String profile, boolean loopbackAllowed) {
		new ApplicationContextRunner()
				.withInitializer(new ConfigDataApplicationContextInitializer())
				.withPropertyValues("spring.profiles.active=" + profile)
				.withBean(NotificationSettings.class)
				.run(context -> {
					InetAddressFilter filter = context.getBean(NotificationSettings.class).addressFilter();
					assertThat(filter.matches(InetAddress.getByName("127.0.0.1"))).isEqualTo(loopbackAllowed);
					assertThat(filter.matches(InetAddress.getByName("::1"))).isEqualTo(loopbackAllowed);
					assertThat(filter.matches(InetAddress.getByName("10.1.2.3"))).isFalse();
					assertThat(filter.matches(InetAddress.getByName("8.8.8.8"))).isTrue();
				});
	}

	private static boolean allows(String networks, String address) throws Exception {
		return new NotificationSettings(networks).addressFilter().matches(InetAddress.getByName(address));
	}
}
