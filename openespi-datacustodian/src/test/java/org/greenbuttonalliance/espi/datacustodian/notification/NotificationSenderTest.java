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

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.assertj.core.api.ThrowableAssertAlternative;
import org.greenbuttonalliance.espi.datacustodian.notification.NotificationSender.Limits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/** Against a real receiver on this computer; the client is never mocked. */
@DisplayName("Sending a notification (#456)")
@ExtendWith(OutputCaptureExtension.class)
@Timeout(value = 15, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NotificationSenderTest {

	private static final String THIS_COMPUTER = "127.0.0.0/8,::1/128";
	private static final Duration SHORT = Duration.ofSeconds(1);
	/** Longer than any test may take, so a test that uses it proves that something else ended the request. */
	private static final Duration LONG = Duration.ofSeconds(60);

	private static final String BLOCKED =
			"The notification address is inside a private network that is not in the allowed networks.";
	private static final String INVALID = "The notification address is not a valid http or https address.";
	private static final String UNREACHABLE =
			"The notification address could not be reached, or did not answer correctly.";
	private static final String TOO_SLOW = "The notification address did not answer in time.";

	private StubReceiver receiver;
	private NotificationSender sender;

	@BeforeEach
	void startReceiver() throws Exception {
		receiver = new StubReceiver();
	}

	@AfterEach
	void stop() throws Exception {
		if (sender != null) {
			sender.close();
		}
		receiver.close();
	}

	@Test
	@DisplayName("arrives as application/atom+xml in UTF-8, at an address written with percent-encoding, unchanged")
	void arrivesUnchanged() {
		sender(THIS_COMPUTER).send(receiver.url("/n%20b?x=%2F"), "<a>é</a>");

		assertThat(receiver.requests())
				.containsExactly(new StubReceiver.Request("/n%20b?x=%2F", "application/atom+xml", "<a>é</a>"));
	}

	@ParameterizedTest
	@DisplayName("nothing listed: no way of writing an internal address connects to it")
	@ValueSource(strings = {"127.0.0.1", "localhost", "localhost.", "LOCALHOST", "[::1]", "[::ffff:127.0.0.1]",
			"127.1", "2130706433", "0x7f000001", "0.0.0.0"})
	void internalAddressIsNeverConnectedTo(String host) {
		assertNotDelivered(sender(""), "http://" + host + ":" + receiver.port() + "/x");

		assertThat(receiver.connections()).isZero();
	}

	@Test
	@DisplayName("a blocked address: a fixed text, and one warning that names the host and not the address")
	void blockedAddress(CapturedOutput output) {
		assertNotDelivered(sender("10.20.30.0/24"), receiver.url("/private-path?token=abc")).withMessage(BLOCKED);

		assertThat(receiver.connections()).isZero();
		assertThat(output.getAll().lines().filter(line -> line.contains("inside a private network")))
				.singleElement(InstanceOfAssertFactories.STRING).contains("WARN", "127.0.0.1");
		assertThat(output.getAll()).doesNotContain("private-path").doesNotContain("token=abc");
	}

	@Test
	@DisplayName("a name with an internal and an outside address connects only to the outside one")
	void mixedNameUsesTheAllowedAddress() {
		// loopback stands in for the outside address; an attempt at 10.1.2.3 would use up the test's time
		sender = new NotificationSender(new NotificationSettings(THIS_COMPUTER), new Limits(LONG, LONG, LONG),
				resolver("10.1.2.3", "127.0.0.1"));

		sender.send("http://tp.example.com:" + receiver.port() + "/mixed", "<a/>");

		assertThat(receiver.requests()).extracting(StubReceiver.Request::target).containsExactly("/mixed");
	}

	@Test
	@DisplayName("a name with only an internal address is blocked")
	void internalNameIsBlocked() {
		sender = new NotificationSender(new NotificationSettings(""), new Limits(SHORT, SHORT, SHORT),
				resolver("127.0.0.1"));

		assertNotDelivered(sender, "http://tp.example.com:" + receiver.port() + "/x").withMessage(BLOCKED);
		assertThat(receiver.connections()).isZero();
	}

	@Test
	@DisplayName("the JVM's proxy is not used: it would hide the address from the filter")
	void jvmProxyIsIgnored() {
		Map<String, String> before = new HashMap<>();
		Map<String, String> proxy = Map.of("http.proxyHost", "127.0.0.1", "http.proxyPort", "" + receiver.port(),
				"http.nonProxyHosts", "");
		proxy.forEach((name, value) -> before.put(name, System.setProperty(name, value)));
		try {
			assertNotDelivered(sender(THIS_COMPUTER), "http://10.1.2.3/x").withMessage(BLOCKED);
			assertThat(receiver.connections()).isZero();
		}
		finally {
			before.forEach((name, value) -> {
				if (value == null) {
					System.clearProperty(name);
				}
				else {
					System.setProperty(name, value);
				}
			});
		}
	}

	@Test
	@DisplayName("a redirect is not followed, and nobody received the notification")
	void redirectIsNotFollowed() {
		assertNotDelivered(sender(THIS_COMPUTER), receiver.url("/redirect"))
				.withMessage("The notification address answered with status 307.");

		assertThat(receiver.requests()).extracting(StubReceiver.Request::target).containsExactly("/redirect");
	}

	@Test
	@DisplayName("an error is reported by its status only, never by what the receiver wrote")
	void errorBodyIsNeverRead(CapturedOutput output) {
		assertNotDelivered(sender(THIS_COMPUTER), receiver.url("/error"))
				.withMessage("The notification address answered with status 500.").withNoCause();

		assertThat(output.getAll()).doesNotContain(StubReceiver.ERROR_BODY);
	}

	@Test
	@DisplayName("a 503 with Retry-After is sent once")
	void retryAfterIsNotObeyed() throws Exception {
		assertNotDelivered(sender(THIS_COMPUTER), receiver.url("/retry"))
				.withMessage("The notification address answered with status 503.");

		assertThat(receiver.requests()).hasSize(1);
	}

	@Test
	@DisplayName("an answer whose body never ends counts by its status, and leaves no connection behind")
	void endlessBodies() {
		sender = new NotificationSender(new NotificationSettings(THIS_COMPUTER), new Limits(LONG, LONG, LONG),
				SystemDefaultDnsResolver.INSTANCE);

		for (int i = 0; i < 60; i++) {
			sender.send(receiver.url("/endless-body"), "<a/>");
		}
		assertNotDelivered(sender, receiver.url("/endless-error"))
				.withMessage("The notification address answered with status 500.");
		sender.send(receiver.url("/ok"), "<a/>");

		assertThat(receiver.requests()).hasSize(62);
	}

	@Test
	@DisplayName("a receiver that says nothing ends at the read limit")
	void silentReceiver() {
		sender = new NotificationSender(new NotificationSettings(THIS_COMPUTER), new Limits(LONG, SHORT, LONG),
				SystemDefaultDnsResolver.INSTANCE);

		assertNotDelivered(sender, receiver.url("/silent")).withMessage(TOO_SLOW);
	}

	@Test
	@DisplayName("a receiver that keeps its headers coming slowly ends at the limit for the whole request")
	void slowHeaders() {
		sender = new NotificationSender(new NotificationSettings(THIS_COMPUTER), new Limits(LONG, LONG, SHORT),
				SystemDefaultDnsResolver.INSTANCE);

		assertNotDelivered(sender, receiver.url("/slow-headers")).withMessage(TOO_SLOW);
	}

	@Test
	@DisplayName("a flood of headers is cut off by their number")
	void headerFlood() {
		assertCutOff("/header-flood");
	}

	@Test
	@DisplayName("a header line without end is cut off by its length")
	@DisabledOnOs(value = OS.WINDOWS, disabledReason = "an antivirus web filter can hold back a header line that has"
			+ " not ended, so nothing arrives to be cut off; the limit for the whole request then ends it")
	void endlessHeaderLine() {
		assertCutOff("/long-header");
	}

	private void assertCutOff(String path) {
		sender = new NotificationSender(new NotificationSettings(THIS_COMPUTER), new Limits(LONG, LONG, LONG),
				SystemDefaultDnsResolver.INSTANCE);

		assertNotDelivered(sender, receiver.url(path)).withMessage(UNREACHABLE);
	}

	@Test
	@DisplayName("nobody listening")
	void nobodyListening() throws Exception {
		int port;
		try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			port = free.getLocalPort();
		}
		sender = new NotificationSender(new NotificationSettings(THIS_COMPUTER), new Limits(LONG, LONG, LONG),
				SystemDefaultDnsResolver.INSTANCE);

		assertNotDelivered(sender, "http://127.0.0.1:" + port + "/x").withMessage(UNREACHABLE);
	}

	@ParameterizedTest
	@DisplayName("not an http or https address")
	@CsvSource({"''", "not an address", "/ThirdParty", "ftp://tp.example.com/x", "file:///etc/passwd", "http:///x",
			"http://user@tp.example.com/x", "http://tp.example.com/x#y"})
	void invalidAddress(String address) {
		assertNotDelivered(sender(THIS_COMPUTER), address).withMessage(INVALID);
	}

	private NotificationSender sender(String allowedNetworks) {
		sender = new NotificationSender(new NotificationSettings(allowedNetworks), new Limits(SHORT, SHORT, LONG),
				SystemDefaultDnsResolver.INSTANCE);
		return sender;
	}

	private static ThrowableAssertAlternative<NotificationNotDeliveredException> assertNotDelivered(
			NotificationSender sender, String address) {
		return assertThatExceptionOfType(NotificationNotDeliveredException.class)
				.isThrownBy(() -> sender.send(address, "<a/>"));
	}

	private static DnsResolver resolver(String... addresses) {
		return new DnsResolver() {
			@Override
			public InetAddress[] resolve(String host) throws UnknownHostException {
				InetAddress[] resolved = new InetAddress[addresses.length];
				for (int i = 0; i < addresses.length; i++) {
					resolved[i] = InetAddress.getByName(addresses[i]);
				}
				return resolved;
			}

			@Override
			public String resolveCanonicalHostname(String host) {
				return host;
			}
		};
	}
}
