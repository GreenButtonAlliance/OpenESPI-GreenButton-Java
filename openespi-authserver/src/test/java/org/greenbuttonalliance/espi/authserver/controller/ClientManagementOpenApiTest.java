/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.greenbuttonalliance.espi.authserver.dto.ClientManagementDTOs;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #332: {@code docs/openapi.yaml} describes the client-management requests and responses with the JSON names the
 * server reads and writes, so a client that follows it is not silently ignored.
 */
@DisplayName("docs/openapi.yaml client management schemas match the DTOs (#332)")
class ClientManagementOpenApiTest {

	private static Map<String, Object> spec() throws IOException {
		try (Reader reader = Files.newBufferedReader(Path.of("docs", "openapi.yaml"))) {
			return new Yaml().load(reader);
		}
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> child(Map<String, Object> node, String... path) {
		Map<String, Object> current = node;
		for (String key : path) {
			current = (Map<String, Object>) current.get(key);
			assertThat(current).as(String.join(".", path)).isNotNull();
		}
		return current;
	}

	private static List<String> jsonNames(Class<?> dto) {
		return Arrays.stream(dto.getDeclaredFields())
				.map(field -> field.getAnnotation(JsonProperty.class))
				.filter(java.util.Objects::nonNull)
				.map(JsonProperty::value)
				.toList();
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"CreateClientRequest", "UpdateClientRequest", "CreateClientResponse"})
	@DisplayName("each schema has exactly the DTO's JSON properties")
	void schemaHasTheDtoProperties(String name) throws Exception {
		Class<?> dto = Class.forName(ClientManagementDTOs.class.getName() + "$" + name);

		assertThat(child(spec(), "components", "schemas", name, "properties").keySet())
				.containsExactlyInAnyOrderElementsOf(jsonNames(dto));
	}

	@Test
	@DisplayName("authentication_methods lists exactly the methods the server accepts")
	void authenticationMethodsMatchTheServer() throws Exception {
		assertThat(child(spec(), "components", "schemas", "CreateClientRequest", "properties",
				"authentication_methods", "items").get("enum"))
				.asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
				.containsExactlyInAnyOrderElementsOf(OAuth2ClientManagementController.SUPPORTED_AUTHENTICATION_METHODS);
	}

	@Test
	@DisplayName("#332 review (round 4): client_name_prefix has the server's pattern")
	void clientNamePrefixPatternMatchesTheServer() throws Exception {
		assertThat(child(spec(), "components", "schemas", "CreateClientRequest", "properties", "client_name_prefix")
				.get("pattern"))
				.isEqualTo("^" + OAuth2ClientManagementController.CLIENT_ID_PREFIX.pattern() + "$");
	}

	@Test
	@SuppressWarnings("unchecked")
	@DisplayName("#344: the list's sortBy enum is exactly the server's sort columns, and its size maximum the server's")
	void listParametersMatchTheServer() throws Exception {
		List<Map<String, Object>> parameters = (List<Map<String, Object>>)
				child(spec(), "paths", "/admin/oauth2/clients", "get").get("parameters");
		Map<String, Map<String, Object>> schemas = new java.util.HashMap<>();
		parameters.forEach(parameter -> schemas.put((String) parameter.get("name"),
				(Map<String, Object>) parameter.get("schema")));

		assertThat(schemas).hasEntrySatisfying("sortBy", schema -> assertThat(schema.get("enum"))
						.asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
						.containsExactlyInAnyOrderElementsOf(OAuth2ClientManagementController.SORT_COLUMNS.keySet()))
				.hasEntrySatisfying("size", schema -> assertThat(schema.get("maximum"))
						.isEqualTo(OAuth2ClientManagementController.MAX_PAGE_SIZE));
	}

	@Test
	@DisplayName("POST answers 201 with CreateClientResponse and PUT 200 with SuccessResponse, as the server does")
	void responsesMatchTheServer() throws Exception {
		Map<String, Object> paths = child(spec(), "paths");

		assertThat(List.of(
				child(paths, "/admin/oauth2/clients", "post", "responses", "201", "content", "application/json",
						"schema").get("$ref"),
				child(paths, "/admin/oauth2/clients/{clientId}", "put", "responses", "200", "content",
						"application/json", "schema").get("$ref")))
				.containsExactly("#/components/schemas/CreateClientResponse", "#/components/schemas/SuccessResponse");
	}

