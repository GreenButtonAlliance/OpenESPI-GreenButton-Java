/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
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
import java.net.URI;
import java.net.URISyntaxException;

/**
 * A URI the DC itself sends requests to (#251): absolute, {@code http} or {@code https}, with a host, and neither
 * userinfo nor a fragment. It checks the shape only: https alone is #298, and internal addresses and redirects are
 * refused by {@link org.greenbuttonalliance.espi.datacustodian.notification.NotificationSender} when it connects,
 * because what a name resolves to can change after registration. A null is left to {@code @NotBlank}.
 */
@Documented
@Constraint(validatedBy = HttpUri.Validator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface HttpUri {

	String message() default "must be an absolute http or https URI with a host, no userinfo and no fragment";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	/** Accepts null (left to {@code @NotBlank}). */
	class Validator implements ConstraintValidator<HttpUri, String> {
		@Override
		public boolean isValid(String value, ConstraintValidatorContext context) {
			return value == null || isHttpUri(value);
		}

		/** The same rule for the notification sender, whose address can also come from the custodian's page. */
		public static boolean isHttpUri(String value) {
			URI uri;
			try {
				uri = new URI(value);
			}
			catch (URISyntaxException e) {
				return false;
			}
			// getHost() is null for an authority that is not host[:port]; "@" also covers an empty userinfo
			return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
					&& uri.getHost() != null
					&& uri.getRawAuthority().indexOf('@') < 0
					&& uri.getRawFragment() == null;
		}
	}
}
