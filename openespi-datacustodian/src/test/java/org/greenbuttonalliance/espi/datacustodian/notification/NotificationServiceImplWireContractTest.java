/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.datacustodian.notification;

import com.sun.net.httpserver.HttpServer;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.dto.usage.BatchListDto;
import org.greenbuttonalliance.espi.common.uri.EspiBatchUri;
import org.greenbuttonalliance.espi.common.xml.BatchListXmlCodec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Producer side of the DC→TP notification wire contract (#158).
 *
 * <p>Drives the real {@link NotificationServiceImpl} sender against a minimal standalone
 * TP-receiver stub (a JDK {@link HttpServer} — no WireMock, no Spring, no Docker) and asserts
 * the bytes actually put on the wire conform to the ESPI {@code BatchList} notification contract:
 * the endpoint path, {@code application/atom+xml} content type, and a body that the canonical
 * {@link BatchListXmlCodec} parses back to the expected {@code Batch/Subscription} resource URI.</p>
 */
@DisplayName("DC→TP notification wire contract — DC producer + TP-receiver stub (#158)")
class NotificationServiceImplWireContractTest {

	private static final String DC_RESOURCE_BASE =
			"https://dc.example.com/DataCustodian/espi/1_1/resource";

	private HttpServer stub;
	private final AtomicReference<String> capturedMethod = new AtomicReference<>();
	private final AtomicReference<String> capturedPath = new AtomicReference<>();
	private final AtomicReference<String> capturedContentType = new AtomicReference<>();
	private final AtomicReference<String> capturedBody = new AtomicReference<>();
	private CountDownLatch received;
	/** Allowed to send to this computer, where the stub is. */
	private final NotificationSender sender = new NotificationSender(new NotificationSettings("127.0.0.0/8,::1/128"));

	@BeforeEach
	void startStub() throws Exception {
		received = new CountDownLatch(1);
		stub = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		stub.createContext("/ThirdParty/espi/1_1/Notification", exchange -> {
			capturedMethod.set(exchange.getRequestMethod());
			capturedPath.set(exchange.getRequestURI().getPath());
			capturedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
			capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
			received.countDown();
		});
		stub.start();
	}

	@AfterEach
	void stopStub() {
		sender.close();
		if (stub != null) {
			stub.stop(0);
		}
	}

	@Test
	@DisplayName("notify() POSTs a conformant ESPI BatchList to the TP notify URI")
	void notifyPostsConformantBatchList() throws Exception {
		UUID subscriptionId = UUID.fromString("11111111-2222-5333-8444-555555555555");
		String notifyUri = "http://" + stub.getAddress().getHostString()
				+ ":" + stub.getAddress().getPort() + "/ThirdParty/espi/1_1/Notification";

		ApplicationInformationEntity appInfo = new ApplicationInformationEntity();
		appInfo.setThirdPartyNotifyUri(notifyUri);
		appInfo.setDataCustodianResourceEndpoint(DC_RESOURCE_BASE);

		SubscriptionEntity subscription = new SubscriptionEntity(subscriptionId);
		subscription.setApplicationInformation(appInfo);

		DatatypeFactory dtf = DatatypeFactory.newInstance();
		XMLGregorianCalendar start = dtf.newXMLGregorianCalendar("2025-01-01T00:00:00Z");
		XMLGregorianCalendar end = dtf.newXMLGregorianCalendar("2025-02-01T00:00:00Z");

		// repositories/services are unused by the subscription notify path
		NotificationServiceImpl service =
				new NotificationServiceImpl(sender, null, null, null);

		service.notify(subscription, start, end);

		assertThat(received.await(5, TimeUnit.SECONDS))
				.as("TP stub must have received the notification POST").isTrue();
		assertThat(capturedMethod.get()).isEqualTo("POST");
		assertThat(capturedPath.get()).isEqualTo("/ThirdParty/espi/1_1/Notification");
		assertThat(capturedContentType.get()).startsWith("application/atom+xml");

		BatchListDto sent = BatchListXmlCodec.unmarshal(capturedBody.get());
		assertThat(sent.getResources())
				.singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
				.contains("/Batch/Subscription/" + subscriptionId)
				.contains("published-min=2025-01-01T00:00:00Z")
				.contains("published-max=2025-02-01T00:00:00Z")
				.satisfies(uri ->
						assertThat(EspiBatchUri.subscriptionId(uri)).contains(subscriptionId.toString()));
	}

	@Test
	@DisplayName("notifyBatchList() POSTs all supplied resource URLs as one BatchList (#177)")
	void notifyBatchListPostsAllResources() throws Exception {
		String notifyUri = "http://" + stub.getAddress().getHostString()
				+ ":" + stub.getAddress().getPort() + "/ThirdParty/espi/1_1/Notification";

		java.util.List<String> urls = java.util.List.of(
				DC_RESOURCE_BASE + "/ApplicationInformation/app-1",
				DC_RESOURCE_BASE + "/Authorization",
				DC_RESOURCE_BASE + "/Authorization/auth-1",
				DC_RESOURCE_BASE + "/Subscription/sub-1");

		NotificationServiceImpl service =
				new NotificationServiceImpl(sender, null, null, null);
		// Blank entries are dropped; the four real URLs must all be carried.
		java.util.List<String> withBlank = new java.util.ArrayList<>(urls);
		withBlank.add("  ");
		service.notifyBatchList(notifyUri, withBlank);

		assertThat(received.await(5, TimeUnit.SECONDS))
				.as("TP stub must have received the notification POST").isTrue();
		assertThat(capturedMethod.get()).isEqualTo("POST");
		assertThat(capturedContentType.get()).startsWith("application/atom+xml");

		BatchListDto sent = BatchListXmlCodec.unmarshal(capturedBody.get());
		assertThat(sent.getResources()).containsExactlyElementsOf(urls);
	}

	@Test
	@DisplayName("notifyBatchList() rejects a blank notification URI (#177)")
	void notifyBatchListRejectsBlankUri() {
		NotificationServiceImpl service =
				new NotificationServiceImpl(sender, null, null, null);
		assertThat(org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> service.notifyBatchList("  ", java.util.List.of("http://x/Batch/Subscription/5c2e8a41-7d3b-5f96-a0c4-1e8b7d2f6a93"))))
				.hasMessageContaining("notification URL");
	}

	@Test
	@DisplayName("notifyBatchList() rejects an empty resource list (#177)")
	void notifyBatchListRejectsEmptyResources() {
		NotificationServiceImpl service =
				new NotificationServiceImpl(sender, null, null, null);
		assertThat(org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> service.notifyBatchList("http://tp/Notification", java.util.List.of("   "))))
				.hasMessageContaining("resource URL");
	}

	@Test
	@DisplayName("both ways of sending refuse an internal address that is not listed (#456)")
	void internalAddressIsRefused() {
		String notifyUri = "http://" + stub.getAddress().getHostString()
				+ ":" + stub.getAddress().getPort() + "/ThirdParty/espi/1_1/Notification";
		ApplicationInformationEntity appInfo = new ApplicationInformationEntity();
		appInfo.setThirdPartyNotifyUri(notifyUri);
		appInfo.setDataCustodianResourceEndpoint(DC_RESOURCE_BASE);
		SubscriptionEntity subscription =
				new SubscriptionEntity(UUID.fromString("11111111-2222-5333-8444-555555555555"));
		subscription.setApplicationInformation(appInfo);

		try (NotificationSender filtered = new NotificationSender(new NotificationSettings(""))) {
			NotificationServiceImpl service = new NotificationServiceImpl(filtered, null, null, null);

			org.junit.jupiter.api.Assertions.assertThrows(NotificationNotDeliveredException.class,
					() -> service.notifyBatchList(notifyUri, java.util.List.of(DC_RESOURCE_BASE + "/Authorization")));
			// the automatic path reports a failure in the log only, so that the caller can go on
			service.notify(subscription, null, null);
		}

		assertThat(received.getCount()).as("nothing reached the receiver").isEqualTo(1);
	}
}
