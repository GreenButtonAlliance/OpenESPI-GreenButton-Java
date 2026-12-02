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

package org.greenbuttonalliance.espi.datacustodian.web.api;

import org.greenbuttonalliance.espi.common.domain.common.IdentifiedObject;
import org.greenbuttonalliance.espi.common.service.BaseExportService;
import org.greenbuttonalliance.espi.datacustodian.web.api.SubscriptionAccess.Reader;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Serves any usage resource described by a {@link UsageResource} (#187): the ROOT collection and entry and the
 * RetailCustomer XPath collections. Which rows a token may read is {@link SubscriptionAccess}; the hrefs come from
 * the request URI, so a proxy prefix is kept. Not transactional: the calling controller is
 * {@code @Transactional(readOnly = true)}, since the entries read lazy collections.
 */
@Component
public class ResourceEngine {

	private final SubscriptionAccess subscriptionAccess;

	public ResourceEngine(SubscriptionAccess subscriptionAccess) {
		this.subscriptionAccess = subscriptionAccess;
	}

	/** ROOT collection: the admin gets {@code PageRequest.of(offset, limit)}; anyone else every row it may read. */
	public <E extends IdentifiedObject> ResponseEntity<byte[]> collection(UsageResource<E> resource, int limit,
			int offset, Authentication authentication) {
		Reader reader = subscriptionAccess.reader(authentication);
		return feed(resource, reader, reader.admin()
				? resource.adminPage().apply(PageRequest.of(offset, limit))
				: resource.readable().apply(reader));
	}

	/** ROOT entry: the resource's find (404 when the token may not read it). */
	public <E extends IdentifiedObject> ResponseEntity<byte[]> entry(UsageResource<E> resource, UUID id,
			Authentication authentication) {
		Reader reader = subscriptionAccess.reader(authentication);
		String base = UsageEntries.resourceBase(ServletUriComponentsBuilder.fromCurrentRequestUri().toUriString());
		BaseExportService exportService = resource.exportService();
		return atom(exportService, exportService.buildEntry(
				resource.entry().build(reader, base, resource.find().apply(reader, id))));
	}

	/** A RetailCustomer XPath collection: the rows chosen by the caller from the reader. */
	public <E extends IdentifiedObject> ResponseEntity<byte[]> collectionOf(UsageResource<E> resource,
			Authentication authentication, Function<Reader, List<E>> rows) {
		Reader reader = subscriptionAccess.reader(authentication);
		return feed(resource, reader, rows.apply(reader));
	}

	private <E extends IdentifiedObject> ResponseEntity<byte[]> feed(UsageResource<E> resource, Reader reader,
			List<E> rows) {
		String feedHref = ServletUriComponentsBuilder.fromCurrentRequestUri().toUriString();
		String base = UsageEntries.resourceBase(feedHref);
		BaseExportService exportService = resource.exportService();
		return atom(exportService, exportService.buildFeedOf(feedHref, resource.resource().pathName(),
				resource.feedTitle(), rows.stream().map(row -> resource.entry().build(reader, base, row)).toList()));
	}

	private static ResponseEntity<byte[]> atom(BaseExportService exportService, Object dto) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		exportService.exportDto(dto, out);
		return ResponseEntity.ok().contentType(MediaType.APPLICATION_ATOM_XML).body(out.toByteArray());
	}
}
