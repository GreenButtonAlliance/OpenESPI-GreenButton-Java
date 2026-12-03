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

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.greenbuttonalliance.espi.common.utils.security.PasswordPolicy;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure JPA/Hibernate entity for RetailCustomer without JAXB concerns.
 * <p>
 * Represents a retail energy customer for Green Button data access, addressed as
 * {@code .../RetailCustomer/{id}} and {@code Batch/RetailCustomer/{id}}.
 * <p>
 * Its id is a UUID v5 derived from the immutable {@link #getPartyId() partyId} (#368): create rows only
 * through {@code RetailCustomerFactory}, which assigns both. The table also holds DC admin logins and the
 * Third Party's own users, whose partyId is {@code "user:" + username} (#373 separates them).
 */
@Entity
@Table(name = "retail_customers")
@Getter
@Setter
public class RetailCustomerEntity implements Serializable, Persistable<UUID> {

    private static final long serialVersionUID = 1L;

    /**
     * UUID v5 of the partyId in the custodian namespace (#368), assigned at creation; never generated
     * by the database and never changed.
     */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", length = 36, columnDefinition = "char(36)", updatable = false, nullable = false)
    @Setter(AccessLevel.NONE)
    private UUID id;

    /**
     * The permanent key the id is derived from (#368): a utility customer's billing party id (Oracle CC&amp;B
     * Person ID, SAP IS-U Business Partner number), or {@code "user:" + username} for a DC admin or Third Party
     * user. Set once at creation, never updated, never published, logged or put in a message.
     */
    @Column(name = "party_id", length = 64, nullable = false, unique = true, updatable = false)
    @Setter(AccessLevel.NONE)
    private String partyId;

    /** Spring Data: a row created by the factory is new until persisted, so save() inserts, not merges. */
    @Transient
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private transient boolean newEntity;

    // Password policy validator
    private static final PasswordPolicy passwordPolicy = new PasswordPolicy();

    // Role constants
    public static final String ROLE_USER = "ROLE_USER";
    public static final String ROLE_CUSTODIAN = "ROLE_CUSTODIAN";
    public static final String ROLE_ADMIN = "ROLE_ADMIN";

    /**
     * Unique username for authentication.
     * Used for login and identification within the system.
     */
    @Column(name = "username", unique = true)
    @Size(min = 4, max = 30, message = "Username must be between 4 and 30 characters")
    @NotEmpty(message = "Username cannot be empty")
    private String username;

    /**
     * Customer's first name.
     * Required field for customer identification.
     */
    @Column(name = "first_name")
    @Size(max = 30, message = "First name cannot exceed 30 characters")
    @NotEmpty(message = "First name cannot be empty")
    private String firstName;

    /**
     * Customer's last name.
     * Required field for customer identification.
     */
    @Column(name = "last_name")
    @Size(max = 30, message = "Last name cannot exceed 30 characters")
    @NotEmpty(message = "Last name cannot be empty")
    private String lastName;

    /**
     * BCrypt-hashed password for authentication.
     *
     * <p>Never included in JSON serialization for security.</p>
     *
     * <p><strong>No JSR-303 pattern constraint on this field.</strong> Pattern validation belongs
     * on the <em>cleartext</em> form input (enforced in the admin create flow), NOT on the stored
     * bcrypt hash &mdash; bcrypt produces output containing {@code .} and {@code /} characters
     * that any sensible cleartext-password regex would reject, so applying such a regex at the
     * entity level would reject every successfully-hashed password. The cleartext strength check
     * lives in {@link org.greenbuttonalliance.espi.common.utils.security.PasswordPolicy}.</p>
     */
    @JsonIgnore
    @Column(name = "password", length = 100)
    private String password;

    /**
     * Account enabled status.
     * Controls whether the user can authenticate.
     */
    @Column(name = "enabled", columnDefinition = "BIT", length = 1)
    @NotNull(message = "Enabled status cannot be null")
    private Boolean enabled = Boolean.TRUE;

    /**
     * User role for authorization.
     * Determines permissions within the system.
     */
    @Column(name = "role")
    @NotEmpty(message = "Role cannot be empty")
    private String role = ROLE_USER;

    /**
     * Email address for the customer.
     * Optional field for communication and notifications.
     */
    @Column(name = "email")
    @Size(max = 100, message = "Email cannot exceed 100 characters")
    private String email;

    /**
     * Phone number for the customer.
     * Optional field for communication.
     */
    @Column(name = "phone")
    @Size(max = 20, message = "Phone number cannot exceed 20 characters")
    private String phone;

    /**
     * Account creation timestamp.
     * Automatically set when the entity is first persisted.
     */
    @Column(name = "account_created")
    private Long accountCreated;

    /**
     * Last login timestamp.
     * Updated each time the user successfully authenticates.
     */
    @Column(name = "last_login")
    private Long lastLogin;

    /**
     * Account locked status.
     * Used for security measures like failed login attempts.
     */
    @Column(name = "account_locked")
    private Boolean accountLocked = Boolean.FALSE;

    /**
     * Failed login attempts counter.
     * Used for account security and lockout mechanisms.
     */
    @Column(name = "failed_login_attempts")
    private Integer failedLoginAttempts = 0;

    /**
     * Usage points associated with this customer.
     * One-to-many relationship representing all metering points.
     * Optimized with batch loading to prevent N+1 queries.
     */
    @OneToMany(mappedBy = "retailCustomer", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @BatchSize(size = 10)
    private List<UsagePointEntity> usagePoints = new ArrayList<>();

    /**
     * Authorizations granted to this customer.
     * OAuth2 authorizations for third-party access.
     * Optimized with batch loading to prevent N+1 queries.
     */
    @OneToMany(mappedBy = "retailCustomer", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @BatchSize(size = 20)
    private List<AuthorizationEntity> authorizations = new ArrayList<>();

    /**
     * For JPA and for the admin forms' {@code @ModelAttribute} binding only; it has no id or partyId, so the database
     * refuses to persist it. It MUST stay public (#368): with the 7-argument constructor as the only public one,
     * Spring's binder would choose that one and let a form POST set {@code id} and {@code partyId}.
     */
    public RetailCustomerEntity() {
    }

    /**
     * A new row. Use {@code RetailCustomerFactory}, which derives {@code id} from {@code partyId} (#368).
     *
     * @param id        the UUID v5 derived from {@code partyId}
     * @param partyId   the permanent key, already validated and trimmed
     * @param username  the unique username
     * @param firstName the customer's first name
     * @param lastName  the customer's last name
     * @param email     the customer's email, or {@code null}
     * @param role      the user role, or {@code null} for {@link #ROLE_USER}
     */
    public RetailCustomerEntity(UUID id, String partyId, String username, String firstName, String lastName,
                                String email, String role) {
        this.id = Objects.requireNonNull(id, "id");
        this.partyId = Objects.requireNonNull(partyId, "partyId");
        this.newEntity = true;
        this.username = username;
        this.firstName = firstName;
        this.lastName = lastName;
        this.email = email;
        this.role = role != null ? role : ROLE_USER;
        this.accountCreated = System.currentTimeMillis();
    }

    @Override
    public boolean isNew() {
        return newEntity;
    }

    // Note: Collection accessors (getUsagePoints, getAuthorizations) are generated by Lombok @Data
    // Bidirectional relationship management methods removed - handled by DataCustodian/ThirdParty applications

    // Spring Security UserDetails implementation - COMMENTED OUT
    // Authentication concerns moved to DataCustodian/ThirdParty repositories
    
    // @Override
    // public Collection<? extends GrantedAuthority> getAuthorities() {
    //     Collection<GrantedAuthority> authorities = new ArrayList<>();
    //     authorities.add(new SimpleGrantedAuthority(role));
    //     return authorities;
    // }

    // @Override
    // public boolean isAccountNonExpired() {
    //     return true;
    // }

    // @Override
    // public boolean isAccountNonLocked() {
    //     return !Boolean.TRUE.equals(accountLocked);
    // }

    // @Override
    // public boolean isCredentialsNonExpired() {
    //     return true;
    // }

    // @Override
    // public boolean isEnabled() {
    //     return Boolean.TRUE.equals(enabled);
    // }
    
    // @Override
    // public String getUsername() {
    //     return username;
    // }

    // Principal implementation - COMMENTED OUT
    
    // @Override
    // public String getName() {
    //     return username;
    // }

    /**
     * Updates the last login timestamp to current time.
     */
    public void updateLastLogin() {
        this.lastLogin = System.currentTimeMillis();
        this.failedLoginAttempts = 0; // Reset failed attempts on successful login
    }

    /**
     * Increments the failed login attempts counter.
     * 
     * @return the new count of failed attempts
     */
    public int incrementFailedLoginAttempts() {
        this.failedLoginAttempts = (this.failedLoginAttempts != null ? this.failedLoginAttempts : 0) + 1;
        return this.failedLoginAttempts;
    }

    /**
     * Locks the account due to security reasons.
     */
    public void lockAccount() {
        this.accountLocked = Boolean.TRUE;
    }

    /**
     * Unlocks the account and resets failed login attempts.
     */
    public void unlockAccount() {
        this.accountLocked = Boolean.FALSE;
        this.failedLoginAttempts = 0;
    }



    /**
     * Clears all relationships when unlinking the entity.
     * Applications handle relationship cleanup.
     */
    public void unlink() {
        // Simple collection clearing - applications handle bidirectional cleanup
        usagePoints.clear();
        authorizations.clear();
    }

    /**
     * Gets the full name of the customer.
     * 
     * @return formatted full name
     */
    public String getFullName() {
        StringBuilder fullName = new StringBuilder();
        if (firstName != null && !firstName.trim().isEmpty()) {
            fullName.append(firstName.trim());
        }
        if (lastName != null && !lastName.trim().isEmpty()) {
            if (fullName.length() > 0) fullName.append(" ");
            fullName.append(lastName.trim());
        }
        return fullName.toString();
    }

    /**
     * Checks if the customer has admin privileges.
     * 
     * @return true if role is ROLE_ADMIN, false otherwise
     */
    public boolean isAdmin() {
        return ROLE_ADMIN.equals(role);
    }

    /**
     * Checks if the customer has custodian privileges.
     * 
     * @return true if role is ROLE_CUSTODIAN, false otherwise
     */
    public boolean isCustodian() {
        return ROLE_CUSTODIAN.equals(role);
    }

    /**
     * Checks if the customer is a regular user.
     * 
     * @return true if role is ROLE_USER, false otherwise
     */
    public boolean isRegularUser() {
        return ROLE_USER.equals(role);
    }

    /**
     * Gets the number of usage points for this customer.
     * 
     * @return count of usage points
     */
    public int getUsagePointCount() {
        return usagePoints != null ? usagePoints.size() : 0;
    }

    /**
     * Gets the number of authorizations for this customer.
     * 
     * @return count of authorizations
     */
    public int getAuthorizationCount() {
        return authorizations != null ? authorizations.size() : 0;
    }

    /**
     * Checks if the account should be locked due to failed login attempts.
     * 
     * @param maxAttempts the maximum allowed failed attempts
     * @return true if account should be locked, false otherwise
     */
    public boolean shouldLockAccount(int maxAttempts) {
        return failedLoginAttempts != null && failedLoginAttempts >= maxAttempts;
    }

    /**
     * Password security methods moved to DataCustodian/ThirdParty applications.
     * This is now a simple setter for migration/testing purposes.
     * 
     * @param rawPassword the plain text password (will be stored as-is for now)
     * @deprecated Use authentication services in DataCustodian/ThirdParty modules
     */
    @Deprecated
    public void setPasswordSecurely(String rawPassword) {
        if (rawPassword == null || rawPassword.trim().isEmpty()) {
            throw new IllegalArgumentException("Password cannot be null or empty");
        }
        
        // Simple assignment - encryption handled in web layer
        this.password = rawPassword.trim();
    }

    /**
     * Sets password without validation (for system/migration use only).
     * 
     * @param rawPassword the plain text password to store
     * @deprecated Use authentication services in DataCustodian/ThirdParty modules
     */
    @Deprecated
    public void setPasswordSecurelyNoValidation(String rawPassword) {
        if (rawPassword != null && !rawPassword.trim().isEmpty()) {
            this.password = rawPassword.trim();
        }
    }

    /**
     * Simple password verification for backward compatibility.
     * Real authentication moved to DataCustodian/ThirdParty modules.
     * 
     * @param rawPassword the plain text password to verify
     * @return true if the password matches, false otherwise
     * @deprecated Use authentication services in DataCustodian/ThirdParty modules
     */
    @Deprecated
    public boolean checkPassword(String rawPassword) {
        if (rawPassword == null || password == null) {
            return false;
        }
        return rawPassword.equals(password);
    }

    /**
     * Validates password against security policy.
     * 
     * @param rawPassword the plain text password to check
     * @return validation result with details
     */
    public static PasswordPolicy.PasswordValidationResult validatePassword(String rawPassword) {
        return passwordPolicy.validatePassword(rawPassword);
    }

    /**
     * Checks if the current password is strong according to security policy.
     * 
     * @param rawPassword the plain text password to check
     * @return true if password meets strength requirements, false otherwise
     */
    public static boolean isPasswordStrong(String rawPassword) {
        return passwordPolicy.validatePassword(rawPassword).isValid();
    }

    /**
     * Calculates password strength score (0-100).
     * 
     * @param rawPassword the plain text password to score
     * @return strength score from 0 (weakest) to 100 (strongest)
     */
    public static int getPasswordStrength(String rawPassword) {
        return passwordPolicy.calculatePasswordStrength(rawPassword);
    }

    /**
     * Updates the password if it's different from the current one.
     * Useful for password change operations.
     * 
     * @param newRawPassword the new plain text password
     * @return true if password was updated, false if it was the same
     * @deprecated Use authentication services in DataCustodian/ThirdParty modules
     */
    @Deprecated
    public boolean updatePasswordIfDifferent(String newRawPassword) {
        if (newRawPassword == null || newRawPassword.trim().isEmpty()) {
            return false;
        }
        
        // Check if the new password is different from current
        if (checkPassword(newRawPassword)) {
            return false; // Same password, no update needed
        }
        
        setPasswordSecurely(newRawPassword);
        return true;
    }

    /**
     * Post-construct callback to set account creation time.
     * Called after entity creation but before persistence.
     */
    /**
     * Spring Data's documented pattern for assigned ids: no longer new once persist() is called, not only after the
     * flush, so a delete() in the same transaction is not skipped.
     */
    @PrePersist
    protected void markNotNew() {
        newEntity = false;
    }

    /** A loaded row is not new (JPA allows one callback method per event, so @PostLoad lives here). */
    @PostLoad
    @PostPersist
    protected void onCreateRetailCustomer() {
        newEntity = false;
        if (accountCreated == null) {
            accountCreated = System.currentTimeMillis();
        }
    }

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null) return false;
        Class<?> oEffectiveClass = o instanceof HibernateProxy ? ((HibernateProxy) o).getHibernateLazyInitializer().getPersistentClass() : o.getClass();
        Class<?> thisEffectiveClass = this instanceof HibernateProxy ? ((HibernateProxy) this).getHibernateLazyInitializer().getPersistentClass() : this.getClass();
        if (thisEffectiveClass != oEffectiveClass) return false;
        RetailCustomerEntity that = (RetailCustomerEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return this instanceof HibernateProxy ? ((HibernateProxy) this).getHibernateLazyInitializer().getPersistentClass().hashCode() : getClass().hashCode();
    }

    /** Omits partyId and the password (#368: partyId is never logged). */
    @Override
    public String toString() {
        return getClass().getSimpleName() + "(" +
                "id = " + id + ", " +
                "username = " + username + ", " +
                "firstName = " + firstName + ", " +
                "lastName = " + lastName + ", " +
                "enabled = " + enabled + ", " +
                "role = " + role + ", " +
                "email = " + email + ", " +
                "phone = " + phone + ", " +
                "accountCreated = " + accountCreated + ", " +
                "lastLogin = " + lastLogin + ", " +
                "accountLocked = " + accountLocked + ", " +
                "failedLoginAttempts = " + failedLoginAttempts + ")";
    }
}