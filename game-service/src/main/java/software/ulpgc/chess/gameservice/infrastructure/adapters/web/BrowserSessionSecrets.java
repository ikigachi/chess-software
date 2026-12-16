package software.ulpgc.chess.gameservice.infrastructure.adapters.web;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

final class BrowserSessionSecrets {
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    BrowserSessionSecrets(String encodedKey) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("The browser session key must be 32 random bytes encoded in Base64.");
        }
        if (decoded.length != 32)
            throw new IllegalArgumentException("The browser session key must be 32 random bytes encoded in Base64.");
        key = new SecretKeySpec(decoded, "AES");
    }

    byte[] fingerprint(String credential) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(credential.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not fingerprint the browser credential.", exception);
        }
    }

    byte[] encryptAccountToken(byte[] fingerprint, String token) {
        if (token == null) return null;
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, nonce, fingerprint, token.getBytes(StandardCharsets.UTF_8));
        return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
    }

    String decryptAccountToken(byte[] fingerprint, byte[] sealedToken) {
        if (sealedToken == null) return null;
        if (sealedToken.length < NONCE_BYTES + TAG_BITS / Byte.SIZE)
            throw new IllegalStateException("The encrypted account token is invalid.");
        ByteBuffer bytes = ByteBuffer.wrap(sealedToken);
        byte[] nonce = new byte[NONCE_BYTES];
        bytes.get(nonce);
        byte[] encrypted = new byte[bytes.remaining()];
        bytes.get(encrypted);
        return new String(cipher(Cipher.DECRYPT_MODE, nonce, fingerprint, encrypted), StandardCharsets.UTF_8);
    }

    private byte[] cipher(int mode, byte[] nonce, byte[] fingerprint, byte[] data) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(fingerprint);
            return cipher.doFinal(data);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not protect the browser session token.", exception);
        }
    }
}
