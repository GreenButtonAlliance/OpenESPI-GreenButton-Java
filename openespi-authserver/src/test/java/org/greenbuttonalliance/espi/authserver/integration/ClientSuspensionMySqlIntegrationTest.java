/*
 * Copyright 2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.authserver.integration;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.service.ClientAdminService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** #345 client suspension and the #344 admin client API on MySQL (the shared singleton container). */
@DisplayName("#344/#345 client administration and suspension (MySQL)")
class ClientSuspensionMySqlIntegrationTest extends AbstractAuthserverIntegrationTest
		implements ClientSuspensionScenarios, ClientAdminScenarios {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private RegisteredClientRepository registeredClientRepository;

	@Override
	public MockMvc mockMvc() {
		return mockMvc;
	}

	@Override
	public JdbcTemplate jdbcTemplate() {
		return jdbcTemplate;
	}

	@Override
	public RegisteredClientRepository registeredClientRepository() {
		return registeredClientRepository;
	}

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@Override
	public DataCustodianBackchannelClient backchannelClient() {
		return backchannelClient;
	}

	@Autowired
	private ClientAdminService clientAdmin;

	@Autowired
	private PlatformTransactionManager transactionManager;

	/**
	 * #344 review: on MySQL's REPEATABLE READ an update that read the client before taking its lock saved that
	 * earlier read, undoing another administrator's change committed while it waited. The update now takes the lock
	 * first, so it reads the client only once the other change is committed.
	 */
	@Test
	@DisplayName("#348: an update waiting on another administrator's lock keeps the change committed meanwhile")
	void updateKeepsAChangeCommittedWhileItWaited() throws Exception {
		String clientId = "lost-update-" + UUID.randomUUID().toString().substring(0, 8);
		registeredClientRepository.save(RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientSecret("{noop}" + clientId + "-secret")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://tp.example/before")
				.scope("FB=4_5_15")
				.build());
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			// another administrator: locks the client, changes its redirect URI, and commits when released
			Future<?> other = threads.submit(() -> transaction.executeWithoutResult(status -> {
				jdbcTemplate.queryForList("SELECT id FROM oauth2_registered_client WHERE client_id = ? FOR UPDATE",
						String.class, clientId);
				jdbcTemplate.update("UPDATE oauth2_registered_client SET redirect_uris = ? WHERE client_id = ?",
						"https://tp.example/after", clientId);
				locked.countDown();
				try {
					release.await(30, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();

			// this administrator renames the client, and waits on the lock
			Future<Boolean> rename = threads.submit(() -> clientAdmin.update(clientId,
					current -> RegisteredClient.from(current).clientName("Renamed").build(), null, "admin-344"));
			waitUntilALockIsAwaited(clientId);
			release.countDown();
			other.get(30, TimeUnit.SECONDS);

			assertThat(rename.get(30, TimeUnit.SECONDS)).isTrue();
			assertThat(registeredClientRepository.findByClientId(clientId))
					.returns("Renamed", RegisteredClient::getClientName)
					.extracting(RegisteredClient::getRedirectUris, InstanceOfAssertFactories.collection(String.class))
					.containsExactly("https://tp.example/after");
		} finally {
			release.countDown();
			threads.shutdownNow();
		}
	}

	@Autowired
	private RegisteredClientAdminDao clientAdminDao;

	/**
	 * #344 review: an update that waits on a delete of the same client finds the client gone once the delete
	 * commits, rather than re-inserting it. The delete here has run all its statements before the update starts, so
	 * this does not exercise the deadlock that a delete locking by id first could meet; that lock order (every
	 * writer locks by client_id first) is checked by {@code RegisteredClientAdminDaoTest}.
	 */
	@Test
	@DisplayName("#348: an update waiting on a delete of the same client finds it gone")
	void updateWaitingOnADeleteFindsTheClientGone() throws Exception {
		String clientId = "delete-race-" + UUID.randomUUID().toString().substring(0, 8);
		registeredClientRepository.save(RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientSecret("{noop}" + clientId + "-secret")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.scope("FB=34_35")
				.build());
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		CountDownLatch deleted = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			// another administrator deletes the client, and commits when released
			Future<RegisteredClientAdminDao.Deleted> delete = threads.submit(() -> transaction.execute(status -> {
				RegisteredClientAdminDao.Deleted result = clientAdminDao.deleteByClientId(clientId);
				deleted.countDown();
				try {
					release.await(30, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return result;
			}));
			assertThat(deleted.await(30, TimeUnit.SECONDS)).isTrue();

			Future<Boolean> rename = threads.submit(() -> clientAdmin.update(clientId,
					current -> RegisteredClient.from(current).clientName("Renamed").build(), null, "admin-344"));
			waitUntilALockIsAwaited(clientId);
			release.countDown();

			assertThat(delete.get(30, TimeUnit.SECONDS)).returns(1, RegisteredClientAdminDao.Deleted::clients);
			assertThat(rename.get(30, TimeUnit.SECONDS)).isFalse();
			assertThat(registeredClientRepository.findByClientId(clientId)).isNull();
		} finally {
			release.countDown();
			threads.shutdownNow();
		}
	}

	/** Waits until another of the test user's connections is blocked on the client's row lock. */
	private void waitUntilALockIsAwaited(String clientId) throws InterruptedException {
		for (int i = 0; i < 300; i++) {
			// the statements are sent with their values, so the client's own lock is told from any other
			Integer waiting = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM information_schema.PROCESSLIST"
					+ " WHERE ID <> CONNECTION_ID() AND INFO LIKE '%oauth2_registered_client%FOR UPDATE%'"
					+ " AND INFO LIKE ?", Integer.class, "%" + clientId + "%");
			if (waiting != null && waiting > 0) {
				return;
			}
			Thread.sleep(100);
		}
		throw new AssertionError("the update never waited on the lock");
	}
}
