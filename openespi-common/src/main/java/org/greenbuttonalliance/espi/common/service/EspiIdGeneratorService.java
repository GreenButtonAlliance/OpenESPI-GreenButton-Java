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

package org.greenbuttonalliance.espi.common.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * The RFC 4122 name-based (version 5, SHA-1) UUID routine.
 * <p>
 * ESPI resource and feed ids are not built here directly: {@code CustodianIdGenerator} (#368, #372) builds each one
 * in the custodian namespace from a business key and the name secret, using this routine. The href-based and
 * time-salted generators that lived here were removed in #372.
 */
public final class EspiIdGeneratorService {

    private EspiIdGeneratorService() {
    }

    /**
     * The RFC 4122 name-based (version 5, SHA-1) UUID of {@code name} in {@code namespace}. This is the one
     * v5 routine: every generator in the project, including {@code CustodianIdGenerator}, uses it.
     *
     * @param namespace the namespace UUID
     * @param name the name to hash, as UTF-8
     * @return the version 5, IETF-variant UUID
     */
    public static UUID uuid5(UUID namespace, String name) {
        MessageDigest sha1;
        try {
            sha1 = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 algorithm not available", e);
        }
        sha1.update(uuidToBytes(namespace));
        sha1.update(name.getBytes(StandardCharsets.UTF_8));
        byte[] hash = sha1.digest();

        // Set version (5) and variant bits according to RFC 4122
        hash[6] &= 0x0f;  // clear version
        hash[6] |= 0x50;  // set to version 5
        hash[8] &= 0x3f;  // clear variant
        hash[8] |= (byte) 0x80;  // set to IETF variant

        return bytesToUuid(hash);
    }

    /** A UUID as 16 big-endian bytes. */
    private static byte[] uuidToBytes(UUID uuid) {
        byte[] bytes = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (msb >>> ((7 - i) * 8));
            bytes[8 + i] = (byte) (lsb >>> ((7 - i) * 8));
        }
        return bytes;
    }

    /** The UUID of the first 16 bytes. */
    private static UUID bytesToUuid(byte[] bytes) {
        long msb = 0;
        long lsb = 0;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (bytes[i] & 0xff);
            lsb = (lsb << 8) | (bytes[8 + i] & 0xff);
        }
        return new UUID(msb, lsb);
    }
}
