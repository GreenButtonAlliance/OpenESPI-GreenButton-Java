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

package org.greenbuttonalliance.espi.common.domain.usage;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.greenbuttonalliance.espi.common.domain.common.*;
import org.greenbuttonalliance.espi.common.domain.common.enums.*;
import org.greenbuttonalliance.espi.common.utils.encryption.FieldEncryptionConverter;
import org.hibernate.proxy.HibernateProxy;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure JPA/Hibernate entity for Authorization without JAXB concerns.
 * 
 * Represents an OAuth2 authorization granted by a retail customer for third-party
 * access to their energy data. Contains access tokens, scopes, expiration information,
 * and maintains the relationship between customers and authorized applications.
 */
@Entity
@Table(name = "authorizations", indexes = {
    @Index(name = "idx_authorization_access_token", columnList = "access_token"),
    @Index(name = "idx_authorization_refresh_token", columnList = "refresh_token"),
    @Index(name = "idx_authorization_state", columnList = "state"),
    @Index(name = "idx_authorization_resource_uri", columnList = "resource_uri")
})
@AssociationOverride(
    name = "relatedLinks",
    joinTable = @JoinTable(
        name = "authorization_related_links",
        joinColumns = @JoinColumn(name = "authorization_id")
    )
)
@Getter
@Setter
@NoArgsConstructor
public class AuthorizationEntity extends IdentifiedObject implements Persistable<UUID> {

    /**
     * #372: the id is derived (v5 of the grant key), so a new Authorization can carry an id already stored. While
     * new, {@code save()} persists it and a duplicate id fails on the primary key instead of being merged over the
     * stored row. A loaded or persisted row is not new, so a change to it is saved in place.
     */
    @Transient
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean newEntity = true;

    private static final long serialVersionUID = 1L;

    // Authorization status constants
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_REVOKED = "REVOKED";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_PENDING = "PENDING";

    /**
     * Period during which this authorization is valid.
     * Defines the time range for authorized access.
     */
    @Embedded
    @AttributeOverrides({
        @AttributeOverride(name = "start", column = @Column(name = "authorized_period_start")),
        @AttributeOverride(name = "duration", column = @Column(name = "authorized_period_duration"))
    })
    private DateTimeInterval authorizedPeriod;

    /**
     * Period during which data was published.
     * Defines the time range of available data.
     */
    @Embedded
    @AttributeOverrides({
        @AttributeOverride(name = "start", column = @Column(name = "published_period_start")),
        @AttributeOverride(name = "duration", column = @Column(name = "published_period_duration"))
    })
    private DateTimeInterval publishedPeriod;

    /**
     * OAuth2 access token for API access.
     * Used for authentication in API requests.
     * Encrypted at rest using AES-256-GCM.
     */
    @Column(name = "access_token", length = 1024) // Increased for encrypted storage
    @Convert(converter = FieldEncryptionConverter.class)
    private String accessToken;

    /**
     * OAuth2 refresh token for token renewal.
     * Used to obtain new access tokens when they expire.
     * Encrypted at rest using AES-256-GCM.
     */
    @Column(name = "refresh_token", length = 1024) // Increased for encrypted storage
    @Convert(converter = FieldEncryptionConverter.class)
    private String refreshToken;

    /**
     * Authorization status.
     * Indicates the current state of the authorization.
     */
    @Column(name = "status", length = 50)
    private String status = STATUS_PENDING;

    /**
     * Expiration timestamp for the authorization.
     * Unix timestamp indicating when the authorization expires.
     */
    @Column(name = "expires_in")
    private Long expiresIn;

    /**
     * OAuth2 grant type used for this authorization.
     * Indicates the flow used to obtain the authorization.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "grant_type")
    private GrantType grantType;

    /**
     * OAuth2 scope defining the permissions granted.
     * Space-separated list of permissions.
     */
    @Column(name = "scope", length = 256)
    private String scope;

    /**
     * OAuth2 state parameter for CSRF protection.
     * Used to maintain state between authorization request and callback.
     */
    @Column(name = "state", length = 256)
    private String state;

    /**
     * OAuth2 response type.
     * Indicates the type of response expected from authorization.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "response_type")
    private ResponseType responseType;

    /**
     * OAuth2 token type.
     * Typically "Bearer" for bearer tokens.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "token_type")
    private TokenType tokenType;

    /**
     * OAuth2 authorization code.
     * Temporary code used in authorization code flow.
     * Encrypted at rest using AES-256-GCM.
     */
    @Column(name = "code", length = 1024) // Increased for encrypted storage
    @Convert(converter = FieldEncryptionConverter.class)
    private String code;

