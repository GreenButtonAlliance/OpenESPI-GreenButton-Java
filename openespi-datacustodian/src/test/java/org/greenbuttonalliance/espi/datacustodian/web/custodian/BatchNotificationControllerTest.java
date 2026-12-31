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

package org.greenbuttonalliance.espi.datacustodian.web.custodian;

import org.greenbuttonalliance.espi.datacustodian.notification.NotificationSender;
import org.greenbuttonalliance.espi.datacustodian.notification.NotificationService;
import org.greenbuttonalliance.espi.datacustodian.notification.NotificationServiceImpl;
import org.greenbuttonalliance.espi.datacustodian.notification.NotificationSettings;
import org.greenbuttonalliance.espi.datacustodian.notification.StubReceiver;
import org.greenbuttonalliance.espi.datacustodian.web.custodian.BatchNotificationController.NotifyForm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/** What the custodian sees after sending; the receiver is real and on this computer. */
@DisplayName("Custodian page: the result of sending a notification (#456)")
class BatchNotificationControllerTest {

	private StubReceiver receiver;

	@BeforeEach
	void startReceiver() throws Exception {
		receiver = new StubReceiver();
	}

	@AfterEach
	void stopReceiver() throws Exception {
		receiver.close();
	}

	@Test
	@DisplayName("delivered")
	void delivered() {
		assertThat(send("127.0.0.0/8", receiver.url("/ok"))).containsEntry("messageType", "success");
		assertThat(receiver.connections()).isEqualTo(1);
	}

	@Test
	@DisplayName("an internal address that is not listed: says so, and nothing is sent")
	void blockedAddress() {
		assertThat(send("", receiver.url("/ok"))).containsEntry("messageType", "danger").containsEntry("message",
				"Failed to send BatchList: The notification address is inside a private network that is not in the"
						+ " allowed networks.");
		assertThat(receiver.connections()).isZero();
	}

	@Test
	@DisplayName("an error answer: its status, never what the receiver wrote")
	void receiverError() {
		assertThat(send("127.0.0.0/8", receiver.url("/error"))).containsEntry("message",
				"Failed to send BatchList: The notification address answered with status 500.");
	}

	@Test
	@DisplayName("nothing filled in: says what is missing")
	void missingAddress() {
		assertThat(send("", " ")).containsEntry("message",
				"Failed to send BatchList: Third Party notification URL is required");
	}

	@Test
	@DisplayName("any other failure: a fixed text, never the exception's own")
	void unexpectedFailure() {
		NotificationService failing = Mockito.mock(NotificationService.class);
		Mockito.doThrow(new IllegalStateException("internal detail")).when(failing).notifyBatchList(any(), any());

		assertThat(send(failing, "http://tp.example.com/x"))
				.containsEntry("message", "Failed to send BatchList: an unexpected error occurred.");
	}

	private static Map<String, Object> send(String allowedNetworks, String address) {
		try (NotificationSender sender = new NotificationSender(new NotificationSettings(allowedNetworks))) {
			return send(new NotificationServiceImpl(sender, null, null, null), address);
		}
	}

	private static Map<String, Object> send(NotificationService service, String address) {
		NotifyForm form = new NotifyForm();
		form.setNotificationUri(address);
		form.setAuthorizationFeedUrl("https://dc.example.com/DataCustodian/espi/1_1/resource/Authorization");
		RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();
		new BatchNotificationController(service, null, null).send(form, redirect);
		return new HashMap<>(redirect.getFlashAttributes());
	}
}
