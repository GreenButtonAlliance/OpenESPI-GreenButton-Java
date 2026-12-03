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

package org.greenbuttonalliance.espi.datacustodian.config;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The Function Block ids a token was granted: the {@code FB_<n>} authorities minted by
 * {@link EspiScopeOpaqueTokenIntrospector}, read as numbers for {@code ResourceFbPolicy} (#187).
 */
public final class GrantedFunctionBlocks {

	private static final Pattern FB_AUTHORITY = Pattern.compile("FB_\\d{1,3}");

	private GrantedFunctionBlocks() {
	}

	/**
	 * The ids of the authentication's {@code FB_<n>} authorities ({@code n} all digits); every other authority
	 * is ignored. No authentication grants nothing.
	 */
	public static Set<Integer> of(Authentication authentication) {
		Set<Integer> ids = new HashSet<>();
		if (authentication == null) {
			return Set.of();
		}
		for (GrantedAuthority granted : authentication.getAuthorities()) {
			String name = granted.getAuthority();
			if (name != null && FB_AUTHORITY.matcher(name).matches()) {
				ids.add(Integer.parseInt(name.substring(3)));
			}
		}
		return Set.copyOf(ids);
	}
}
