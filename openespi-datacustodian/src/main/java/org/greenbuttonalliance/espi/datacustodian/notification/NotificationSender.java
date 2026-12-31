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
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.HttpUri;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.http.client.FilteredHostException;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpComponentsHttpClientBuilder;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * POSTs a notification to an address a Third Party chose (#456). Neither the address nor the receiver is trusted:
 * <ul>
 *   <li>it connects only to an address {@link NotificationSettings#addressFilter()} allows. The filter runs inside the
 *       client's DNS lookup, so the address checked is the address connected to;</li>
 *   <li>it follows no redirect and uses no JVM proxy, either of which would lead past the filter;</li>
 *   <li>it reads the status only and then drops the connection, sends once, and cancels a request that takes too long,
 *       so a receiver cannot hold the thread.</li>
 * </ul>
 *
 * <p>The Apache client is called directly on purpose: Spring's {@code RestClient} reads an Apache response to its end
 * when it closes it, and a receiver can make an answer that never ends. No other client of the DC is filtered.</p>
 */
@Component
public class NotificationSender implements AutoCloseable {

	/** How long to wait for a connection, for each read, and for the whole request. */
	record Limits(Duration connect, Duration read, Duration total) {
	}

	private static final Limits LIMITS =
			new Limits(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(60));
	private static final ContentType ATOM_XML = ContentType.create(MediaType.APPLICATION_ATOM_XML_VALUE);
	private static final Logger logger = LoggerFactory.getLogger(NotificationSender.class);

	private final Duration totalLimit;
	private final CloseableHttpClient client;
	private final ScheduledExecutorService canceller = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().daemon().name("notification-time-limit").factory());

	@Autowired
	public NotificationSender(NotificationSettings settings) {
		this(settings, LIMITS, SystemDefaultDnsResolver.INSTANCE);
	}

	NotificationSender(NotificationSettings settings, Limits limits, DnsResolver dnsResolver) {
		this.totalLimit = limits.total();
		this.client = new HttpComponentsHttpClientBuilder()
				.withDnsResolver(dnsResolver)
				.withCustomizer(builder -> builder
						.setRoutePlanner(new DefaultRoutePlanner(null)) // a direct connection, whatever the JVM's proxy
						.setConnectionReuseStrategy((request, response, context) -> false)
						.disableAutomaticRetries()
						.disableCookieManagement()
						.disableContentCompression())
				.build(HttpClientSettings.defaults()
						.withInetAddressFilter(settings.addressFilter())
						.withRedirects(HttpRedirects.DONT_FOLLOW)
						.withTimeouts(limits.connect(), limits.read()));
	}

	/**
	 * Sends one notification and returns when the receiver has answered with a 2xx status.
	 *
	 * @throws NotificationNotDeliveredException in every other case; one warning has then been logged, which names the
	 *                                           host at most
	 */
	public void send(String address, String xml) {
		if (address == null || !HttpUri.Validator.isHttpUri(address)) {
			logger.warn("Notification not sent: not a valid http or https address");
			throw new NotificationNotDeliveredException("The notification address is not a valid http or https address.");
		}
		URI uri = URI.create(address);
		int status;
		try {
			status = post(uri, xml);
		}
		catch (FilteredHostException e) {
			throw notDelivered(uri, "is inside a private network that is not in the allowed networks.");
		}
		catch (InterruptedIOException e) {
			throw notDelivered(uri, "did not answer in time.");
		}
		catch (IOException e) {
			throw notDelivered(uri, "could not be reached, or did not answer correctly.");
		}
		if (status < 200 || status > 299) {
			throw notDelivered(uri, "answered with status " + status + ".");
		}
	}

	/** The status of the answer; an {@link InterruptedIOException} means that a time limit ended the request. */
	private int post(URI uri, String xml) throws IOException {
		HttpPost post = new HttpPost(uri);
		post.setEntity(new ByteArrayEntity(xml.getBytes(StandardCharsets.UTF_8), ATOM_XML));
		AtomicBoolean tooLong = new AtomicBoolean();
		ScheduledFuture<?> limit = canceller.schedule(() -> {
			tooLong.set(true);
			post.cancel();
		}, totalLimit.toMillis(), TimeUnit.MILLISECONDS);
		try {
			int status = client.executeOpen(null, post, null).getCode();
			// Closing the response would first read its body to the end
			post.cancel();
			return status;
		}
		catch (IOException e) {
			if (tooLong.get()) {
				throw new InterruptedIOException();
			}
			throw e;
		}
		finally {
			limit.cancel(false);
		}
	}

	private static NotificationNotDeliveredException notDelivered(URI uri, String reason) {
		logger.warn("Notification not delivered to host {}: the address {}", uri.getHost(), reason);
		return new NotificationNotDeliveredException("The notification address " + reason);
	}

	@Override
	public void close() {
		canceller.shutdownNow();
		client.close(CloseMode.IMMEDIATE);
	}
}
