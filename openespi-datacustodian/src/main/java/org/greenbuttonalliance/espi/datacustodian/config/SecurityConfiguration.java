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

import org.greenbuttonalliance.espi.common.scope.EspiResource;
import org.greenbuttonalliance.espi.common.scope.ResourceFbPolicy;
import org.greenbuttonalliance.espi.datacustodian.security.EspiBearerChallenge;
import org.greenbuttonalliance.espi.handoff.ConfiguredSecretGuard;
import org.springframework.boot.security.autoconfigure.web.servlet.PathRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.configuration.WebSecurityCustomizer;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.SpringOpaqueTokenIntrospector;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Security configuration for the OpenESPI Data Custodian Resource Server.
 * 
 * This configuration implements OAuth2 Resource Server security using opaque tokens
 * from the separate OpenESPI AuthorizationEntity Server. It replaces the legacy Spring
 * Security configuration replacing legacy Spring XML with modern Spring Security 6.5.
 * 
 * Key Features:
 * - OAuth2 Resource Server with opaque token introspection
 * - ESPI-specific authorization rules  
 * - CORS configuration for web clients
 * - Method-level security for service layers
 * 
 * Note: ESPI standard uses opaque OAuth2 tokens. JWT support will be added
 * in future enhancement for dynamic client registration.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true, securedEnabled = true, jsr250Enabled = true)
public class SecurityConfiguration {

    private static final String RESOURCE = "/espi/1_1/resource";

    @Value("${espi.authorization-server.introspection-endpoint:http://localhost:8080/oauth2/introspect}")
    private String introspectionUri;
    
    @Value("${espi.authorization-server.client-id:datacustodian}")
    private String clientId;
    
    /**
     * No default (GHSA-4h4v-hh24-64hj): outside the dev profiles it must be set, at least 32 characters, and not
     * a value published in this repository ({@link ConfiguredSecretGuard}).
     */
    @Value("${espi.authorization-server.client-secret:}")
    private String clientSecret;

    /** The introspection client's former default and the committed dev values. */
    static final Set<String> PUBLISHED_INTROSPECTION_SECRETS = Set.of("datacustodian-secret", "dc-secret");

    /**
     * Exclude the portal's static web assets (CSS/JS/images/webjars/favicon) from the security
     * filter chains entirely. These are public, non-sensitive files; routing them through the
     * stateless OAuth2 resource-server chain otherwise 401s them and the admin/customer portal
     * renders unstyled (#173). {@link PathRequest#toStaticResources()} covers Spring Boot's
     * standard static locations.
     */
    @Bean
    public WebSecurityCustomizer staticResourceSecurityCustomizer() {
        return web -> web.ignoring().requestMatchers(
                PathRequest.toStaticResources().atCommonLocations());
    }