	@Test
	@DisplayName("SuccessResponse has exactly the DTO's JSON properties")
	void successResponseMatches() throws Exception {
		assertThat(child(spec(), "components", "schemas", "SuccessResponse", "properties").keySet())
				.containsExactlyInAnyOrderElementsOf(jsonNames(ClientManagementDTOs.SuccessResponse.class));
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"PagedClientResponse,PagedClientResponse", "ClientDetails,ClientDetails",
			"UpdateClientStatusRequest,UpdateClientStatusRequest", "ClientManagementError,ErrorResponse"})
	@DisplayName("#343: each response and status-request schema has exactly the DTO's JSON properties")
	void responseSchemaHasTheDtoProperties(String schema, String dto) throws Exception {
		Class<?> type = Class.forName(ClientManagementDTOs.class.getName() + "$" + dto);

		assertThat(child(spec(), "components", "schemas", schema, "properties").keySet())
				.containsExactlyInAnyOrderElementsOf(jsonNames(type));
	}

	@Test
	@DisplayName("#343: the list and the detail answer the schemas the server writes")
	void listAndDetailAnswerTheServersSchemas() throws Exception {
		Map<String, Object> paths = child(spec(), "paths");

		assertThat(List.of(
				child(paths, "/admin/oauth2/clients", "get", "responses", "200", "content", "application/json",
						"schema").get("$ref"),
				child(paths, "/admin/oauth2/clients/{clientId}", "get", "responses", "200", "content",
						"application/json", "schema").get("$ref")))
				.containsExactly("#/components/schemas/PagedClientResponse", "#/components/schemas/ClientDetails");
	}

	@Test
	@DisplayName("#343: the spec describes exactly the admin client and token endpoints the controllers serve")
	void pathsAreExactlyTheControllersEndpoints() throws Exception {
		Map<String, Object> paths = child(spec(), "paths");
		java.util.Set<String> documented = new java.util.TreeSet<>();
		paths.forEach((path, operations) -> {
			if (path.startsWith("/admin/oauth2/")) {
				((Map<String, Object>) operations).keySet().forEach(method -> documented.add(method + " " + path));
			}
		});

		assertThat(documented).containsExactlyInAnyOrderElementsOf(served(OAuth2ClientManagementController.class,
				OAuthAdminController.class));
	}

	/** "method path" for every handler of the controllers, from their mapping annotations. */
	private static java.util.Set<String> served(Class<?>... controllers) {
		java.util.Set<String> served = new java.util.TreeSet<>();
		for (Class<?> controller : controllers) {
			String base = controller.getAnnotation(org.springframework.web.bind.annotation.RequestMapping.class)
					.value()[0];
			Map<String, Class<? extends java.lang.annotation.Annotation>> mappings = Map.of(
					"get", org.springframework.web.bind.annotation.GetMapping.class,
					"post", org.springframework.web.bind.annotation.PostMapping.class,
					"put", org.springframework.web.bind.annotation.PutMapping.class,
					"delete", org.springframework.web.bind.annotation.DeleteMapping.class);
			for (java.lang.reflect.Method handler : controller.getDeclaredMethods()) {
				mappings.forEach((method, type) -> {
					java.lang.annotation.Annotation mapping = handler.getAnnotation(type);
					if (mapping == null) {
						return;
					}
					String[] path = (String[]) org.springframework.core.annotation.AnnotationUtils.getValue(mapping, "path");
					if (path == null || path.length == 0) {
						path = (String[]) org.springframework.core.annotation.AnnotationUtils.getValue(mapping);
					}
					served.add(method + " " + base + (path == null || path.length == 0 ? "" : path[0]));
				});
			}
		}
		return served;
	}

	@Test
	@SuppressWarnings("unchecked")
	@DisplayName("#343: every $ref in the spec names a component that exists")
	void everyReferenceResolves() throws Exception {
		Map<String, Object> spec = spec();
		java.util.List<String> refs = new java.util.ArrayList<>();
		collectRefs(spec, refs);

		assertThat(refs).isNotEmpty().allSatisfy(ref -> {
			String[] parts = ref.substring("#/".length()).split("/");
			assertThat(child(spec, parts)).as(ref).isNotNull();
		});
	}

	@SuppressWarnings("unchecked")
	private static void collectRefs(Object node, java.util.List<String> refs) {
		if (node instanceof Map<?, ?> map) {
			map.forEach((key, value) -> {
				if ("$ref".equals(key)) {
					refs.add((String) value);
				} else {
					collectRefs(value, refs);
				}
			});
		} else if (node instanceof List<?> list) {
			list.forEach(item -> collectRefs(item, refs));
		}
	}
}
