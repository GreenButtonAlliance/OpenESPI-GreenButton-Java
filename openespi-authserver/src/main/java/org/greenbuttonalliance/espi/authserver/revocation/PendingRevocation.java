/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.revocation;

import java.time.Instant;

/**
 * One outbox row: a revocation the DC has not yet acknowledged. {@code lastError} is the failure code of the last
 * attempt, or null; {@code failedAt} is set once the sender gave up; such a row is kept and still claimed when its
 * next attempt is due. {@code generation} counts how often the grant's revocation was queued again while the row
 * existed: the sender writes its outcome only at the generation it leased (PR #435 round 3, option A).
 */
public record PendingRevocation(String correlationId, GrantRevocationReason reason, Instant createdAt, int attempts,
		Instant failedAt, String lastError, long generation) {
}