    /**
     * OAuth2 error information.
     * Contains error details if authorization failed.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "error")
    private OAuthError error;

    /**
     * OAuth2 error description.
     * Human-readable error description.
     */
    @Column(name = "error_description", length = 256)
    private String errorDescription;

    /**
     * OAuth2 error URI.
     * URI with more information about the error.
     */
    @Column(name = "error_uri", length = 512)
    private String errorUri;

    /**
     * URI of the authorized resource.
     * Points to the specific resource that was authorized.
     */
    @Column(name = "resource_uri", length = 512)
    private String resourceURI;

    /**
     * Authorization endpoint URI.
     * URI used for the authorization request.
     */
    @Column(name = "authorization_uri", length = 512)
    private String authorizationURI;

    /**
     * URI for accessing PII data the Third Party is authorized to access.
     * Used in GET of the PII resource subscription.
     * Note: This URI will have a different namespace than resourceURI.
     *
     * @see <a href="https://www.naesb.org/ESPI_Standards.asp">NAESB ESPI 4.0</a>
     */
    @Column(name = "customer_resource_uri", length = 512)
    private String customerResourceURI;

    /**
     * Third party identifier.
     * Identifies the third-party application or organization.
     */
    @Column(name = "third_party", length = 256)
    private String thirdParty;

    /**
     * Authorization Server back-channel correlation id of the OAuth2 grant that provisioned this
     * Authorization (#202). Unique when present, so a repeated provision for the same grant returns
     * this Authorization instead of creating another. Implementation bookkeeping, not part of the
     * ESPI Authorization resource (never mapped to the DTO / XML).
     */
    @Column(name = "correlation_id", length = 256, unique = true)
    private String correlationId;

    /**
     * Third Party only (#146): the Spring OAuth2 client registration that obtained this
     * Authorization's tokens (e.g. {@code datacustodian-monthly}). Not in the ESPI XSD; never exported.
     */
    @Column(name = "client_registration_id", length = 100)
    private String clientRegistrationId;

    /**
     * Retail customer who granted this authorization.
     * Many authorizations can belong to one customer.
     */
    @ManyToOne(cascade = CascadeType.DETACH, fetch = FetchType.LAZY)
    @JoinColumn(name = "retail_customer_id")
    private RetailCustomerEntity retailCustomer;

