/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** #351 (and #345, which it generalises): the parameter for a column that is an enum on PostgreSQL. */
@DisplayName("EnumParameters (#351)")
class EnumParametersTest {

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', value = {"PostgreSQL|CAST(? AS security_level_type)", "MySQL|?", "H2|?", "|?"})
	@DisplayName("the text is cast to PostgreSQL's enum type there, and taken as it is elsewhere")
	void parameterForTheDatabase(String productName, String parameter) {
		assertThat(EnumParameters.forDatabase(productName).of(EnumParameters.SECURITY_LEVEL_TYPE)).isEqualTo(parameter);
	}

	@Test
	@DisplayName("the H2 database's own product name gives the plain parameter")
	void parameterFromTheDataSource() {
		JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:enum-parameters-351", "sa", ""));

		assertThat(EnumParameters.forDatabase(jdbc).of(EnumParameters.CLIENT_STATUS_TYPE)).isEqualTo("?");
	}

	@Test
	@DisplayName("a database whose product cannot be read fails at once, rather than guessing")
	void unreadableDatabaseFails() {
		assertThatThrownBy(() -> EnumParameters.forDatabase(mock(JdbcTemplate.class)))
				.isInstanceOf(IllegalStateException.class);
	}
}
