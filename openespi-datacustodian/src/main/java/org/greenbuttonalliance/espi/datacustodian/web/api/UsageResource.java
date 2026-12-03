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
import org.greenbuttonalliance.espi.common.scope.EspiResource;
import org.greenbuttonalliance.espi.common.service.BaseExportService;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * How the {@link ResourceEngine} serves one usage resource (#187).
 *
 * @param resource      the ESPI resource; its path name types an empty feed's self link
 * @param feedTitle     the feed title, e.g. {@code "MeterReading Feed"}
 * @param exportService builds and marshals the Atom feed and entry
 * @param adminPage     the DataCustodian admin's page of every row (the non-ESPI {@code limit}/{@code offset})
 * @param readable      every row a customer token may read
 * @param find          one row the token may read; 404 inside when it may not
 * @param entry         one row's Atom entry, with its links
 * @param <E>           the entity type
 */
public record UsageResource<E extends IdentifiedObject>(
		EspiResource resource,
		String feedTitle,
		BaseExportService exportService,
		Function<Pageable, List<E>> adminPage,
		Function<SubscriptionAccess.Reader, List<E>> readable,
		BiFunction<SubscriptionAccess.Reader, UUID, E> find,
		EntryBuilder<E> entry) {

	/** One row's Atom entry, built for the reader with links under {@code base}. */
	@FunctionalInterface
	public interface EntryBuilder<E> {
		BaseExportService.FeedEntry build(SubscriptionAccess.Reader reader, String base, E entity);
	}
}
