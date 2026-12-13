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

package org.greenbuttonalliance.espi.common.mapper.usage;

import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.dto.usage.AuthorizationDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AuthorizationMapper}'s status and expiry (#412). ESPI's {@code AuthorizationStatus} (espi.xsd) has three
 * codes: 0 Revoked, 1 Active, 2 Denied. The entity keeps ACTIVE, REVOKED, EXPIRED and PENDING; an EXPIRED
 * Authorization exports as 0 (owner, 2026-12-10), and a PENDING one is never exported. The entity's
 * {@code expiresIn} is epoch milliseconds; ESPI {@code expires_at} is epoch seconds.
 */
@DisplayName("AuthorizationMapper status and expires_at (#412)")
class AuthorizationMapperTest {

	private final AuthorizationMapper mapper = new AuthorizationMapperImpl();

	@ParameterizedTest(name = "{0} exports as {1}")
	@CsvSource({ "ACTIVE, 1", "REVOKED, 0", "EXPIRED, 0" })
	@DisplayName("a stored status exports as its ESPI AuthorizationStatus code")
	void statusExportsAsEspiCode(String stored, short code) {
		AuthorizationEntity entity = new AuthorizationEntity();
		entity.setStatus(stored);

		assertThat(mapper.toDto(entity)).extracting(AuthorizationDto::getStatus).isEqualTo(code);
	}

	@Test
	@DisplayName("an ACTIVE Authorization whose expiry has passed exports as 0 (Revoked); one still valid as 1")
	void lapsedActiveExportsAsRevoked() {
		AuthorizationEntity lapsed = new AuthorizationEntity();
		lapsed.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		lapsed.setExpiresIn(System.currentTimeMillis() - 3_600_000L);
		AuthorizationEntity valid = new AuthorizationEntity();
		valid.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		valid.setExpiresIn(System.currentTimeMillis() + 3_600_000L);

		assertThat(List.of(mapper.toDto(lapsed), mapper.toDto(valid)))
				.extracting(AuthorizationDto::getStatus)
				.containsExactly((short) 0, (short) 1);
	}

	@Test
	@DisplayName("a PENDING Authorization has no ESPI code and is refused with a fixed message")
	void pendingIsRefused() {
		AuthorizationEntity entity = new AuthorizationEntity();
		entity.setStatus(AuthorizationEntity.STATUS_PENDING);

		assertThatThrownBy(() -> mapper.toDto(entity))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Authorization status has no ESPI AuthorizationStatus code");
	}

	@ParameterizedTest(name = "{0} imports as {1}")
	@CsvSource({ "1, ACTIVE", "0, REVOKED", "2, REVOKED" })
	@DisplayName("an ESPI AuthorizationStatus code imports as a stored status")
	void codeImportsAsStatus(short code, String stored) {
		AuthorizationDto dto = new AuthorizationDto();
		dto.setStatus(code);

		assertThat(mapper.toEntity(dto)).extracting(AuthorizationEntity::getStatus).isEqualTo(stored);
	}

	@Test
	@DisplayName("an unknown ESPI code is refused with a fixed message")
	void unknownCodeIsRefused() {
		AuthorizationDto dto = new AuthorizationDto();
		dto.setStatus((short) 7);

		assertThatThrownBy(() -> mapper.toEntity(dto))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Unknown ESPI AuthorizationStatus code");
	}

	@Test
	@DisplayName("expiresIn (epoch milliseconds) exports as expires_at (epoch seconds), and back")
	void expiresAtIsEpochSeconds() {
		AuthorizationEntity entity = new AuthorizationEntity();
		entity.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		entity.setExpiresIn(1_797_012_000_123L);

		AuthorizationDto dto = mapper.toDto(entity);

		assertThat(dto).extracting(AuthorizationDto::getExpiresIn).isEqualTo(1_797_012_000L);
		assertThat(mapper.toEntity(dto)).extracting(AuthorizationEntity::getExpiresIn).isEqualTo(1_797_012_000_000L);
	}

	@Test
	@DisplayName("no status or expiry maps to none")
	void nullsStayNull() {
		AuthorizationEntity entity = new AuthorizationEntity();
		entity.setStatus(null);

		assertThat(mapper.toDto(entity)).extracting(AuthorizationDto::getStatus, AuthorizationDto::getExpiresIn)
				.containsExactly(null, null);
	}
}
