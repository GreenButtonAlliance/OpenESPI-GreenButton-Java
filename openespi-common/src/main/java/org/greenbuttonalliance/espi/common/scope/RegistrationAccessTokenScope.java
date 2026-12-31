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

package org.greenbuttonalliance.espi.common.scope;

/**
 * The scope of a Third Party's registration access token (#251): it opens the Third Party's own
 * ApplicationInformation and nothing else. The Authorization Server does not depend on openespi-common and holds its
 * own copy of the string.
 */
public final class RegistrationAccessTokenScope {

	/** The scope string as a client requests it and a token carries it. */
	public static final String VALUE = "FB=36_40";

	private static final String KEY = "FB=";

	private RegistrationAccessTokenScope() {
	}

	/**
	 * True for the registration access token scope only: the {@code FB=} key matches ignoring case, the rest must be
	 * exact (the rule of {@link ClientAccessTokenScope#of}).
	 */
	public static boolean matches(String scope) {
		return scope != null && scope.regionMatches(true, 0, KEY, 0, KEY.length())
				&& VALUE.substring(KEY.length()).equals(scope.substring(KEY.length()));
	}
}
