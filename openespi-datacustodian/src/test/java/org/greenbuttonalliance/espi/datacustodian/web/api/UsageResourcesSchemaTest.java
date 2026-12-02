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

import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.ServiceCategory;
import org.greenbuttonalliance.espi.common.domain.usage.ElectricPowerQualitySummaryEntity;
import org.greenbuttonalliance.espi.common.domain.usage.IntervalBlockEntity;
import org.greenbuttonalliance.espi.common.domain.usage.IntervalReadingEntity;
import org.greenbuttonalliance.espi.common.domain.usage.MeterReadingEntity;
import org.greenbuttonalliance.espi.common.domain.usage.ReadingTypeEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsageSummaryEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.xml.EspiXmlSchemaValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.opaqueToken;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Each usage resource the engine serves (#187): the admin's ROOT collection and one ROOT entry are valid ESPI Atom,
 * and the feed carries the descriptor's title.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("The engine's usage feeds and entries validate against espi.xsd (#187)")
class UsageResourcesSchemaTest {

	private static final String BASE = "http://localhost/espi/1_1/resource";
	private static final long DAY = 86_400L;

	private static final UUID USAGE_POINT = UUID.fromString("1a2b3c4d-5e6f-5a7b-8c9d-0e1f2a3b4c01");
	private static final UUID METER_READING = UUID.fromString("1a2b3c4d-5e6f-5a7b-8c9d-0e1f2a3b4c02");
	private static final UUID READING_TYPE = UUID.fromString("1a2b3c4d-5e6f-5a7b-8c9d-0e1f2a3b4c03");
	private static final UUID BLOCK = UUID.fromString("1a2b3c4d-5e6f-5a7b-8c9d-0e1f2a3b4c04");
	private static final UUID SUMMARY = UUID.fromString("1a2b3c4d-5e6f-5a7b-8c9d-0e1f2a3b4c05");
	private static final UUID QUALITY = UUID.fromString("1a2b3c4d-5e6f-5a7b-8c9d-0e1f2a3b4c06");

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private UsageResources resources;

	@Autowired
	private UsagePointRepository usagePointRepository;

	private final RequestPostProcessor admin =
			opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"));

	@BeforeEach
	void saveFixture() {
		usagePointRepository.saveAndFlush(usagePoint(Instant.now().getEpochSecond()));
	}

	@Test
	void usagePoints() throws Exception {
		assertValid("UsagePoint", USAGE_POINT, resources.usagePoints());
	}

	@Test
	void meterReadings() throws Exception {
		assertValid("MeterReading", METER_READING, resources.meterReadings());
	}

	@Test
	void readingTypes() throws Exception {
		assertValid("ReadingType", READING_TYPE, resources.readingTypes());
	}

	@Test
	void intervalBlocks() throws Exception {
		assertValid("IntervalBlock", BLOCK, resources.intervalBlocks());
	}

	@Test
	void usageSummaries() throws Exception {
		assertValid("UsageSummary", SUMMARY, resources.usageSummaries());
	}

	@Test
	void qualitySummaries() throws Exception {
		assertValid("ElectricPowerQualitySummary", QUALITY, resources.qualitySummaries());
	}

	private void assertValid(String path, UUID id, UsageResource<?> resource) throws Exception {
		String feed = read("/" + path + "?limit=1000");
		assertThat(feed).as("GET /%s", path)
				.contains("<atom:title>" + resource.feedTitle() + "</atom:title>", "urn:uuid:" + id);
		assertSchemaValid(feed, "/" + path);
		assertSchemaValid(read("/" + path + "/" + id), "/" + path + "/" + id);
	}

	private String read(String path) throws Exception {
		var response = mockMvc.perform(get(BASE + path).with(admin)).andReturn().getResponse();
		assertThat(response.getStatus()).as("GET %s", path).isEqualTo(200);
		return response.getContentAsString();
	}

	/** Valid, but for the test UsagePoint's incomplete ServiceCategory (as in the other schema tests). */
	private static void assertSchemaValid(String xml, String path) {
		EspiXmlSchemaValidator.Result validation = EspiXmlSchemaValidator.instance().validate(xml);
		assertThat(validation.issues())
				.as("GET %s\n%s", path, String.join("\n", EspiXmlSchemaValidator.describe(validation)))
				.filteredOn(issue -> issue.severity() != EspiXmlSchemaValidator.Severity.WARNING)
				.allSatisfy(issue -> assertThat(issue.message()).contains("ServiceCategory"));
	}

	/** An electricity UsagePoint with a MeterReading (its ReadingType and a block), a summary and a quality summary. */
	private static UsagePointEntity usagePoint(long now) {
		UsagePointEntity usagePoint = new UsagePointEntity();
		usagePoint.setId(USAGE_POINT);
		usagePoint.setServiceCategory(ServiceCategory.ELECTRICITY);
		usagePoint.setStatus((short) 1);

		ReadingTypeEntity readingType = new ReadingTypeEntity();
		readingType.setId(READING_TYPE);
		readingType.setAccumulationBehaviour("4");
		readingType.setCommodity("1");
		readingType.setFlowDirection("1");
		readingType.setIntervalLength(3_600L);
		readingType.setKind("12");
		readingType.setPowerOfTenMultiplier("-3");
		readingType.setUom("72");

		MeterReadingEntity meterReading = new MeterReadingEntity();
		meterReading.setId(METER_READING);
		meterReading.setUsagePoint(usagePoint);
		meterReading.setReadingType(readingType);

		IntervalBlockEntity block = new IntervalBlockEntity();
		block.setId(BLOCK);
		block.setMeterReading(meterReading);
		block.setInterval(new DateTimeInterval(DAY, now - DAY));
		IntervalReadingEntity reading = new IntervalReadingEntity();
		reading.setIntervalBlock(block);
		reading.setTimePeriod(new DateTimeInterval(3_600L, now - DAY));
		reading.setValue(1_250_000L);
		block.getIntervalReadings().add(reading);
		meterReading.getIntervalBlocks().add(block);
		usagePoint.getMeterReadings().add(meterReading);

		UsageSummaryEntity summary = new UsageSummaryEntity();
		summary.setId(SUMMARY);
		summary.setUsagePoint(usagePoint);
		summary.setBillingPeriod(new DateTimeInterval(30 * DAY, now - 30 * DAY));
		summary.setStatusTimeStamp(now);
		usagePoint.getUsageSummaries().add(summary);

		ElectricPowerQualitySummaryEntity quality = new ElectricPowerQualitySummaryEntity();
		quality.setId(QUALITY);
		quality.setUsagePoint(usagePoint);
		quality.setSummaryInterval(new DateTimeInterval(30 * DAY, now - 30 * DAY));
		quality.setMeasurementProtocol((short) 0);
		quality.setMainsVoltage(240_000L);
		quality.setFlickerPlt(0L);
		quality.setFlickerPst(0L);
		quality.setHarmonicVoltage(0L);
		quality.setLongInterruptions(0L);
		quality.setPowerFrequency(0L);
		quality.setRapidVoltageChanges(0L);
		quality.setShortInterruptions(0L);
		quality.setSupplyVoltageDips(0L);
		quality.setSupplyVoltageImbalance(0L);
		quality.setSupplyVoltageVariations(0L);
		quality.setTempOvervoltage(0L);
		usagePoint.getElectricPowerQualitySummaries().add(quality);
		return usagePoint;
	}
}
