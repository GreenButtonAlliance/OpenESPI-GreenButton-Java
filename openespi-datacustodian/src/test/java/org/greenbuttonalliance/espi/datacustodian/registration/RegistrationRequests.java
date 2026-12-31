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

package org.greenbuttonalliance.espi.datacustodian.registration;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The registration back-channel's request fixtures (repo-root {@code contracts/}, #251), as trees a test can change. */
public final class RegistrationRequests {

	/** The fixtures' {@code client_id}. */
	public static final String CLIENT_ID = "163310ec-44e2-54ed-b035-ae16a66f2607";
	public static final String CLIENT_SECRET = "example-client-secret-not-for-deployment";
	/** The grant key and token of the registration, and those of the token that replaces it. */
	public static final String GRANT_KEY = "6cec41a1-6ff3-590e-bed6-83277497c33c";
	public static final String TOKEN = "example-registration-access-token-1";
	public static final String NEW_GRANT_KEY = "d5887b84-7f77-5c9a-8536-550fac902a30";
	public static final String NEW_TOKEN = "example-registration-access-token-2";

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private RegistrationRequests() {
	}

	/** The body of {@code POST application-information}, every optional member included. */
	public static ObjectNode application() {
		return read("backchannel-application-information-request.json");
	}

	/** The body of {@code POST registration-tokens}. */
	public static ObjectNode token() {
		return read("backchannel-registration-token-request.json");
	}

	public static <T> T as(ObjectNode body, Class<T> type) {
		return MAPPER.treeToValue(body, type);
	}

	private static ObjectNode read(String name) {
		Path fromModule = Path.of("..", "contracts");
		Path contracts = Files.isDirectory(fromModule) ? fromModule : Path.of("contracts");
		try {
			return (ObjectNode) MAPPER.readTree(Files.readString(contracts.resolve(name)));
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
