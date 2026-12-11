package com.example.backend.storage;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

@Service
public class ChunkedAesGcmService {

    public static final String ALGORITHM_ID = "AES-256-GCM-CHUNKED";
    public static final int DEFAULT_CHUNK_SIZE_BYTES = 1024 * 1024; // 1 MB
    public static final int DEK_LENGTH_BYTES = 32; // 256 bits
    public static final int BASE_IV_LENGTH_BYTES = 16;
    public static final int GCM_NONCE_LENGTH_BYTES = 12; // 96 bits (recommended for GCM)
    public static final int GCM_TAG_LENGTH_BITS = 128;
    public static final int MAX_CHUNK_CIPHERTEXT_BYTES = 64 * 1024 * 1024; // sanity guard against corrupted length headers

    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String NONCE_KDF_ALG = "HmacSHA256";

    private final SecureRandom secureRandom = new SecureRandom();

    public record EncryptionResult(
            long plaintextSizeBytes,
            long ciphertextSizeBytes,
            String plaintextSha256) {}

    public byte[] generateDek() {
        byte[] dek = new byte[DEK_LENGTH_BYTES];
        secureRandom.nextBytes(dek);
        return dek;
    }

    public byte[] generateBaseIv() {
        byte[] baseIv = new byte[BASE_IV_LENGTH_BYTES];
        secureRandom.nextBytes(baseIv);
        return baseIv;
    }

    public EncryptionResult encryptStream(
            InputStream plaintextIn,
            OutputStream ciphertextOut,
            byte[] dekBytes,
            byte[] baseIv,
            int chunkSizeBytes,
            String versionContextAad) throws IOException {
        validateKeyAndIv(dekBytes, baseIv);
        if (chunkSizeBytes <= 0) {
            throw new IllegalArgumentException("chunkSizeBytes must be positive");
        }

        SecretKey key = new SecretKeySpec(dekBytes, "AES");
        MessageDigest sha256 = newSha256Digest();
        DataOutputStream out = new DataOutputStream(ciphertextOut);

        byte[] buffer = new byte[chunkSizeBytes];
        long totalPlaintextBytes = 0L;
        long totalCiphertextBytes = 0L;
        long chunkIndex = 0L;

        while (true) {
            int read = readFullChunk(plaintextIn, buffer);
            if (read == -1) {
                break;
            }

            totalPlaintextBytes += read;
            sha256.update(buffer, 0, read);

            byte[] chunkNonce = deriveChunkNonce(baseIv, chunkIndex);
            byte[] chunkAad = buildChunkAad(versionContextAad, chunkIndex);
            byte[] encryptedChunk = encryptChunk(key, chunkNonce, chunkAad, buffer, read);

            out.writeInt(encryptedChunk.length);
            out.write(encryptedChunk);
            totalCiphertextBytes += Integer.BYTES + (long) encryptedChunk.length;
            chunkIndex++;
        }

        out.flush();
        String digestHex = HexFormat.of().formatHex(sha256.digest());
        return new EncryptionResult(totalPlaintextBytes, totalCiphertextBytes, digestHex);
    }

    public long decryptStream(
            InputStream ciphertextIn,
            OutputStream plaintextOut,
            byte[] dekBytes,
            byte[] baseIv,
            String versionContextAad) throws IOException {
        validateKeyAndIv(dekBytes, baseIv);

        SecretKey key = new SecretKeySpec(dekBytes, "AES");
        DataInputStream in = new DataInputStream(ciphertextIn);
        long totalPlaintextBytes = 0L;
        long chunkIndex = 0L;

        while (true) {
            int chunkLength;
            try {
                chunkLength = in.readInt();
            } catch (EOFException eof) {
                // Clean end of stream between framed chunks
                break;
            }

            if (chunkLength <= 16 || chunkLength > MAX_CHUNK_CIPHERTEXT_BYTES) {
                throw new SecurityException("Invalid encrypted chunk length: " + chunkLength);
            }

            byte[] encryptedChunk = new byte[chunkLength];
            in.readFully(encryptedChunk);

            byte[] chunkNonce = deriveChunkNonce(baseIv, chunkIndex);
            byte[] chunkAad = buildChunkAad(versionContextAad, chunkIndex);
            byte[] decryptedChunk = decryptChunk(key, chunkNonce, chunkAad, encryptedChunk);

            plaintextOut.write(decryptedChunk);
            totalPlaintextBytes += decryptedChunk.length;
            chunkIndex++;
        }

        plaintextOut.flush();
        return totalPlaintextBytes;
    }

    private byte[] encryptChunk(
            SecretKey key, byte[] nonce, byte[] aad, byte[] input, int length) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(input, 0, length);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-256-GCM chunk encryption failed", ex);
        }
    }

    private byte[] decryptChunk(
            SecretKey key, byte[] nonce, byte[] aad, byte[] encryptedChunk) {
        try {
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(encryptedChunk);
        } catch (GeneralSecurityException ex) {
            throw new SecurityException(
                    "AES-256-GCM authentication or decryption failed (data may be tampered or corrupted)",
                    ex);
        }
    }

    private byte[] deriveChunkNonce(byte[] baseIv, long chunkIndex) {
        try {
            Mac mac = Mac.getInstance(NONCE_KDF_ALG);
            mac.init(new SecretKeySpec(baseIv, NONCE_KDF_ALG));
            byte[] indexBytes = ByteBuffer.allocate(Long.BYTES).putLong(chunkIndex).array();
            byte[] macOutput = mac.doFinal(indexBytes);
            byte[] nonce = new byte[GCM_NONCE_LENGTH_BYTES];
            System.arraycopy(macOutput, 0, nonce, 0, GCM_NONCE_LENGTH_BYTES);
            return nonce;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to derive per-chunk GCM nonce", ex);
        }
    }

    private byte[] buildChunkAad(String versionContextAad, long chunkIndex) {
        String base = versionContextAad != null ? versionContextAad : "";
        String combined = base + "|chunk:" + chunkIndex;
        return combined.getBytes(StandardCharsets.UTF_8);
    }

    private int readFullChunk(InputStream in, byte[] buffer) throws IOException {
        int totalRead = 0;
        while (totalRead < buffer.length) {
            int n = in.read(buffer, totalRead, buffer.length - totalRead);
            if (n == -1) {
                return totalRead == 0 ? -1 : totalRead;
            }
            totalRead += n;
        }
        return totalRead;
    }

    private void validateKeyAndIv(byte[] dekBytes, byte[] baseIv) {
        if (dekBytes == null || dekBytes.length != DEK_LENGTH_BYTES) {
            throw new IllegalArgumentException("DEK must be 32 bytes (256 bits)");
        }
        if (baseIv == null || baseIv.length < BASE_IV_LENGTH_BYTES) {
            throw new IllegalArgumentException("baseIv must be at least 16 bytes");
        }
    }

    private MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}