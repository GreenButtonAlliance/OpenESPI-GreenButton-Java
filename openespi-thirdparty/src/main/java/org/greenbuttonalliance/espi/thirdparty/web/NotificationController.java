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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Receives a Data Custodian's ESPI notification: a {@code BatchList} of resource URIs with new data.
 *
 * <p>ESPI defines no credential for this POST (it is protected by TLS only), so whoever sends it is not known, and
 * nothing in it is trusted (GHSA-4jh5-c6xr-c68p):</p>
 * <ul>
 *   <li>the body is capped at {@value #MAX_BODY_BYTES} bytes and parsed with no DTD and no external entity, and
 *       must be an {@code espi:BatchList} ({@link BatchListXmlCodec});</li>
 *   <li>it may name at most {@value #MAX_RESOURCES} distinct URIs (a Data Custodian lists every Subscription of
 *       this Third Party in one BatchList);</li>
 *   <li>a URI is acted on only when it is exactly a URI the Third Party stored ({@link NotificationTargets}); any
 *       other is ignored;</li>
 *   <li>every kind a Data Custodian can notify (customer {@code Batch/Subscription} and {@code Batch/RetailCustomer},
 *       Bulk, Authorization, ApplicationInformation) is recorded, as the stored URI; nothing is fetched on a
 *       notification yet (#400), so the caller never chooses a request the Third Party makes;</li>
 *   <li>the answer is 200 for any valid BatchList, matched or not, so its status does not say which URIs are stored;
 *       a match costs one more database write than no match, and rate limiting (#399) is what limits probing by
 *       timing;</li>
 *   <li>nothing from the body is logged, only counts.</li>
 * </ul>
 */
@RestController
public class NotificationController {

	/** Room for {@value #MAX_RESOURCES} URIs that each carry a {@code published-min}/{@code published-max} query. */
	static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
	static final int MAX_RESOURCES = 5000;
	private static final Logger logger = LoggerFactory.getLogger(NotificationController.class);

	private final BatchListService batchListService;
	private final NotificationTargets targets;

	public NotificationController(BatchListService batchListService, NotificationTargets targets) {
		this.batchListService = batchListService;
		this.targets = targets;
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

		List<NotificationTarget> accepted = targets.matchAll(notified);
		if (!accepted.isEmpty()) {
			try {
				batchListService.save(new BatchListEntity(accepted.stream().map(NotificationTarget::uri).toList()));
			} catch (RuntimeException e) {
				// the class only: the exception's SQL may carry the URIs; the answer is still 200
				logger.warn("Notification: the BatchList of {} recognised resource(s) could not be saved ({})",
						accepted.size(), e.getClass().getSimpleName());
			}
		}

		logger.info("Notification: {} resource(s), {} recognised", notified.size(), accepted.size());
		return ResponseEntity.ok().build();
	}
}
