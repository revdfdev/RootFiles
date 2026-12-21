package org.apache.commons.compress.archivers.sevenz;

import java.security.SecureRandom;

/** Exposes Commons Compress's package-private AES-256-SHA-256 coder config with a random salt and IV. */
public final class SevenZCrypto {
    private static final int SALT_BYTES = 16;
    private static final int IV_BYTES = 16;
    private static final int NUM_CYCLES_POWER = 19;
    private static final SecureRandom RANDOM = new SecureRandom();

    private SevenZCrypto() {}

    public static SevenZMethodConfiguration aes256(char[] password) {
        byte[] salt = new byte[SALT_BYTES];
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(iv);
        return new SevenZMethodConfiguration(
            SevenZMethod.AES256SHA256,
            new AES256Options(password, salt, iv, NUM_CYCLES_POWER)
        );
    }
}
