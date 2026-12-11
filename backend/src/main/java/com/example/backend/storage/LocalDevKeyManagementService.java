package com.example.backend.storage;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("local")
public class LocalDevKeyManagementService implements KeyManagementService {

    private static final String DEFAULT_KEK_ID = "local-kek-v1";
    private static final String WRAP_ALG = "AES-256-GCM";
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH_BYTES = 12;
    private static final int GCM_TAG_LENGTH_BITS = 128;

    private final SecretKey localKek;
    private final SecureRandom secureRandom = new SecureRandom();

    public LocalDevKeyManagementService(
            @Value("${app.crypto.local-dev.kek-base64:}") String kekBase64) {
        if (kekBase64 == null || kekBase64.isBlank()) {
            throw new IllegalStateException(
                    "Missing app.crypto.local-dev.kek-base64 (or APP_CRYPTO_LOCAL_DEV_KEK_BASE64) for local profile");
        }
        byte[] keyBytes = Base64.getDecoder().decode(kekBase64.trim());
        if (keyBytes.length != 32) {
            throw new IllegalStateException(
                    "Local dev KEK must decode to exactly 32 bytes (256 bits), got " + keyBytes.length);
        }
        this.localKek = new SecretKeySpec(keyBytes, "AES");
    }

    @Override
    public WrappedDekResult wrapDek(byte[] plaintextDek, byte[] aad) {
        try {
            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, localKek, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            byte[] wrapped = cipher.doFinal(plaintextDek);
            return new WrappedDekResult(wrapped, DEFAULT_KEK_ID, WRAP_ALG, iv);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to wrap DEK in local dev KMS", ex);
        }
    }

    @Override
    public byte[] unwrapDek(
            byte[] wrappedDek,
            String kekKeyId,
            String wrapAlg,
            byte[] wrapIv,
            byte[] aad) {
        if (!DEFAULT_KEK_ID.equals(kekKeyId)) {
            throw new IllegalArgumentException("Unsupported local dev KEK key ID: " + kekKeyId);
        }
        if (!WRAP_ALG.equals(wrapAlg)) {
            throw new IllegalArgumentException("Unsupported DEK wrap algorithm: " + wrapAlg);
        }
        try {
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    localKek,
                    new GCMParameterSpec(GCM_TAG_LENGTH_BITS, wrapIv));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(wrappedDek);
        } catch (GeneralSecurityException ex) {
            throw new SecurityException("Failed to unwrap or authenticate DEK", ex);
        }
    }

    public static byte[] intToBytes(int value) {
        return ByteBuffer.allocate(Integer.BYTES).putInt(value).array();
    }
}