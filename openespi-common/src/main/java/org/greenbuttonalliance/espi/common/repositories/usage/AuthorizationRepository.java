/*
 *
 *         Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *          http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.common.repositories.usage;

import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AuthorizationRepository extends JpaRepository<AuthorizationEntity, UUID> {

	// JpaRepository provides: save(), findById(), findAll(), deleteById(), etc.

	List<AuthorizationEntity> findAllByRetailCustomerId(UUID retailCustomerId);

	@Query("SELECT a.id FROM AuthorizationEntity a WHERE a.applicationInformation.id = :applicationInformationId")
	List<UUID> findAllIdsByApplicationInformationId(@Param("applicationInformationId") UUID applicationInformationId);

	/**
	 * Authorizations granted to one Third Party application, by its OAuth client_id (row-level admin scope).
	 * A PENDING Authorization is not a granted one and is left out (#412), and so (SQL {@code <>}) is one with no
	 * status, which ESPI could not export either.
	 */
	@Query("SELECT a FROM AuthorizationEntity a WHERE a.applicationInformation.clientId = :clientId"
			+ " AND a.status <> '" + AuthorizationEntity.STATUS_PENDING + "'")
	Page<AuthorizationEntity> findAllByApplicationClientId(@Param("clientId") String clientId, Pageable pageable);

	/**
	 * The candidates for a Third Party's Bulk (#256): the customer grants (with a RetailCustomer, so never a client
	 * access token's own Authorization) of one application whose status is ACTIVE, by id. The caller still applies
	 * the live-grant rule ({@link AuthorizationEntity#isLiveCustomerGrant}: ACTIVE and inside its term, #415) and checks the
	 * Function Blocks of the parsed scope: an FB is never
	 * matched in SQL, where {@code FB=135} would contain {@code 35}.
	 */
	@Query("SELECT a FROM AuthorizationEntity a WHERE a.applicationInformation.id = :applicationInformationId"
			+ " AND a.retailCustomer IS NOT NULL AND a.status = '" + AuthorizationEntity.STATUS_ACTIVE + "'"
			+ " ORDER BY a.id")
	List<AuthorizationEntity> findActiveCustomerGrants(
			@Param("applicationInformationId") UUID applicationInformationId);

	/** Every granted Authorization (the DataCustodian admin's feed): PENDING ones are left out (#412). */
	@Query("SELECT a FROM AuthorizationEntity a WHERE a.status <> '" + AuthorizationEntity.STATUS_PENDING + "'")
	Page<AuthorizationEntity> findAllGranted(Pageable pageable);

	Optional<AuthorizationEntity> findByState(String state);

	/**
	 * Third Party token store (#146): the Authorization a TP customer obtained through one OAuth2
	 * client registration (authorization_code). Newest first, in case of duplicates.
	 */
	Optional<AuthorizationEntity> findFirstByClientRegistrationIdAndRetailCustomer_UsernameOrderByUpdatedDesc(
			String clientRegistrationId, String username);

	/**
	 * Third Party token store (#146): the TP's own client access token (client_credentials), which
	 * belongs to the Third Party, not to a customer.
	 */
	Optional<AuthorizationEntity> findFirstByClientRegistrationIdAndRetailCustomerIsNullOrderByUpdatedDesc(
			String clientRegistrationId);

	/**
	 * Third Party notifications (GHSA-4jh5-c6xr-c68p): the URIs of the Authorizations with this status whose resource,
	 * customer resource or Authorization URI is one of {@code uris}. The database's collation decides equality (on
	 * MySQL it ignores case and accents), so a caller that needs exact equality checks each row again. The tokens are
	 * not read: one that cannot be decrypted would fail the query for every row (#453).
	 */
	@Query("SELECT new org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationUris("
			+ "a.id, a.grantType, a.authorizationURI, a.resourceURI, a.customerResourceURI)"
			+ " FROM AuthorizationEntity a WHERE a.status = :status"
			+ " AND (a.resourceURI IN :uris OR a.customerResourceURI IN :uris OR a.authorizationURI IN :uris)")
	List<AuthorizationUris> findUrisByStatusAndAnyUriIn(@Param("status") String status,
														@Param("uris") java.util.Collection<String> uris);

	/** Third Party token store (#146): every Authorization a TP customer obtained, newest first. */
	List<AuthorizationEntity> findAllByRetailCustomer_UsernameAndClientRegistrationIdIsNotNullOrderByUpdatedDesc(
			String username);

	/** Back-channel idempotency lookup (#202): the Authorization provisioned for an AS grant. */
	Optional<AuthorizationEntity> findByCorrelationId(String correlationId);

	/**
	 * Moves a customer grant's access-token expiry later, never earlier (#415), in one statement that writes
	 * only {@code expires_in}. The caller never flushes a loaded entity for this, so a revoke committed in between
	 * is not overwritten, and two racing refreshes cannot store the earlier expiry. A PENDING grant (provisioned,
	 * its first token not yet saved by the AS) is moved too: a replayed code exchange reports a new expiry for it.
	 *
	 * @param expiresIn epoch milliseconds
	 * @return 1 when the correlation id names an ACTIVE or PENDING customer grant (whether or not the expiry moved),
	 *         else 0
	 */
	@Modifying
	@Query("UPDATE AuthorizationEntity a SET a.expiresIn = CASE WHEN a.expiresIn IS NULL OR a.expiresIn < :expiresIn"
			+ " THEN :expiresIn ELSE a.expiresIn END"
			+ " WHERE a.correlationId = :correlationId AND a.status IN ('" + AuthorizationEntity.STATUS_ACTIVE + "', '"
			+ AuthorizationEntity.STATUS_PENDING + "') AND a.retailCustomer IS NOT NULL")
	int extendCustomerGrantExpiry(@Param("correlationId") String correlationId, @Param("expiresIn") long expiresIn);

	/**
	 * Makes a PENDING customer grant ACTIVE (#415): the AS saved the grant's first token, or a refresh proves it did.
	 * One statement that writes only {@code status} and only from PENDING, so a grant revoked meanwhile is never
	 * revived.
	 *
	 * @return 1 when a PENDING customer grant became ACTIVE, else 0 (unknown, a client Authorization, or not PENDING)
	 */
	// flush, then clear: no caller in the same transaction goes on reading the grant as PENDING from the context
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("UPDATE AuthorizationEntity a SET a.status = '" + AuthorizationEntity.STATUS_ACTIVE + "'"
			+ " WHERE a.correlationId = :correlationId AND a.status = '" + AuthorizationEntity.STATUS_PENDING + "'"
			+ " AND a.retailCustomer IS NOT NULL")
	int activatePendingCustomerGrant(@Param("correlationId") String correlationId);

	/**
	 * Ends a customer grant (#429): the AS revoked or removed it. One statement that writes only {@code status}, from
	 * ACTIVE or PENDING, so the grant's term and expiry are never touched and a grant already ended stays as it was.
	 *
	 * @return 1 when an ACTIVE or PENDING customer grant became REVOKED, else 0 (unknown, a client Authorization, or
	 *         already REVOKED or EXPIRED)
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("UPDATE AuthorizationEntity a SET a.status = '" + AuthorizationEntity.STATUS_REVOKED + "'"
			+ " WHERE a.correlationId = :correlationId AND a.status IN ('" + AuthorizationEntity.STATUS_ACTIVE
			+ "', '" + AuthorizationEntity.STATUS_PENDING + "') AND a.retailCustomer IS NOT NULL")
	int revokeCustomerGrant(@Param("correlationId") String correlationId);

	/**
	 * Revokes a Third Party's own ACTIVE Authorizations (no RetailCustomer) with exactly this scope (#251): a new
	 * registration access token replaces the former one. One statement that writes only {@code status}; a customer
	 * grant is never touched. Selected by the indexed ApplicationInformation id, not by a subquery on its
	 * {@code client_id}, so that MySQL need not lock another Third Party's rows.
	 *
	 * @return how many Authorizations became REVOKED
	 */
	// flush, then clear: the new token set on the ApplicationInformation is written, and no loaded entity stays ACTIVE
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("UPDATE AuthorizationEntity a SET a.status = '" + AuthorizationEntity.STATUS_REVOKED + "'"
			+ " WHERE a.applicationInformation.id = :applicationInformationId"
			+ " AND a.scope = :scope AND a.status = '" + AuthorizationEntity.STATUS_ACTIVE + "'"
			+ " AND a.retailCustomer IS NULL")
	int revokeActiveByApplicationInformationIdAndScope(
			@Param("applicationInformationId") UUID applicationInformationId, @Param("scope") String scope);

	@Query("SELECT a FROM AuthorizationEntity a WHERE a.scope = :scope AND a.retailCustomer.id = :retailCustomerId")
	Optional<AuthorizationEntity> findByScope(@Param("scope") String scope, @Param("retailCustomerId") UUID retailCustomerId);

	@Query("SELECT a.id FROM AuthorizationEntity a WHERE a.retailCustomer.id = :retailCustomerId")
	List<UUID> findAllIds(@Param("retailCustomerId") UUID retailCustomerId);

	// findById is already provided by JpaRepository<AuthorizationEntity, UUID>
	// Optional<AuthorizationEntity> findById(UUID id) is inherited

	@Query("SELECT a.id FROM AuthorizationEntity a")
	List<UUID> findAllIds();

	@Modifying
	@Transactional
	@Query("DELETE FROM AuthorizationEntity a WHERE a.id = :id")
	void deleteById(@Param("id") UUID id);

	// deleteById is already provided by JpaRepository<AuthorizationEntity, UUID>
	// void deleteById(UUID id) is inherited

	Optional<AuthorizationEntity> findByAccessToken(String accessToken);

	Optional<AuthorizationEntity> findByRefreshToken(String refreshToken);

	@Query("SELECT a.id FROM AuthorizationEntity a WHERE a.thirdParty = :thirdParty AND a.scope LIKE :bulkId")
	List<UUID> findAllIdsByBulkId(@Param("thirdParty") String thirdParty, @Param("bulkId") String bulkId);

	@Query("SELECT a FROM AuthorizationEntity a WHERE a.resourceURI LIKE :uri")
	List<AuthorizationEntity> findByResourceUri(@Param("uri") String uri);

	@Query("SELECT a FROM AuthorizationEntity a WHERE a.expiresIn IS NOT NULL AND a.expiresIn < :currentTime")
	List<AuthorizationEntity> findExpiredAuthorizations(@Param("currentTime") Long currentTime);

	@Query("SELECT a FROM AuthorizationEntity a WHERE a.retailCustomer.id = :customerId AND a.applicationInformation.id = :applicationId AND (a.expiresIn IS NULL OR a.expiresIn > :currentTime)")
	List<AuthorizationEntity> findActiveByCustomerAndApplication(@Param("customerId") UUID customerId, @Param("applicationId") UUID applicationId, @Param("currentTime") Long currentTime);

}