    /**
     * Subscriptions produced by this authorization (inverse side; the authorization is the
     * aggregate root). One authorization owns one or two subscriptions: an Energy subscription
     * (via {@code resource_uri}) and, when the grant includes Customer/PII scope, a Customer
     * subscription (via {@code customerResourceURI}).
     *
     * <p>A subscription has no independent lifecycle: {@code cascade = ALL} + {@code orphanRemoval}
     * mean removing the authorization removes its subscriptions, and dropping a subscription from
     * this collection (e.g. revoking Customer/PII access) deletes that subscription. The owning
     * FK is {@code subscriptions.authorization_id}.</p>
     */
    @OneToMany(mappedBy = "authorization", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<SubscriptionEntity> subscriptions = new ArrayList<>();

    /**
     * Application information for the authorized application.
     * Many authorizations can belong to one application.
     */
    @ManyToOne(cascade = CascadeType.DETACH, fetch = FetchType.LAZY)
    @JoinColumn(name = "application_information_id")
    private ApplicationInformationEntity applicationInformation;

    /**
     * Constructor with basic authorization information.
     * 
     * @param retailCustomer the customer granting authorization
     * @param applicationInformation the application being authorized
     * @param scope the scope of permissions granted
     */
    public AuthorizationEntity(RetailCustomerEntity retailCustomer, ApplicationInformationEntity applicationInformation, String scope) {
        this.retailCustomer = retailCustomer;
        this.applicationInformation = applicationInformation;
        this.scope = scope;
        this.status = STATUS_PENDING;
    }

    // Note: Simple setters for retailCustomer and subscription are generated by Lombok @Data
    // Complex bidirectional relationship management is handled by DataCustodian/ThirdParty applications

    /**
     * Generates the self href for this authorization.
     * 
     * @return self href string
     */
    public String getSelfHref() {
        return "/espi/1_1/resource/Authorization/" + getHashedId();
    }

    /**
     * Generates the up href for this authorization.
     * 
     * @return up href string
     */
    public String getUpHref() {
        return "/espi/1_1/resource/Authorization";
    }

    /**
     * Overrides the default self href generation to use authorization specific logic.
     * 
     * @return self href for this authorization
     */
    @Override
    protected String generateDefaultSelfHref() {
        return getSelfHref();
    }

    /**
     * Overrides the default up href generation to use authorization specific logic.
     * 
     * @return up href for this authorization
     */
    @Override
    protected String generateDefaultUpHref() {
        return getUpHref();
    }

    /**
     * Checks if this authorization is currently active.
     * 
     * @return true if status is ACTIVE and not expired, false otherwise
     */
    public boolean isActive() {
        return STATUS_ACTIVE.equals(status) && !isExpired();
    }

    /**
     * Whether {@code now} lies inside the customer-chosen grant term ({@code authorizedPeriod}, epoch seconds).
     *
     * <p>A duration of {@code 0} means no end (espi.xsd: duration 0 = infinite). A null period, start or
     * duration means no term was recorded and fails closed (false): "no end" is not "no term". So does a term
     * whose end ({@code start + duration}) overflows a {@code long}: it is never read as a wrapped end.
     *
     * @param now the instant to test
     * @return true if now is at or after the start and before the end (or the term has no end)
     */
    public boolean insideTerm(Instant now) {
        if (authorizedPeriod == null || authorizedPeriod.getStart() == null || authorizedPeriod.getDuration() == null) {
            return false;
        }
        long start = authorizedPeriod.getStart();
        long duration = authorizedPeriod.getDuration();
        long nowSeconds = now.getEpochSecond();
        if (nowSeconds < start) {
            return false;
        }
        if (duration == 0) {
            return true;
        }
        try {
            return nowSeconds < Math.addExact(start, duration);
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    /**
     * The one live-grant rule for a customer grant (#415): ACTIVE and inside its chosen term ({@link #insideTerm}:
     * duration 0 = no end; no term = not live). Used by the Bulk members, the ESPI status code, the portal labels,
     * row-level access and the token-refresh back-channel.
     *
     * <p>The access-token expiry ({@code expiresIn}) never decides it (owner ruling A′, 2026-12-29): per RFC 6749
     * §1.5 and OAuth 2.1 §4.3, an expired access token with a valid refresh token is still a live grant, and the
     * AS keeps a customer grant's refresh token for its whole term. {@code expiresIn} is informational only (still
     * stored, refreshed and exported as {@code expires_at}). A client access token's Authorization (no
     * RetailCustomer, no term) is not judged by this rule: see {@link #isActive}.</p>
     *
     * @param now the instant to test
     * @return true if the customer grant allows access at {@code now}
     */
    public boolean isLiveCustomerGrant(Instant now) {
        return STATUS_ACTIVE.equals(status) && insideTerm(now);
    }

    /**
     * Moves the access-token expiry later, never earlier.
     *
     * @param expiresAt the new expiry
     * @return true if the stored expiry changed
     */
    public boolean extendExpiry(Instant expiresAt) {
        long candidate = expiresAt.toEpochMilli();
        if (expiresIn == null || candidate > expiresIn) {
            expiresIn = candidate;
            return true;
        }
        return false;
    }

    /**
     * Checks if this authorization has expired.
     * 
     * @return true if expired, false otherwise
     */
    public boolean isExpired() {
        if (expiresIn == null) {
            return false; // No expiration set
        }
        return System.currentTimeMillis() > expiresIn;
    }

    /**
     * Checks if this authorization is revoked.
     * 
     * @return true if status is REVOKED, false otherwise
     */
    public boolean isRevoked() {
        return STATUS_REVOKED.equals(status);
    }

    /**
     * Checks if this authorization is pending.
     * 
     * @return true if status is PENDING, false otherwise
     */
    public boolean isPending() {
        return STATUS_PENDING.equals(status);
    }

    /**
     * Activates this authorization.
     * Sets status to ACTIVE and clears any error information.
     */
    public void activate() {
        this.status = STATUS_ACTIVE;
        this.error = null;
        this.errorDescription = null;
        this.errorUri = null;
    }

    /**
     * Revokes this authorization.
     * Sets status to REVOKED and clears tokens.
     */
    public void revoke() {
        this.status = STATUS_REVOKED;
        this.accessToken = null;
        this.refreshToken = null;
    }

    /**
     * Marks this authorization as expired.
     * Sets status to EXPIRED.
     */
    public void expire() {
        this.status = STATUS_EXPIRED;
    }

    /**
     * Sets error information for this authorization.
     * 
     * @param error the OAuth error type
     * @param description human-readable error description
     * @param uri URI with more error information
     */
    public void setError(OAuthError error, String description, String uri) {
        this.error = error;
        this.errorDescription = description;
        this.errorUri = uri;
        this.status = STATUS_REVOKED; // Error typically means revoked
    }

    /**
     * Sets the expiration time from now plus the given seconds.
     * 
     * @param expiresInSeconds seconds until expiration
     */
    public void setExpiresInSeconds(long expiresInSeconds) {
        this.expiresIn = System.currentTimeMillis() + (expiresInSeconds * 1000);
    }

    /**
     * Gets the expiration time as an Instant.
     * 
     * @return expiration instant, or null if not set
     */
    public Instant getExpirationInstant() {
        return expiresIn != null ? Instant.ofEpochMilli(expiresIn) : null;
    }

    /**
     * Gets the remaining time until expiration in seconds.
     * 
     * @return seconds until expiration, or null if no expiration set
     */
    public Long getSecondsUntilExpiration() {
        if (expiresIn == null) {
            return null;
        }
        long remaining = (expiresIn - System.currentTimeMillis()) / 1000;
        return Math.max(0, remaining);
    }

    /**
     * Checks if this authorization has the specified scope.
     * 
     * @param requiredScope the scope to check for
     * @return true if the scope is included, false otherwise
     */
    public boolean hasScope(String requiredScope) {
        if (scope == null || requiredScope == null) {
            return false;
        }
        String[] scopes = scope.split("\\s+");
        for (String s : scopes) {
            if (requiredScope.equals(s.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets the scopes as an array.
     * 
     * @return array of scope strings, or empty array if no scope set
     */
    public String[] getScopesArray() {
        if (scope == null || scope.trim().isEmpty()) {
            return new String[0];
        }
        return scope.trim().split("\\s+");
    }

    /**
     * Pre-persist callback to set default values.
     */
    @PrePersist
    protected void onCreate() {
        if (status == null) {
            status = STATUS_PENDING;
        }
    }

    @Override
    public boolean isNew() {
        return newEntity;
    }

    /** A loaded or persisted row is not new (JPA allows one callback method per event, so both live here). */
    @PostLoad
    @PostPersist
    protected void markNotNew() {
        newEntity = false;
    }

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null) return false;
        Class<?> oEffectiveClass = o instanceof HibernateProxy ? ((HibernateProxy) o).getHibernateLazyInitializer().getPersistentClass() : o.getClass();
        Class<?> thisEffectiveClass = this instanceof HibernateProxy ? ((HibernateProxy) this).getHibernateLazyInitializer().getPersistentClass() : this.getClass();
        if (thisEffectiveClass != oEffectiveClass) return false;
        AuthorizationEntity that = (AuthorizationEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return this instanceof HibernateProxy ? ((HibernateProxy) this).getHibernateLazyInitializer().getPersistentClass().hashCode() : getClass().hashCode();
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "(" +
                "id = " + getId() + ", " +
                "authorizedPeriod = " + getAuthorizedPeriod() + ", " +
                "publishedPeriod = " + getPublishedPeriod() + ", " +
                "accessToken = " + getAccessToken() + ", " +
                "refreshToken = " + getRefreshToken() + ", " +
                "status = " + getStatus() + ", " +
                "expiresIn = " + getExpiresIn() + ", " +
                "grantType = " + getGrantType() + ", " +
                "scope = " + getScope() + ", " +
                "state = " + getState() + ", " +
                "responseType = " + getResponseType() + ", " +
                "tokenType = " + getTokenType() + ", " +
                "code = " + getCode() + ", " +
                "error = " + getError() + ", " +
                "errorDescription = " + getErrorDescription() + ", " +
                "errorUri = " + getErrorUri() + ", " +
                "resourceURI = " + getResourceURI() + ", " +
                "authorizationURI = " + getAuthorizationURI() + ", " +
                "customerResourceURI = " + getCustomerResourceURI() + ", " +
                "thirdParty = " + getThirdParty() + ", " +
                "correlationId = " + getCorrelationId() + ", " +
                "clientRegistrationId = " + getClientRegistrationId() + ", " +
                "description = " + getDescription() + ", " +
                "created = " + getCreated() + ", " +
                "updated = " + getUpdated() + ", " +
                "published = " + getPublished() + ")";
    }
}