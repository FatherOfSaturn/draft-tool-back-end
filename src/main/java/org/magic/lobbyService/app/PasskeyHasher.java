package org.magic.lobbyService.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Hashes and verifies private-lobby passkeys. The raw passkey is never stored;
 * each lobby gets a fresh random salt and the persisted value is enough to
 * verify a presented passkey but not to recover it.
 */
public final class PasskeyHasher {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SALT_BYTES = 16;
    private static final String HASH_ALGORITHM = "SHA-256";

    private PasskeyHasher() {
    }

    /**
     * Creates a fresh salt and hash for a passkey.
     *
     * @param passkey the raw passkey supplied by the lobby creator
     * @return the salt and hash to persist
     */
    public static HashedPasskey hash(final String passkey) {
        byte[] saltBytes = new byte[SALT_BYTES];
        RANDOM.nextBytes(saltBytes);
        String salt = HexFormat.of().formatHex(saltBytes);
        return new HashedPasskey(salt, digest(salt, passkey));
    }

    /**
     * Verifies a presented passkey against a persisted salt and hash.
     *
     * @param passkey the presented raw passkey
     * @param salt    the persisted salt
     * @param hash    the persisted hash
     * @return {@code true} when the passkey matches
     */
    public static boolean matches(final String passkey, final String salt, final String hash) {
        if (passkey == null || salt == null || hash == null) {
            return false;
        }
        byte[] expected = hash.getBytes(StandardCharsets.UTF_8);
        byte[] actual = digest(salt, passkey).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

    private static String digest(final String salt, final String passkey) {
        try {
            MessageDigest digest = MessageDigest.getInstance(HASH_ALGORITHM);
            digest.update(salt.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) ':');
            digest.update(passkey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** Persisted passkey material. */
    public record HashedPasskey(String salt, String hash) {
    }
}