    /**
     * Main security filter chain for ESPI Resource Server endpoints.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   OpaqueTokenIntrospector introspector,
                                                   ResourceFbPolicy policy) throws Exception {
        EspiBearerChallenge bearerChallenge = new EspiBearerChallenge();
        // ESPI 4.0 Function-Block authorization managers. Authorities are minted by
        // EspiScopeOpaqueTokenIntrospector: FB_<n> per granted function block, plus SCOPE_<scope>
        // for admin/OIDC scopes. (Replaces the contractor's non-ESPI SCOPE_FB_n_READ/WRITE_3rd_party.)
        AuthorizationManager<RequestAuthorizationContext> admin =
                AuthorityAuthorizationManager.hasAuthority("SCOPE_DataCustodian_Admin_Access");
        // ApplicationInformation (#251): the DataCustodian admin, or a Third Party's registration access token
        // (FB=36_40, client_credentials), which opens nothing else. The controller decides rows and masking.
        AuthorizationManager<RequestAuthorizationContext> adminOrRegistrationAccessToken =
                AuthorityAuthorizationManager.hasAnyAuthority(
                        "SCOPE_DataCustodian_Admin_Access", EspiScopeOpaqueTokenIntrospector.REGISTRATION_ACCESS_TOKEN);
        // ESPI Authorization (and Bulk) APIs: the DataCustodian admin, or a Third Party's client access token
        // (FB=34_35, FB=66_67 or FB=34_35_66_67, client_credentials). The client access token is the only Third
        // Party token they accept.
        AuthorizationManager<RequestAuthorizationContext> adminOrClientAccessToken =
                AuthorityAuthorizationManager.hasAnyAuthority(
                        "SCOPE_DataCustodian_Admin_Access", EspiScopeOpaqueTokenIntrospector.CLIENT_ACCESS_TOKEN);

        // Every FB gate below is the DataCustodian admin OR the ResourceFbPolicy rule (#187): the one place
        // that says which Function Blocks each ESPI resource needs.
        // Usage data (UsagePoint + its interval data: MeterReading, ReadingType, IntervalBlock,
        // LocalTimeParameters, Batch): FB_4 (Interval Metering) AND at least one commodity FB.
        AuthorizationManager<RequestAuthorizationContext> usageData = fbGate(admin, policy::usageData);
        // Batch/Subscription (#279): FB_4 AND an electricity, gas or water FB (FB_5-FB_11).
        AuthorizationManager<RequestAuthorizationContext> usageSubscription = fbGate(admin, policy::usageSubscription);
        // Batch/RetailCustomer: FB_51 alone; the feed holds only the resources whose own FB is granted.
        AuthorizationManager<RequestAuthorizationContext> customerSubscription =
                fbGate(admin, policy::customerSubscription);

        // Usage summaries (data-shape FBs) and power-quality summary (FB_17).
        AuthorizationManager<RequestAuthorizationContext> usageSummary = resourceGate(admin, policy, EspiResource.USAGE_SUMMARY);
        AuthorizationManager<RequestAuthorizationContext> powerQuality =
                resourceGate(admin, policy, EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY);

        // Customer / PII resources: least privilege, FB_51 Common (Retail Customer) AND the resource's own FB
        // (REQ.21 v4.1 p. 161-162; FB_71 for the Billing Statement, #358). FB_55 (Address) gates a field
        // embedded in Customer, not an endpoint: deferred to response shaping.
        AuthorizationManager<RequestAuthorizationContext> customer = resourceGate(admin, policy, EspiResource.CUSTOMER);
        AuthorizationManager<RequestAuthorizationContext> customerAccount =
                resourceGate(admin, policy, EspiResource.CUSTOMER_ACCOUNT);
        AuthorizationManager<RequestAuthorizationContext> customerAgreement =
                resourceGate(admin, policy, EspiResource.CUSTOMER_AGREEMENT);
        AuthorizationManager<RequestAuthorizationContext> serviceLocation =
                resourceGate(admin, policy, EspiResource.SERVICE_LOCATION);
        AuthorizationManager<RequestAuthorizationContext> serviceSupplier =
                resourceGate(admin, policy, EspiResource.SERVICE_SUPPLIER);
        AuthorizationManager<RequestAuthorizationContext> meter = resourceGate(admin, policy, EspiResource.METER);
        AuthorizationManager<RequestAuthorizationContext> endDevice = resourceGate(admin, policy, EspiResource.END_DEVICE);
        AuthorizationManager<RequestAuthorizationContext> programMapping =
                resourceGate(admin, policy, EspiResource.PROGRAM_DATE_ID_MAPPINGS);
        AuthorizationManager<RequestAuthorizationContext> statement = resourceGate(admin, policy, EspiResource.STATEMENT);
        // The RetailCustomer XPath customer tree (REQ.21 v4.1 p. 168; Statement under Customer per
        // REQ.21.4.3.1.1.10). Each path is listed exactly (shapes(...)), so each resource is gated by its own FB,
        // not its parent's, and the order among the shapes(...) rules does not matter. The admin-only "/**"
        // fallback must stay the last customer rule: a shape rule placed after it never matches. Never add any
        // other "/**" customer rule.
        String xpathCustomer = RESOURCE + "/RetailCustomer/*/Customer/*";
        String xpathAgreement = xpathCustomer + "/CustomerAccount/*/CustomerAgreement/*";

        return http
            // Disable CSRF for API endpoints
            .csrf(AbstractHttpConfigurer::disable)

            // Enable CORS
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))

            // Configure session management (stateless for OAuth2)
            .sessionManagement(session -> session
                .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            )

            // Configure authorization rules. ESPI customer FB scopes are READ-ONLY; every write is
            // admin-gated (see the blanket write rule below).
            .authorizeHttpRequests(authz -> authz
                // Public endpoints (actuator endpoints are on ActuatorSecurityConfiguration's chain)
                .requestMatchers(
                    "/error",
                    "/api-docs/**",
                    "/swagger-ui/**",
                    "/swagger-ui.html"
                ).permitAll()

                // #271: no H2 console. The DC does not ship spring-boot-h2console, and if it ever did, a
                // console that runs any SQL against customer data must not be reachable through this chain.
                .requestMatchers("/h2-console/**").denyAll()

                // --- OAuth2 metadata (not energy/PII): the admin, or the one Third Party token each accepts ---
                .requestMatchers(HttpMethod.GET, "/espi/1_1/resource/ApplicationInformation/**")
                    .access(adminOrRegistrationAccessToken)
                .requestMatchers(HttpMethod.GET, "/espi/1_1/resource/Authorization/**")
                    .access(adminOrClientAccessToken)

                // --- Usage summaries (GET) : data-shape FBs, or admin. The summary/PQ leaf rules
                //     (including the RetailCustomer XPath forms) MUST precede the broad usage-data rule,
                //     so a summary reached via /RetailCustomer/.../UsageSummary is gated by its own FB
                //     rather than FB_4+commodity. No resource is served under /Subscription/{id}/...: a
                //     Subscription is per grant, so such an href would not be repeatable (#290). ---
                .requestMatchers(HttpMethod.GET,
                    "/espi/1_1/resource/UsageSummary/**",
                    "/espi/1_1/resource/ElectricPowerUsageSummary/**",
                    "/espi/1_1/resource/RetailCustomer/*/UsagePoint/*/UsageSummary/**",
                    "/espi/1_1/resource/RetailCustomer/*/UsagePoint/*/ElectricPowerUsageSummary/**")
                    .access(usageSummary)

                // --- Power-quality summary (GET) : FB_17, or admin ---
                .requestMatchers(HttpMethod.GET,
                    "/espi/1_1/resource/ElectricPowerQualitySummary/**",
                    "/espi/1_1/resource/RetailCustomer/*/UsagePoint/*/ElectricPowerQualitySummary/**")
                    .access(powerQuality)

                // --- Batch/Subscription (#279): FB_4 + an electricity, gas or water FB (FB_5-FB_11), or admin.
                // The feed holds only the UsagePoints whose service category a granted FB covers. ---
                .requestMatchers(HttpMethod.GET, shapes(RESOURCE + "/Batch/Subscription")).access(usageSubscription)

                // --- Batch/RetailCustomer (#313): FB_51, or admin. Before the usage rule's Batch/**. ---
                .requestMatchers(HttpMethod.GET, shapes(RESOURCE + "/Batch/RetailCustomer"))
                    .access(customerSubscription)
                // --- Batch/Bulk (#256): a Third Party's client access token, or admin; never a customer token, the
                // registration access token or ThirdParty_Admin_Access alone. Before the usage rule's Batch/**.
                // Which Bulk ids, and whose data, BulkAccess decides. ---
                .requestMatchers(HttpMethod.GET, shapes(RESOURCE + "/Batch/Bulk")).access(adminOrClientAccessToken)
                // Nothing is served below a Batch id: a deeper path is admin only, not open on the Batch's FBs.
                .requestMatchers(HttpMethod.GET,
                    RESOURCE + "/Batch/Subscription/**",
                    RESOURCE + "/Batch/RetailCustomer/**",
                    RESOURCE + "/Batch/Bulk/**").access(admin)

                // --- Usage data (GET, read-only) : FB_4 + commodity, or admin ---
                .requestMatchers(HttpMethod.GET,
                    "/espi/1_1/resource/UsagePoint/**",
                    "/espi/1_1/resource/MeterReading/**",
                    "/espi/1_1/resource/ReadingType/**",
                    "/espi/1_1/resource/IntervalBlock/**",
                    "/espi/1_1/resource/IntervalReading/**",
                    "/espi/1_1/resource/LocalTimeParameter/**",
                    "/espi/1_1/resource/LocalTimeParameters/**",
                    "/espi/1_1/resource/Batch/**",
                    "/espi/1_1/resource/RetailCustomer/*/UsagePoint/**")
                    .access(usageData)

                // --- Customer / PII resources (GET) : FB_51 base + the resource's own FB, or admin ---
                // Every customer path shape is listed exactly, as a collection and its entry, by shapes(...)
                // ("X", "X/*" and "X/*/"), never as "X/**": a rule then never reaches a deeper path, which would be gated by a parent's FB.
                // A customer path no rule lists is DataCustodian admin only (the last customer rule, #369).
                // The RetailCustomer XPath tree (REQ.21.6.2.1):
                .requestMatchers(HttpMethod.GET, shapes(RESOURCE + "/RetailCustomer/*/Customer")).access(customer)
                .requestMatchers(HttpMethod.GET, shapes(xpathCustomer + "/CustomerAccount")).access(customerAccount)
                .requestMatchers(HttpMethod.GET, shapes(xpathCustomer + "/CustomerAccount/*/CustomerAgreement"))
                    .access(customerAgreement)
                .requestMatchers(HttpMethod.GET, shapes(xpathAgreement + "/ServiceLocation")).access(serviceLocation)
                .requestMatchers(HttpMethod.GET, shapes(xpathAgreement + "/ServiceLocation/*/Meter")).access(meter)
                .requestMatchers(HttpMethod.GET, shapes(xpathAgreement + "/ServiceLocation/*/EndDevice"))
                    .access(endDevice)
                .requestMatchers(HttpMethod.GET, shapes(xpathAgreement + "/ServiceSupplier")).access(serviceSupplier)
                .requestMatchers(HttpMethod.GET, shapes(xpathAgreement + "/ProgramDateIdMappings")).access(programMapping)
                // Statement, under the customer, the account or the agreement: gated as a Statement, not its parent.
                .requestMatchers(HttpMethod.GET, shapes(
                    xpathCustomer + "/Statement",
                    xpathCustomer + "/CustomerAccount/*/Statement",
                    xpathAgreement + "/Statement")).access(statement)
                // ROOT forms, and the short forms one level below a ROOT resource, gated by the resource they name.
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/Customer")).access(customer)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/CustomerAccount",
                    RESOURCE + "/Customer/*/CustomerAccount")).access(customerAccount)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/CustomerAgreement",
                    RESOURCE + "/CustomerAccount/*/CustomerAgreement")).access(customerAgreement)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/ServiceLocation",
                    RESOURCE + "/CustomerAgreement/*/ServiceLocation")).access(serviceLocation)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/ServiceSupplier",
                    RESOURCE + "/CustomerAgreement/*/ServiceSupplier")).access(serviceSupplier)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/ProgramDateIdMappings",
                    RESOURCE + "/CustomerAgreement/*/ProgramDateIdMappings")).access(programMapping)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/Meter",
                    RESOURCE + "/ServiceLocation/*/Meter")).access(meter)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/EndDevice",
                    RESOURCE + "/ServiceLocation/*/EndDevice")).access(endDevice)
                .requestMatchers(HttpMethod.GET, shapes(
                    RESOURCE + "/Statement",
                    RESOURCE + "/Customer/*/Statement",
                    RESOURCE + "/CustomerAccount/*/Statement",
                    RESOURCE + "/CustomerAgreement/*/Statement")).access(statement)
                // Any other customer path: DataCustodian admin only.
                .requestMatchers(HttpMethod.GET,
                    RESOURCE + "/RetailCustomer/*/Customer/**",
                    RESOURCE + "/Customer/**",
                    RESOURCE + "/CustomerAccount/**",
                    RESOURCE + "/CustomerAgreement/**",
                    RESOURCE + "/ServiceLocation/**",
                    RESOURCE + "/ServiceSupplier/**",
                    RESOURCE + "/ProgramDateIdMappings/**",
                    RESOURCE + "/Meter/**",
                    RESOURCE + "/EndDevice/**",
                    RESOURCE + "/Statement/**").access(admin)
                // Usage ProgramIdMappings: the policy refuses every Third Party token until its rule is defined (#168).
                .requestMatchers(HttpMethod.GET, RESOURCE + "/ProgramIdMappings/**")
                    .access(resourceGate(admin, policy, EspiResource.PROGRAM_ID_MAPPINGS))

                // --- All resource writes are admin-only (ESPI third-party access is read-only) ---
                .requestMatchers(HttpMethod.POST, "/espi/1_1/resource/**").access(admin)
                .requestMatchers(HttpMethod.PUT, "/espi/1_1/resource/**").access(admin)
                .requestMatchers(HttpMethod.DELETE, "/espi/1_1/resource/**").access(admin)
                .requestMatchers(HttpMethod.PATCH, "/espi/1_1/resource/**").access(admin)
                // HEAD is answered by the GET handler, but every read rule above matches GET only: without this,
                // a HEAD would pass every FB gate on authenticated() alone. ESPI uses GET; HEAD is admin only.
                .requestMatchers(HttpMethod.HEAD, "/espi/1_1/resource/**").access(admin)

                // Admin endpoints
                .requestMatchers("/admin/**").access(admin)

                // All other ESPI endpoints require authentication
                .requestMatchers("/espi/**").authenticated()

                // All other requests require authentication
                .anyRequest().authenticated()
            )

            // Configure OAuth2 Resource Server with opaque token introspection.
            // ESPI standard requires opaque tokens, not JWT. The custom introspector
            // (EspiScopeOpaqueTokenIntrospector) maps the ESPI FB scope to FB_<n> authorities.
            // Every 401 and 403 carries a WWW-Authenticate challenge with the RFC 6750 error code only, the same
            // whether a URL rule above or the DC's own row-level code refused the request (#316).
            .oauth2ResourceServer(oauth2 -> oauth2
                .opaqueToken(opaque -> opaque.introspector(introspector))
                .authenticationEntryPoint(bearerChallenge)
                .accessDeniedHandler(bearerChallenge)
            )
            
            // Security headers configuration
            .headers(headers -> headers
                    // DENY (#271): SAMEORIGIN was only for the H2 console, which the DC no longer has.
                    .frameOptions(HeadersConfigurer.FrameOptionsConfig::deny)
                    .contentTypeOptions(contentTypeOptions -> {})
                    .httpStrictTransportSecurity(hstsConfig -> hstsConfig
                            .maxAgeInSeconds(31536000)
                            .includeSubDomains(true)
                            .preload(true))
            )
                .build();
    }

    /**
     * OAuth2 Resource Server configuration notes:
     * 
     * The DataCustodian acts as an OAuth2 Resource Server that validates opaque tokens
     * issued by the separate OpenESPI AuthorizationEntity Server. This configuration:
     * 
     * 1. Uses opaque token introspection (ESPI standard requirement)
     * 2. Connects to the AuthorizationEntity Server's introspection endpoint
     * 3. Uses client credentials for introspection authentication
     *
     * NOTE: JWT/JWK support is intentionally absent. ESPI 4.0 mandates opaque
     * access tokens; the GBA Resource Server must contain no JWK/JWT functions
     * (see issue #134 / #122).
     */

    /**
     * Configures the Opaque Token Introspector to validate tokens against the Authorization Server,
     * wrapped so the ESPI FB scope is translated into FB_&lt;n&gt; authorities the resource rules enforce
     * (see {@link EspiScopeOpaqueTokenIntrospector}).
     */
    @Bean
    public OpaqueTokenIntrospector introspector(Environment environment) {
        ConfiguredSecretGuard.require("espi.authorization-server.client-secret", "AUTHORIZATION_SERVER_CLIENT_SECRET",
                clientSecret, PUBLISHED_INTROSPECTION_SECRETS, environment.getActiveProfiles());
        OpaqueTokenIntrospector delegate = SpringOpaqueTokenIntrospector.withIntrospectionUri(introspectionUri)
                .clientId(clientId)
                .clientSecret(clientSecret)
                .build();
        return new EspiScopeOpaqueTokenIntrospector(delegate);
    }

    /** The Function Blocks each ESPI resource needs (#187): the URL gates here and the row-level grants read it. */
    @Bean
    public ResourceFbPolicy resourceFbPolicy() {
        return new ResourceFbPolicy();
    }

    /** {@code admin OR rule(the token's granted FB ids)}. */
    private static AuthorizationManager<RequestAuthorizationContext> fbGate(
            AuthorizationManager<RequestAuthorizationContext> admin, Predicate<Set<Integer>> rule) {
        AuthorizationManager<RequestAuthorizationContext> granted = (authentication, context) ->
                new AuthorizationDecision(rule.test(GrantedFunctionBlocks.of(authentication.get())));
        return AuthorizationManagers.anyOf(admin, granted);
    }

    /** {@code admin OR the policy's rule for the resource}. */
    private static AuthorizationManager<RequestAuthorizationContext> resourceGate(
            AuthorizationManager<RequestAuthorizationContext> admin, ResourceFbPolicy policy, EspiResource resource) {
        return fbGate(admin, fbs -> policy.isAuthorized(resource, fbs));
    }

    /**
     * Each collection pattern and its entry ({@code X}, {@code X/*}, and the entry with a trailing slash,
     * {@code X/*}{@code /}), never anything below the entry. {@code X/*} also matches {@code X/}.
     */
    private static String[] shapes(String... collections) {
        return Stream.of(collections)
                .flatMap(collection -> Stream.of(collection, collection + "/*", collection + "/*/"))
                .toArray(String[]::new);
    }

    /**
     * CORS configuration for web clients.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(List.of(
            "http://localhost:*",
            "https://localhost:*",
            "https://*.greenbuttonalliance.org"
        ));
        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(Arrays.asList("*"));
        configuration.setAllowCredentials(true);
        configuration.setExposedHeaders(Arrays.asList("Authorization", "Content-Type", "X-Total-Count"));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}