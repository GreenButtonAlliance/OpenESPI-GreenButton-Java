/*
 *
 *    Copyright (c) 2018-2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.datacustodian.sample;

import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.IntervalBlockRepository;
import org.greenbuttonalliance.espi.common.xml.EspiXmlSchemaValidator;
import org.greenbuttonalliance.espi.datacustodian.security.DevSandboxAdminSeedRunner;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.opaqueToken;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The {@code local} sample dataset (#253) against the real Flyway H2 schema ({@code test} wins over
 * {@code local} for the datasource, so the schema is migrated and validated, not generated): every seeded
 * ESPI feed marshals its entries, and the customer can log in. This is the real-data guard #247 asked for.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"local", "test"})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Local sample data seed (#253)")
class LocalSampleDataSeedRunnerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private LocalSampleDataSeedRunner runner;

    @Autowired
    private UsagePointRepository usagePointRepository;

    @Autowired
    private IntervalBlockRepository intervalBlockRepository;

    @Autowired
    private RetailCustomerRepository retailCustomerRepository;

    @Autowired
    private PasswordEncoder customerPasswordEncoder;

    @Autowired
    private ApplicationInformationRepository applicationInformationRepository;

    @Autowired
    private CustodianIdGenerator ids;

    @Autowired
    private DevSandboxAdminSeedRunner adminSeedRunner;

    /**
     * Asserts on the seeded entries' ids, not on entry counts: every Spring test context in the module shares
     * the in-memory {@code testdb}, so other tests may have added rows of the same type.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "UsagePoint, 1", "MeterReading, 1", "ReadingType, 1", "IntervalBlock, 2", "UsageSummary, 1",
            "ElectricPowerQualitySummary, 1", "ApplicationInformation, 1", "Customer, 1", "CustomerAccount, 1"})
    @DisplayName("each seeded ESPI feed marshals its sample entries for the DataCustodian admin")
    void feedsReturnSampleEntries(String resource, int entries) throws Exception {
        String xml = mockMvc.perform(get("/espi/1_1/resource/" + resource)
                        .with(opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<String> seededEntryIds = expectedIds().get(resource).stream()
                .map(id -> "<atom:id>urn:uuid:" + id + "</atom:id>")
                .toList();
        assertThat(seededEntryIds).hasSize(entries);
        assertThat(xml).contains(seededEntryIds);
    }

    /**
     * #372: the sample ids are business-key ids in the custodian namespace, from the fixed sample keys, computed
     * here independently of the runner.
     */
    private Map<String, List<UUID>> expectedIds() {
        UUID usagePoint = ids.usagePointId("sample-service-point-1");
        UUID meterReading = ids.meterReadingId(usagePoint, "sample-channel-1");
        UUID supplier = ids.serviceSupplierId("utility:sample-utility");
        return Map.of(
                "UsagePoint", List.of(usagePoint),
                "MeterReading", List.of(meterReading),
                "ReadingType", List.of(ids.readingTypeId("sample-reading-type-1")),
                "IntervalBlock", List.of(ids.intervalBlockId(meterReading, LocalSampleDataSeedRunner.START),
                        ids.intervalBlockId(meterReading, LocalSampleDataSeedRunner.START + LocalSampleDataSeedRunner.DAY)),
                "UsageSummary", List.of(ids.usageSummaryId(usagePoint, "billing", LocalSampleDataSeedRunner.START)),
                "ElectricPowerQualitySummary",
                List.of(ids.electricPowerQualitySummaryId(usagePoint, "epqs-monthly", LocalSampleDataSeedRunner.START)),
                "ApplicationInformation", List.of(ids.applicationInformationId(LocalSampleDataSeedRunner.THIRD_PARTY_CLIENT_ID)),
                "Customer", List.of(ids.customerId("sample-customer-1")),
                "CustomerAccount", List.of(ids.customerAccountId(supplier, "SAMPLE-ACCT-0001")));
    }

    @Test
    @DisplayName("the sample Third Party application, as the DataCustodian admin reads it, is schema-valid (#251)")
    void sampleApplicationIsSchemaValid() throws Exception {
        String url = "/espi/1_1/resource/ApplicationInformation/"
                + ids.applicationInformationId(LocalSampleDataSeedRunner.THIRD_PARTY_CLIENT_ID);

        String xml = mockMvc.perform(get(url)
                        .with(opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(xml)
                .contains("registration_client_uri>http://localhost:8081/DataCustodian" + url + "<")
                .contains("client_secret_expires_at>0<")
                .satisfies(entry -> assertThat(EspiXmlSchemaValidator.instance().validate(entry).issues()).isEmpty());
    }

    @Test
    @Transactional
    @DisplayName("the sample Third Party application registers the three client access token scopes (#202)")
    void sampleApplicationRegistersTheClientAccessTokenScopes() {
        assertThat(applicationInformationRepository.findById(
                ids.applicationInformationId(LocalSampleDataSeedRunner.THIRD_PARTY_CLIENT_ID)))
                .hasValueSatisfying(app -> assertThat(app.getScope())
                        .contains("FB=34_35", "FB=66_67", "FB=34_35_66_67"));
    }

    @Test
    @DisplayName("the seeded agreement, location and meter are keyed by their sample business keys (#372)")
    void customerResourcesAreKeyedByTheirBusinessKeys() {
        assertThat(runner.sampleResourceIds()).contains(
                ids.customerAgreementId(ids.serviceSupplierId("utility:sample-utility"), "SAMPLE-AGR-0001"),
                ids.serviceLocationId("sample-premise-1"),
                ids.meterId("sample-meter-1"),
                ids.localTimeParametersId("sample-time-config-1"));
    }

    @Test
    @Transactional
    @DisplayName("customer/customer owns the sample UsagePoint: 2 daily blocks of 24 hourly readings")
    void customerOwnsUsagePointWithHourlyReadings() {
        assertThat(retailCustomerRepository.findByUsername(LocalSampleDataSeedRunner.CUSTOMER_USERNAME))
                .hasValueSatisfying(customer -> assertThat(customer)
                        .extracting(RetailCustomerEntity::getRole, c -> customerPasswordEncoder.matches("customer", c.getPassword()))
                        .containsExactly(RetailCustomerEntity.ROLE_USER, true));
        assertThat(usagePointRepository.findById(expectedIds().get("UsagePoint").getFirst()))
                .hasValueSatisfying(usagePoint -> assertThat(usagePoint.getRetailCustomer().getUsername())
                        .isEqualTo(LocalSampleDataSeedRunner.CUSTOMER_USERNAME));
        assertThat(intervalBlockRepository.findAllById(expectedIds().get("IntervalBlock")))
                .hasSize(LocalSampleDataSeedRunner.DAYS)
                .allSatisfy(block -> assertThat(block.getIntervalReadings()).hasSize(24));
    }

    @Test
    @DisplayName("the seeded customer and admin are keyed by their party ids (#368)")
    void seededRowsAreKeyedByTheirPartyIds() {
        assertThat(retailCustomerRepository.findById(ids.retailCustomerId(LocalSampleDataSeedRunner.CUSTOMER_PARTY_ID)))
                .hasValueSatisfying(customer -> assertThat(customer)
                        .extracting(RetailCustomerEntity::getUsername, RetailCustomerEntity::getPartyId)
                        .containsExactly(LocalSampleDataSeedRunner.CUSTOMER_USERNAME, "4800000000001"));
        assertThat(retailCustomerRepository.findById(ids.retailCustomerId("user:admin")))
                .hasValueSatisfying(admin -> assertThat(admin)
                        .extracting(RetailCustomerEntity::getUsername, RetailCustomerEntity::getRole)
                        .containsExactly("admin", RetailCustomerEntity.ROLE_CUSTODIAN));
    }

    @Test
    @DisplayName("a second run of the admin seed is a no-op that names no party id (#368)")
    void adminSeedReRunIsANoOp(CapturedOutput output) {
        long before = retailCustomerRepository.count();

        adminSeedRunner.run();

        assertThat(retailCustomerRepository.count()).isEqualTo(before);
        assertThat(output.getAll()).doesNotContain("user:admin");
    }

    @Test
    @DisplayName("is idempotent and uses stable ids")
    void idempotentWithStableIds() throws Exception {
        long before = usagePointRepository.count();

        runner.run();

        assertThat(usagePointRepository.count()).isEqualTo(before);
        assertThat(runner.sampleResourceIds()).doesNotHaveDuplicates()
                .contains(expectedIds().get("UsagePoint").getFirst());
    }
}
