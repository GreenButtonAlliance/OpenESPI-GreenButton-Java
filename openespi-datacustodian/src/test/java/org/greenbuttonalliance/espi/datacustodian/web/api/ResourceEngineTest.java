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

import org.greenbuttonalliance.espi.common.domain.usage.MeterReadingEntity;
import org.greenbuttonalliance.espi.common.dto.atom.AtomEntryDto;
import org.greenbuttonalliance.espi.common.dto.atom.AtomFeedDto;
import org.greenbuttonalliance.espi.common.scope.EspiResource;
import org.greenbuttonalliance.espi.common.service.BaseExportService;
import org.greenbuttonalliance.espi.common.service.BaseExportService.FeedEntry;
import org.greenbuttonalliance.espi.datacustodian.web.api.SubscriptionAccess.Reader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The engine that serves any described usage resource (#187). */
class ResourceEngineTest {

	private static final String FEED_HREF = "http://localhost/espi/1_1/resource/MeterReading";

	private final Authentication authentication = new TestingAuthenticationToken("tp", null);
	private final SubscriptionAccess subscriptionAccess = mock(SubscriptionAccess.class);
	private final Reader reader = mock(Reader.class);
	private final BaseExportService exportService = mock(BaseExportService.class);
	@SuppressWarnings("unchecked")
	private final Function<Pageable, List<MeterReadingEntity>> adminPage = mock(Function.class);
	@SuppressWarnings("unchecked")
	private final Function<Reader, List<MeterReadingEntity>> readable = mock(Function.class);
	@SuppressWarnings("unchecked")
	private final BiFunction<Reader, UUID, MeterReadingEntity> find = mock(BiFunction.class);
	@SuppressWarnings("unchecked")
	private final UsageResource.EntryBuilder<MeterReadingEntity> entry = mock(UsageResource.EntryBuilder.class);

	private final UsageResource<MeterReadingEntity> meterReadings = new UsageResource<>(EspiResource.METER_READING,
			"MeterReading Feed", exportService, adminPage, readable, find, entry);
	private final ResourceEngine engine = new ResourceEngine(subscriptionAccess);

	private final MeterReadingEntity first = new MeterReadingEntity();
	private final MeterReadingEntity second = new MeterReadingEntity();
	private final FeedEntry firstEntry = new FeedEntry(first, "first", "self1", "up", List.of());
	private final FeedEntry secondEntry = new FeedEntry(second, "second", "self2", "up", List.of());
	private final String base = UsageEntries.resourceBase(FEED_HREF);

	@BeforeEach
	void setUp() {
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
				new MockHttpServletRequest("GET", "/espi/1_1/resource/MeterReading")));
		when(subscriptionAccess.reader(authentication)).thenReturn(reader);
		when(entry.build(reader, base, first)).thenReturn(firstEntry);
		when(entry.build(reader, base, second)).thenReturn(secondEntry);
		when(exportService.buildFeedOf(any(), any(), any(), any())).thenReturn(new AtomFeedDto());
	}

	@AfterEach
	void tearDown() {
		RequestContextHolder.resetRequestAttributes();
	}

	@Test
	void adminCollectionIsPaged() {
		when(reader.admin()).thenReturn(true);
		when(adminPage.apply(PageRequest.of(1, 2))).thenReturn(List.of(first));

		engine.collection(meterReadings, 2, 1, authentication);

		verify(adminPage).apply(PageRequest.of(1, 2));
		verify(readable, never()).apply(any());
		verify(exportService).buildFeedOf(FEED_HREF, "MeterReading", "MeterReading Feed", List.of(firstEntry));
	}

	@Test
	void customerCollectionIgnoresPaging() {
		when(reader.admin()).thenReturn(false);
		when(readable.apply(reader)).thenReturn(List.of(first, second));

		engine.collection(meterReadings, 1, 0, authentication);

		verify(adminPage, never()).apply(any());
		verify(exportService).buildFeedOf(FEED_HREF, "MeterReading", "MeterReading Feed",
				List.of(firstEntry, secondEntry));
	}

	@Test
	void emptyCollectionIsAFeedNamedAfterTheResource() {
		when(reader.admin()).thenReturn(false);
		when(readable.apply(reader)).thenReturn(List.of());

		ResponseEntity<byte[]> response = engine.collection(meterReadings, 50, 0, authentication);

		verify(exportService).buildFeedOf(FEED_HREF, "MeterReading", "MeterReading Feed", List.of());
		assertThat(response)
				.returns(200, r -> r.getStatusCode().value())
				.returns(MediaType.APPLICATION_ATOM_XML, r -> r.getHeaders().getContentType());
	}

	@Test
	void entryUsesFind() {
		UUID id = UUID.randomUUID();
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
				new MockHttpServletRequest("GET", "/espi/1_1/resource/MeterReading/" + id)));
		AtomEntryDto atomEntry = mock(AtomEntryDto.class);
		when(find.apply(reader, id)).thenReturn(first);
		when(exportService.buildEntry(firstEntry)).thenReturn(atomEntry);

		ResponseEntity<byte[]> response = engine.entry(meterReadings, id, authentication);

		verify(exportService).exportDto(same(atomEntry), any());
		assertThat(response)
				.returns(200, r -> r.getStatusCode().value())
				.returns(MediaType.APPLICATION_ATOM_XML, r -> r.getHeaders().getContentType());
	}

	@Test
	void xpathCollectionUsesTheGivenRows() {
		when(reader.admin()).thenReturn(true);

		engine.collectionOf(meterReadings, authentication, r -> List.of(second));

		verify(adminPage, never()).apply(any());
		verify(readable, never()).apply(any());
		verify(exportService).buildFeedOf(FEED_HREF, "MeterReading", "MeterReading Feed", List.of(secondEntry));
	}
}
