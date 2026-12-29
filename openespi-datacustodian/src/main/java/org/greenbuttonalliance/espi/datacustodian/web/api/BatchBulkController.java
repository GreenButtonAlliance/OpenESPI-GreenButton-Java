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

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.dto.atom.AtomFeedDto;
import org.greenbuttonalliance.espi.common.mapper.usage.AuthorizationMapper;
import org.greenbuttonalliance.espi.common.service.BaseExportService.FeedEntry;
import org.greenbuttonalliance.espi.common.service.impl.UsageExportService;
import org.greenbuttonalliance.espi.datacustodian.web.api.BulkAccess.Bulk;
import org.greenbuttonalliance.espi.datacustodian.web.api.SubscriptionFeedAssembler.BulkPart;
import org.greenbuttonalliance.espi.datacustodian.web.api.SubscriptionFeedAssembler.Range;
import org.greenbuttonalliance.espi.datacustodian.web.api.scope.ScopeResolver;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;

/**
 * {@code GET /espi/1_1/resource/Batch/Bulk/{bulkId}} (#256): the {@code resourceURI} (energy Bulk) or
 * {@code customerResourceURI} (Retail Customer Bulk) of a Third Party's client access token (#202), answered with
 * one Atom feed of the data of the Third Party's customers who agreed to bulk transfer.
 *
 * <p>Access: the URL rule in {@code SecurityConfiguration} admits only the DataCustodian admin and a client access
 * token; {@link BulkAccess#find} then admits a token only for a Bulk id of its own URIs, of its own application,
 * whose client Authorization is active. Anything else is 404 with an empty body, whether or not the Bulk exists.</p>
 *
 * <p>Content: an energy Bulk holds, for each member ({@link BulkAccess#members}), exactly what that customer's own
 * token gets from {@code Batch/Subscription} with the same range ({@link SubscriptionFeedAssembler#buildBulk}). The
 * Third Party's members are the grants with FB_35; the DataCustodian admin sees every active grant of that Third
 * Party, each part preceded by the grant's {@code Authorization} entry. A Retail Customer Bulk is an empty feed
 * until the customer resources are served (#313). ESPI does not page: the range (24 hours by default) bounds the
 * feed; REQ.21.6.2.7 chunking is #293.</p>
 */
@RestController
@RequestMapping("/espi/1_1/resource")
@Tag(name = "Batch", description = "ESPI Batch resource endpoints")
@SecurityRequirement(name = "oauth2")
// open-in-view is off: the members' Subscriptions and their lazy UsagePoints are read in this one transaction
@Transactional(readOnly = true)
public class BatchBulkController {

	private static final String BATCH_BULK = "/Batch/Bulk/";

	private final BulkAccess bulkAccess;
	private final ScopeResolver scopeResolver;
	private final SubscriptionAccess subscriptionAccess;
	private final SubscriptionFeedAssembler assembler;
	private final UsageExportService usageExportService;
	private final AuthorizationMapper authorizationMapper;

	public BatchBulkController(BulkAccess bulkAccess, ScopeResolver scopeResolver,
							   SubscriptionAccess subscriptionAccess, SubscriptionFeedAssembler assembler,
							   UsageExportService usageExportService, AuthorizationMapper authorizationMapper) {
		this.bulkAccess = bulkAccess;
		this.scopeResolver = scopeResolver;
		this.subscriptionAccess = subscriptionAccess;
		this.assembler = assembler;
		this.usageExportService = usageExportService;
		this.authorizationMapper = authorizationMapper;
	}

	@GetMapping(value = "/Batch/Bulk/{bulkId}", produces = MediaType.APPLICATION_ATOM_XML_VALUE)
	@Operation(
			summary = "Get a Third Party's Bulk",
			description = "One Atom feed with the energy usage data of every customer who granted the Third Party"
					+ " bulk transfer (FB_35), each as granted by that customer's own scope. A Retail Customer Bulk"
					+ " is an empty feed until the customer resources are served",
			responses = {
					@ApiResponse(responseCode = "200", description = "The Bulk's feed"),
					@ApiResponse(responseCode = "400",
							description = "A query parameter is not a UTC timestamp ending in Z, or a -min is after its -max"),
					@ApiResponse(responseCode = "401", description = "Unauthorized"),
					@ApiResponse(responseCode = "403", description = "Forbidden - not a client access token"),
					@ApiResponse(responseCode = "404", description = "Not a Bulk id this token may read")
			}
	)
	public ResponseEntity<byte[]> getBulk(
			@Parameter(description = "The Bulk id from the client access token's resourceURI or customerResourceURI",
					required = true)
			@PathVariable UUID bulkId,
			@Parameter(description = "Return data whose interval ends after this UTC time (e.g. 2026-11-01T00:00:00Z)."
					+ " With none of the four range parameters: the last 24 hours")
			@RequestParam(name = "published-min", required = false) String publishedMin,
			@Parameter(description = "Return data whose interval starts at or before this UTC time (…Z)")
			@RequestParam(name = "published-max", required = false) String publishedMax,
			@Parameter(description = "Return data whose atom:updated is at or after this UTC time (…Z)")
			@RequestParam(name = "updated-min", required = false) String updatedMin,
			@Parameter(description = "Return data whose atom:updated is at or before this UTC time (…Z)")
			@RequestParam(name = "updated-max", required = false) String updatedMax,
			Authentication authentication) {

		// Access first: a Bulk the caller may not read is 404 whatever its query parameters, and says nothing more.
		Bulk bulk = bulkAccess.find(bulkId, authentication)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		Range range = EspiRangeParameters.parse(publishedMin, publishedMax, updatedMin, updatedMax);
		// The self link (and so the feed's UUID v5 id) keeps the query: a different range is a different feed.
		String feedHref = ServletUriComponentsBuilder.fromCurrentRequest().toUriString();
		String resourceBase = feedHref.substring(0, feedHref.indexOf(BATCH_BULK));

		AtomFeedDto feed = assembler.buildBulk(parts(bulk, authentication, resourceBase), resourceBase, feedHref, range);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		usageExportService.exportDto(feed, out);
		return ResponseEntity.ok()
				.contentType(MediaType.APPLICATION_ATOM_XML)
				.body(out.toByteArray());
	}

	/** Each member's part; none for a Retail Customer Bulk until #313 serves the customer resources. */
	private List<BulkPart> parts(Bulk bulk, Authentication authentication, String resourceBase) {
		if (bulk.kind() != BulkAccess.Kind.ENERGY) {
			return List.of();
		}
		boolean admin = scopeResolver.isAdmin(authentication);
		return bulkAccess.members(bulk, admin).stream()
				.map(member -> new BulkPart(member.subscription(),
						member.grants() == null ? null : subscriptionAccess.reader(member.subscription(), member.grants()),
						admin ? authorizationEntry(resourceBase, member.authorization()) : null))
				.toList();
	}

	/** The grant's entry, as {@code GET Authorization/{id}} gives it (its scope, status and URIs). */
	private FeedEntry authorizationEntry(String resourceBase, AuthorizationEntity authorization) {
		return usageExportService.feedEntryOf(resourceBase + "/Authorization", authorization,
				authorizationMapper::toDto);
	}
}
