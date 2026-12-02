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

import org.greenbuttonalliance.espi.common.domain.usage.ElectricPowerQualitySummaryEntity;
import org.greenbuttonalliance.espi.common.domain.usage.IntervalBlockEntity;
import org.greenbuttonalliance.espi.common.domain.usage.MeterReadingEntity;
import org.greenbuttonalliance.espi.common.domain.usage.ReadingTypeEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsageSummaryEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ElectricPowerQualitySummaryRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.IntervalBlockRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.MeterReadingRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.ReadingTypeRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsageSummaryRepository;
import org.greenbuttonalliance.espi.common.scope.EspiResource;
import org.greenbuttonalliance.espi.common.service.impl.ElectricPowerQualitySummaryExportService;
import org.greenbuttonalliance.espi.common.service.impl.IntervalBlockExportService;
import org.greenbuttonalliance.espi.common.service.impl.MeterReadingExportService;
import org.greenbuttonalliance.espi.common.service.impl.ReadingTypeExportService;
import org.greenbuttonalliance.espi.common.service.impl.UsageExportService;
import org.greenbuttonalliance.espi.common.service.impl.UsageSummaryExportService;
import org.greenbuttonalliance.espi.datacustodian.web.api.SubscriptionAccess.Reader;
import org.springframework.stereotype.Component;

/**
 * The six usage resources the {@link ResourceEngine} serves (#187): for each, its feed title, export service, the
 * admin's page, the rows a customer token may read, the lookup of one row and its Atom entry ({@link UsageEntries}).
 */
@Component
public class UsageResources {

	private final UsageResource<UsagePointEntity> usagePoints;
	private final UsageResource<MeterReadingEntity> meterReadings;
	private final UsageResource<ReadingTypeEntity> readingTypes;
	private final UsageResource<IntervalBlockEntity> intervalBlocks;
	private final UsageResource<UsageSummaryEntity> usageSummaries;
	private final UsageResource<ElectricPowerQualitySummaryEntity> qualitySummaries;

	public UsageResources(UsageEntries usageEntries,
						  UsagePointRepository usagePointRepository, UsageExportService usageExportService,
						  MeterReadingRepository meterReadingRepository,
						  MeterReadingExportService meterReadingExportService,
						  ReadingTypeRepository readingTypeRepository, ReadingTypeExportService readingTypeExportService,
						  IntervalBlockRepository intervalBlockRepository,
						  IntervalBlockExportService intervalBlockExportService,
						  UsageSummaryRepository usageSummaryRepository,
						  UsageSummaryExportService usageSummaryExportService,
						  ElectricPowerQualitySummaryRepository qualitySummaryRepository,
						  ElectricPowerQualitySummaryExportService qualitySummaryExportService) {
		usagePoints = new UsageResource<>(EspiResource.USAGE_POINT, "UsagePoint Feed", usageExportService,
				page -> usagePointRepository.findAll(page).getContent(), Reader::usagePoints, Reader::usagePoint,
				usageEntries::usagePoint);
		meterReadings = new UsageResource<>(EspiResource.METER_READING, "MeterReading Feed", meterReadingExportService,
				page -> meterReadingRepository.findAll(page).getContent(), Reader::meterReadings, Reader::meterReading,
				usageEntries::meterReading);
		readingTypes = new UsageResource<>(EspiResource.READING_TYPE, "ReadingType Feed", readingTypeExportService,
				page -> readingTypeRepository.findAll(page).getContent(), Reader::readingTypes, Reader::readingType,
				usageEntries::readingType);
		intervalBlocks = new UsageResource<>(EspiResource.INTERVAL_BLOCK, "IntervalBlock Feed",
				intervalBlockExportService, page -> intervalBlockRepository.findAll(page).getContent(),
				Reader::intervalBlocks, Reader::intervalBlock,
				(reader, base, block) -> usageEntries.intervalBlock(base, block));
		usageSummaries = new UsageResource<>(EspiResource.USAGE_SUMMARY, "UsageSummary Feed",
				usageSummaryExportService, page -> usageSummaryRepository.findAll(page).getContent(),
				Reader::usageSummaries, Reader::usageSummary,
				(reader, base, summary) -> usageEntries.usageSummary(base, summary));
		qualitySummaries = new UsageResource<>(EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY,
				"ElectricPowerQualitySummary Feed", qualitySummaryExportService,
				page -> qualitySummaryRepository.findAll(page).getContent(),
				Reader::qualitySummaries, Reader::qualitySummary,
				(reader, base, summary) -> usageEntries.qualitySummary(base, summary));
	}

	public UsageResource<UsagePointEntity> usagePoints() {
		return usagePoints;
	}

	public UsageResource<MeterReadingEntity> meterReadings() {
		return meterReadings;
	}

	public UsageResource<ReadingTypeEntity> readingTypes() {
		return readingTypes;
	}

	public UsageResource<IntervalBlockEntity> intervalBlocks() {
		return intervalBlocks;
	}

	public UsageResource<UsageSummaryEntity> usageSummaries() {
		return usageSummaries;
	}

	public UsageResource<ElectricPowerQualitySummaryEntity> qualitySummaries() {
		return qualitySummaries;
	}
}
