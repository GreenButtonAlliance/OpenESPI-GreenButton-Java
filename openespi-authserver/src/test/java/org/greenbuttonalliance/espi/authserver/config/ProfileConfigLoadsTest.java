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

package org.greenbuttonalliance.espi.authserver.config;

import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.handoff.ConfiguredSecretGuard;
import org.greenbuttonalliance.espi.handoff.SignedHandoffCodec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.actuate.autoconfigure.endpoint.PropertiesEndpointAccessResolver;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.EndpointId;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Every AS profile's configuration loads the way Spring Boot loads it at startup (#271). Each of these stops the AS
 * before it serves a request:
 * <ul>
 *   <li>a duplicate YAML key;</li>
 *   <li>{@code spring.profiles.active} or {@code include} in a profile-specific file;</li>
 *   <li>an actuator endpoint with both the removed {@code enabled} key and the {@code access} key.</li>
 * </ul>
 * The profiles are every {@code application-<profile>} file in this module's {@code src/main/resources} and the
 * Docker image's {@code docker/config} (surefire runs in the module directory), so a new profile file is covered
 * without changing this test. The test resources are not read.
 */
@DisplayName("Every AS profile's configuration loads (#271)")
class ProfileConfigLoadsTest {

	private static final Path RESOURCES = Path.of("src", "main", "resources");
	private static final Path DOCKER_CONFIG = Path.of("docker", "config");
	private static final Pattern PROFILE_FILE = Pattern.compile("application-(.+)\\.(ya?ml|properties)");
	private static final String HANDOFF_KEY = "espi.handoff.signing-key";
	private static final String BACKCHANNEL_SECRET = "espi.backchannel.client-secret";
	private static final String POOL_AUTO_COMMIT = "spring.datasource.hikari.auto-commit";
	private static final String PROVIDER_DISABLES_AUTO_COMMIT =
			"spring.jpa.properties.hibernate.connection.provider_disables_autocommit";
	private static final Pattern ENDPOINT_KEY = Pattern.compile("management\\.endpoint\\.([a-z0-9-]+)\\..+");

