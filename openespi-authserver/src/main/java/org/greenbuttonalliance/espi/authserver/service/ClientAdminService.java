/*
 *
 *    Copyright (c) 2018-2026 Green Button Alliance, Inc.
 *
 *    Portions (c) 2013-2018 EnergyOS.org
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

package org.greenbuttonalliance.espi.authserver.service;

import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao.ApplicationInfo;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao.Compliance;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.OptionalInt;
import java.util.function.UnaryOperator;

/**
 * The admin client API's changes to a client that write more than one row, each in one transaction (#344):
 * creating a client with its ESPI data, updating it, and revoking its tokens.
 *
 * <p>An update and a token revocation lock the client's row first ({@link RegisteredClientAdminDao#lockByClientId}),
 * as a delete does, before any other statement of their transaction. A client deleted meanwhile is then not found
 * (#348, #349), rather than an update re-inserting it: Spring's {@code JdbcRegisteredClientRepository.save} INSERTs
 * when it finds no row with the client's id. And an update applies to the client as it is once locked, never to
 * an earlier read of it, on MySQL's REPEATABLE READ too (#344 review).
 *
 * <p>The update and the token revocation always run in a transaction of their own ({@code REQUIRES_NEW}, #344
 * review): joined to a caller's transaction that had already read the client, the lock would no longer be the
 * first statement, and on MySQL the read after it would see that earlier snapshot.
 */
@Service
public class ClientAdminService {

	private final RegisteredClientRepository registeredClientRepository;
	private final RegisteredClientAdminDao dao;

	public ClientAdminService(RegisteredClientRepository registeredClientRepository, RegisteredClientAdminDao dao) {
		this.registeredClientRepository = registeredClientRepository;
		this.dao = dao;
	}

	/**
	 * Saves a new client with its ESPI application info and columns. If any write fails, none of them is kept
	 * (#351: a create no longer leaves a client without its ESPI data).
	 */
	@Transactional
	public void create(RegisteredClient client, ApplicationInfo info, Compliance compliance, String createdBy) {
		registeredClientRepository.save(client);
		dao.insertApplicationInfo(info);
		if (dao.setCreated(client.getClientId(), compliance, createdBy) != 1) {
			throw new IllegalStateException("The new client's row was not found");
		}
	}

	/**
	 * Applies {@code change} to the client as it is once its row is locked, and saves it with its ESPI columns, in
	 * one transaction (#348). The change is applied to the client read after the lock, so it never overwrites another
	 * administrator's update made since the caller looked the client up.
	 *
	 * @param compliance the ESPI columns to change, or null to change none
	 * @param updatedBy  who made the change; recorded with the ESPI columns
	 * @return false if the client does not exist (or no longer does), in which case nothing is written
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public boolean update(String clientId, UnaryOperator<RegisteredClient> change, Compliance compliance,
						  String updatedBy) {
		// #344 review: the lock is the transaction's first statement, so the client is read after it (see
		// RegisteredClientAdminDao.lockByClientId)
		if (dao.lockByClientId(clientId).isEmpty()) {
			return false;
		}
		RegisteredClient client = registeredClientRepository.findByClientId(clientId);
		if (client == null) {
			return false;
		}
		RegisteredClient updated = change.apply(client);
		registeredClientRepository.save(updated);
		// #344 review: the application info keeps the client's name, written on every update so a name that
		// differed before is repaired too
		dao.renameApplicationInfo(clientId, updated.getClientName());
		if (compliance != null) {
			dao.updateCompliance(clientId, compliance, updatedBy);
		}
		return true;
	}

	/**
	 * Deletes all of the client's authorizations, so that none of its access or refresh tokens works any longer
	 * (#349). The client itself stays.
	 *
	 * @return how many authorizations were deleted, or empty if the client does not exist
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public OptionalInt revokeTokens(String clientId) {
		return dao.lockByClientId(clientId)
				.map(id -> OptionalInt.of(dao.deleteAuthorizations(id)))
				.orElseGet(OptionalInt::empty);
	}
}
