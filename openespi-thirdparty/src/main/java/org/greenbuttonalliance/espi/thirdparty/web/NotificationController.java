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

package org.greenbuttonalliance.espi.thirdparty.web;

import org.greenbuttonalliance.espi.common.domain.usage.BatchListEntity;
import org.greenbuttonalliance.espi.common.dto.usage.BatchListDto;
import org.greenbuttonalliance.espi.common.service.BatchListService;
import org.greenbuttonalliance.espi.common.xml.BatchListXmlCodec;
import org.greenbuttonalliance.espi.thirdparty.notification.NotificationTarget;
import org.greenbuttonalliance.espi.thirdparty.notification.NotificationTargets;
import org.greenbuttonalliance.espi.thirdparty.subscription.SubscriptionFetchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Receives a Data Custodian's ESPI notification: a {@code BatchList} of resource URIs with new data.
 *
 * <p>ESPI defines no credential for this POST (it is protected by TLS only), so whoever sends it is not known, and
 * nothing in it is trusted (GHSA-4jh5-c6xr-c68p):</p>
 * <ul>
 *   <li>the body is capped at {@value #MAX_BODY_BYTES} bytes and parsed with no DTD and no external entity, and
 *       must be an {@code espi:BatchList} ({@link BatchListXmlCodec});</li>
 *   <li>it may name at most {@value #MAX_RESOURCES} distinct URIs;</li>
 *   <li>a URI is acted on only when it is exactly a URI the Third Party stored ({@link NotificationTargets}); any
 *       other is ignored, and the answer is the same 200, so it does not say which URIs are stored;</li>
 *   <li>only a customer Authorization's {@code Batch/Subscription} is fetched now, through
 *       {@link SubscriptionFetchService} with that Authorization's own token (the configured Data Custodian only,
 *       https, TLS 1.3, size cap); the other kinds a Data Custodian can notify (customer {@code Batch/RetailCustomer},
 *       Bulk, Authorization, ApplicationInformation) are recorded but not fetched yet;</li>
 *   <li>nothing from the body is logged, only counts.</li>
 * </ul>
 */
@RestController
public class NotificationController {

	static final int MAX_BODY_BYTES = 64 * 1024;
	static final int MAX_RESOURCES = 100;
	private static final Logger logger = LoggerFactory.getLogger(NotificationController.class);

	private final BatchListService batchListService;
	private final NotificationTargets targets;
	private final SubscriptionFetchService fetchService;

	public NotificationController(BatchListService batchListService, NotificationTargets targets,
								  SubscriptionFetchService fetchService) {
		this.batchListService = batchListService;
		this.targets = targets;
		this.fetchService = fetchService;
	}

	@PostMapping("/espi/1_1/Notification") // TODO: Use Routes.THIRD_PARTY_NOTIFICATION when available
	public ResponseEntity<Void> notification(InputStream body) throws IOException {
		byte[] xml = body.readNBytes(MAX_BODY_BYTES + 1);
		if (xml.length > MAX_BODY_BYTES) {
			logger.warn("Notification: refused a body over {} bytes", MAX_BODY_BYTES);
			return ResponseEntity.status(413).build();
		}

		BatchListDto batchList;
		try {
			batchList = BatchListXmlCodec.unmarshal(xml);
		} catch (RuntimeException e) {
			// the class only: a parser message can quote the document
			logger.warn("Notification: refused a body that is not an ESPI BatchList ({})", e.getClass().getSimpleName());
			return ResponseEntity.badRequest().build();
		}

		Set<String> notified = new LinkedHashSet<>();
		for (String resource : batchList.getResources()) {
			if (resource != null && !resource.isBlank()) {
				notified.add(resource.strip());
			}
		}
		if (notified.size() > MAX_RESOURCES) {
			logger.warn("Notification: refused a BatchList of {} resources (at most {})", notified.size(), MAX_RESOURCES);
			return ResponseEntity.badRequest().build();
		}

		Map<String, NotificationTarget> accepted = new LinkedHashMap<>();
		for (String uri : notified) {
			targets.match(uri).ifPresent(target -> accepted.putIfAbsent(target.uri(), target));
		}
		if (!accepted.isEmpty()) {
			batchListService.save(new BatchListEntity(new ArrayList<>(accepted.keySet())));
		}

		int fetched = 0;
		Set<UUID> done = new LinkedHashSet<>();
		for (NotificationTarget target : accepted.values()) {
			if (target instanceof NotificationTarget.CustomerSubscription subscription
					&& done.add(subscription.authorizationId()) && fetch(subscription)) {
				fetched++;
			}
		}

		logger.info("Notification: {} resource(s), {} recognised, {} fetched", notified.size(), accepted.size(), fetched);
		return ResponseEntity.ok().build();
	}

	/** Fetches the Subscription as its customer: the token is the one stored for that customer's Authorization. */
	private boolean fetch(NotificationTarget.CustomerSubscription subscription) {
		try {
			var customer = UsernamePasswordAuthenticationToken.authenticated(
					Objects.requireNonNull(subscription.username()), null, AuthorityUtils.NO_AUTHORITIES);
			var outcome = fetchService.fetch(subscription.authorizationId(), customer, null, null);
			if (!(outcome instanceof SubscriptionFetchService.FetchOutcome.Saved)) {
				logger.warn("Notification: the fetch for authorization {} ended {}", subscription.authorizationId(),
						outcome.getClass().getSimpleName());
				return false;
			}
			return true;
		} catch (RuntimeException e) {
			logger.warn("Notification: the fetch for authorization {} failed ({})", subscription.authorizationId(),
					e.getClass().getSimpleName());
			return false;
		}
	}
}
