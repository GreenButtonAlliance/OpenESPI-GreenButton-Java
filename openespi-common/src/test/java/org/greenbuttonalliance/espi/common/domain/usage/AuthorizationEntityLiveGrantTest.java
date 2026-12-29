package org.greenbuttonalliance.espi.common.domain.usage;

import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("AuthorizationEntity live-grant rule (#415)")
class AuthorizationEntityLiveGrantTest {

	private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
	private static final long YEAR = 365L * 24 * 3600;

	private static AuthorizationEntity grant(Long start, Long duration, String status, Long expiresInMillis) {
		AuthorizationEntity entity = new AuthorizationEntity();
		entity.setAuthorizedPeriod(start == null && duration == null ? null : new DateTimeInterval(duration, start));
		entity.setStatus(status);
		entity.setExpiresIn(expiresInMillis);
		return entity;
	}

	private static AuthorizationEntity live(Long duration) {
		return grant(START.getEpochSecond(), duration, AuthorizationEntity.STATUS_ACTIVE,
				START.plus(Duration.ofDays(3650)).toEpochMilli());
	}

	@Nested
	class IsLive {
		@Test
		void insideTermWithLiveTokenIsLive() {
			AuthorizationEntity entity = live(YEAR);
			assertThat(entity.isLive(START.plusSeconds(60))).isTrue();
		}

		@Test
		void afterTermEndsIsNotLive() {
			AuthorizationEntity entity = live(YEAR);
			assertThat(entity.isLive(START.plusSeconds(YEAR))).isFalse();
		}

		@Test
		void beforeStartIsNotLive() {
			AuthorizationEntity entity = live(YEAR);
			assertThat(entity.isLive(START.minusSeconds(1))).isFalse();
		}

		@Test
		void durationZeroIsNoEndAndStaysLive() {
			AuthorizationEntity entity = live(0L);
			assertThat(entity.isLive(START.plus(Duration.ofDays(3650)).minusSeconds(1))).isTrue();
		}

		@Test
		void nullPeriodIsNotInsideTermAndNotLive() {
			AuthorizationEntity entity = grant(null, null, AuthorizationEntity.STATUS_ACTIVE,
					START.plus(Duration.ofDays(3650)).toEpochMilli());
			assertThat(entity)
					.returns(false, e -> e.insideTerm(START.plusSeconds(60)))
					.returns(false, e -> e.isLive(START.plusSeconds(60)));
		}

		@Test
		void nullExpiresInIsNotLive() {
			AuthorizationEntity entity = grant(START.getEpochSecond(), YEAR, AuthorizationEntity.STATUS_ACTIVE, null);
			assertThat(entity.isLive(START.plusSeconds(60))).isFalse();
		}

		@Test
		void expiredTokenIsNotLive() {
			AuthorizationEntity entity = grant(START.getEpochSecond(), YEAR, AuthorizationEntity.STATUS_ACTIVE,
					START.plusSeconds(30).toEpochMilli());
			assertThat(entity.isLive(START.plusSeconds(60))).isFalse();
		}

		@Test
		void aTermWhoseEndOverflowsIsNotInsideTermAndNotLive() {
			// start + duration overflows a long: fails closed, never wraps to a negative end or throws
			AuthorizationEntity entity = grant(START.getEpochSecond(), Long.MAX_VALUE, AuthorizationEntity.STATUS_ACTIVE,
					START.plus(Duration.ofDays(3650)).toEpochMilli());
			assertThat(entity)
					.returns(false, e -> e.insideTerm(START.plusSeconds(60)))
					.returns(false, e -> e.isLive(START.plusSeconds(60)));
		}

		@Test
		void revokedIsNotLive() {
			AuthorizationEntity entity = grant(START.getEpochSecond(), YEAR, AuthorizationEntity.STATUS_REVOKED,
					START.plus(Duration.ofDays(3650)).toEpochMilli());
			assertThat(entity.isLive(START.plusSeconds(60))).isFalse();
		}
	}

	@Nested
	class ExtendExpiry {
		@Test
		void laterValueIsStored() {
			AuthorizationEntity entity = grant(null, null, AuthorizationEntity.STATUS_ACTIVE, 1_000L);
			boolean changed = entity.extendExpiry(Instant.ofEpochMilli(2_000L));
			assertThat(entity).returns(true, e -> changed).returns(2_000L, AuthorizationEntity::getExpiresIn);
		}

		@Test
		void earlierValueIsIgnored() {
			AuthorizationEntity entity = grant(null, null, AuthorizationEntity.STATUS_ACTIVE, 2_000L);
			boolean changed = entity.extendExpiry(Instant.ofEpochMilli(1_000L));
			assertThat(entity).returns(false, e -> changed).returns(2_000L, AuthorizationEntity::getExpiresIn);
		}

		@Test
		void firstValueOnNullIsStored() {
			AuthorizationEntity entity = grant(null, null, AuthorizationEntity.STATUS_ACTIVE, null);
			boolean changed = entity.extendExpiry(Instant.ofEpochMilli(1_000L));
			assertThat(entity).returns(true, e -> changed).returns(1_000L, AuthorizationEntity::getExpiresIn);
		}
	}
}
