/*
 * Copyright (c) 2027 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.common.repositories.usage;

import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;

import java.util.UUID;

/** An Authorization's URIs, without its tokens: read where the tokens are not needed, so none is decrypted. */
public record AuthorizationUris(UUID id, GrantType grantType, String authorizationURI, String resourceURI,
								String customerResourceURI) {
}
