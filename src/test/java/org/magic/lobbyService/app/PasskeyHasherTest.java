package org.magic.lobbyService.app;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PasskeyHasherTest {

    @Test
    void shouldHashAndVerifyPasskey() {
        PasskeyHasher.HashedPasskey hashed = PasskeyHasher.hash("friends-only");

        assertNotNull(hashed.salt());
        assertNotNull(hashed.hash());
        assertNotEquals("friends-only", hashed.hash());
        assertTrue(PasskeyHasher.matches("friends-only", hashed.salt(), hashed.hash()));
        assertFalse(PasskeyHasher.matches("wrong", hashed.salt(), hashed.hash()));
    }

    @Test
    void shouldUseFreshSaltForEachHash() {
        PasskeyHasher.HashedPasskey first = PasskeyHasher.hash("same");
        PasskeyHasher.HashedPasskey second = PasskeyHasher.hash("same");

        assertNotEquals(first.salt(), second.salt());
        assertNotEquals(first.hash(), second.hash());
    }

    @Test
    void shouldRejectMissingMaterial() {
        assertFalse(PasskeyHasher.matches(null, "salt", "hash"));
        assertFalse(PasskeyHasher.matches("passkey", null, "hash"));
        assertFalse(PasskeyHasher.matches("passkey", "salt", null));
    }
}