	static List<String> profiles() throws IOException {
		List<String> profiles = Stream.concat(profilesIn(RESOURCES).stream(), profilesIn(DOCKER_CONFIG).stream())
				.distinct().sorted().toList();
		assertThat(profiles).as("profile files found").contains("prod", "docker");
		return profiles;
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("profiles")
	@DisplayName("the profile loads as SPRING_PROFILES_ACTIVE would load it, actuator endpoint access included")
	void profileLoads(String profile) {
		StandardEnvironment environment = load(profile);
		PropertiesEndpointAccessResolver access = new PropertiesEndpointAccessResolver(environment);
		configuredEndpoints(environment).forEach(id -> access.accessFor(EndpointId.of(id), Access.UNRESTRICTED));

		assertThat(environment.getActiveProfiles()).containsExactly(profile);
	}

	/**
	 * #251: the AS keeps the pool's auto-commit on, because Spring's JDBC repositories write outside a transaction.
	 * {@code provider_disables_autocommit} tells Hibernate that the pool has already turned it off, so Hibernate would
	 * not, and a registration or a token renewal could neither lock a row nor roll back.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource("profiles")
	@DisplayName("Hibernate turns auto-commit off for a transaction, because the pool keeps it on")
	void transactionsAreTransactions(String profile) {
		StandardEnvironment environment = load(profile);

		assertThat(environment.getProperty(POOL_AUTO_COMMIT, Boolean.class, true)).as(POOL_AUTO_COMMIT).isTrue();
		assertThat(environment.getProperty(PROVIDER_DISABLES_AUTO_COMMIT, Boolean.class, false))
				.as(PROVIDER_DISABLES_AUTO_COMMIT).isFalse();
	}

	/**
	 * GHSA-4h4v-hh24-64hj: the base configuration turns on no profile, so a packaged jar started without
	 * SPRING_PROFILES_ACTIVE is held to the deployment rule: no default secret, and the dev values refused.
	 */
	@Test
	@DisplayName("a jar started without a profile has no active profile and no default secret")
	void noProfileIsADeployment() {
		StandardEnvironment environment = loadWithoutProfile();

		assertThat(environment.getActiveProfiles()).isEmpty();
		// The values the base configuration resolves to, given to the beans that check them: any default at all fails.
		assertThatThrownBy(() -> new SignedHandoffCodec(environment.getProperty(HANDOFF_KEY, ""), environment))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage(HANDOFF_KEY + " is required (set ESPI_HANDOFF_SIGNING_KEY)");
		assertThatThrownBy(() -> new DataCustodianBackchannelClient("http://dc.example", "as-backchannel",
				environment.getProperty(BACKCHANNEL_SECRET, ""), environment))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage(BACKCHANNEL_SECRET + " is required (set ESPI_BACKCHANNEL_CLIENT_SECRET)");
	}

	/**
	 * #462: the AS writes failure details, grant keys and Hibernate's bound values (tokens) below {@code INFO} only, so
	 * no configuration a deployed server can start with sets any logger below it. Spring Boot applies the longest
	 * matching logger name, so a level in the base file counts for every profile that does not repeat that name.
	 */
	@Test
	@DisplayName("only the dev profiles log below INFO; a server started without a profile does not")
	void deployedServersLogAtInfo() throws IOException {
		Map<String, StandardEnvironment> deployed = new LinkedHashMap<>();
		deployed.put("no profile", loadWithoutProfile());
		profiles().stream().filter(profile -> !ConfiguredSecretGuard.DEV_PROFILES.contains(profile))
				.forEach(profile -> deployed.put(profile, load(profile)));

		assertThat(deployed).containsKeys("no profile", "prod", "docker")
				.allSatisfy((profile, environment) -> assertThat(belowInfo(environment)).as(profile).isEmpty());
	}

	/** The {@code logging.level.*} keys set below {@code INFO}, with their level. */
	private static List<String> belowInfo(StandardEnvironment environment) {
		return environment.getPropertySources().stream()
				.filter(EnumerablePropertySource.class::isInstance)
				.flatMap(source -> Arrays.stream(((EnumerablePropertySource<?>) source).getPropertyNames()))
				.filter(name -> name.startsWith("logging.level.")).distinct()
				.map(name -> name + "=" + environment.getProperty(name))
				.filter(setting -> setting.toUpperCase(Locale.ROOT).matches(".*=(DEBUG|TRACE|ALL)"))
				.toList();
	}

	/** Only the jar's own configuration: not the developer's shell (SPRING_PROFILES_ACTIVE, a secret) or -D flags. */
	private static StandardEnvironment loadWithoutProfile() {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		environment.getPropertySources().addFirst(new MapPropertySource("no profile", Map.of(
				"spring.config.location", "file:src/main/resources/")));
		ConfigDataEnvironmentPostProcessor.applyTo(environment, new DefaultResourceLoader(),
				new DefaultBootstrapContext());
		return environment;
	}

	static StandardEnvironment load(String profile) {
		StandardEnvironment environment = new StandardEnvironment();
		// As SpringApplication does: Boot's conversions (e.g. "read-only" -> Access.READ_ONLY).
		environment.setConversionService(new ApplicationConversionService());
		environment.getPropertySources().addFirst(new MapPropertySource("profile under test", Map.of(
				"spring.config.location", "file:src/main/resources/,file:docker/config/",
				"spring.profiles.active", profile)));
		ConfigDataEnvironmentPostProcessor.applyTo(environment, new DefaultResourceLoader(),
				new DefaultBootstrapContext());
		return environment;
	}

	private static List<String> profilesIn(Path directory) throws IOException {
		try (Stream<Path> files = Files.list(directory)) {
			return files.map(file -> PROFILE_FILE.matcher(file.getFileName().toString()))
					.filter(Matcher::matches).map(matcher -> matcher.group(1)).toList();
		}
	}

	/** The endpoint ids that have any {@code management.endpoint.<id>.*} key: the only ones a conflict can come from. */
	private static Stream<String> configuredEndpoints(StandardEnvironment environment) {
		return environment.getPropertySources().stream()
				.filter(EnumerablePropertySource.class::isInstance)
				.flatMap(source -> Arrays.stream(((EnumerablePropertySource<?>) source).getPropertyNames()))
				.map(ENDPOINT_KEY::matcher).filter(Matcher::matches).map(matcher -> matcher.group(1)).distinct();
	}
}
