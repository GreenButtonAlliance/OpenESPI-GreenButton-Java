/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Instant;

/**
 * A back-channel {@link Instant} no later than 9999-12-31T23:59:59Z (#415), so every conversion of it (epoch
 * milliseconds included) stays in range and an extreme value is the endpoint's fixed 400, never a 500. A null is
 * left to {@code @NotNull}.
 */
@Documented
@Constraint(validatedBy = NotAfterYear9999.Validator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface NotAfterYear9999 {

	/** The last second of year 9999. */
	Instant LATEST = Instant.ofEpochSecond(253_402_300_799L);

	String message() default "must not be after 9999-12-31T23:59:59Z";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	/** Accepts null (left to {@code @NotNull}) and any instant up to {@link #LATEST}. */
	class Validator implements ConstraintValidator<NotAfterYear9999, Instant> {
		@Override
		public boolean isValid(Instant value, ConstraintValidatorContext context) {
			return value == null || !value.isAfter(LATEST);
		}
	}
}
