package com.haz.smsvault;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Optional passphrase encryption for backup files.
 * Format v2: "SMSV2" | iterations(4, big-endian) | salt(16) | iv(12) |
 * AES-256-GCM ciphertext. Key: PBKDF2-HmacSHA256, 600,000 iterations
 * (OWASP recommendation). Legacy SMSV1 files (210k) still decrypt.
 * The passphrase is never stored by the app.
 */
public final class CryptoUtil {
    private static final byte[] MAGIC = "SMSV2".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MAGIC_V1 = "SMSV1".getBytes(StandardCharsets.US_ASCII);
    private static final int ITERATIONS = 600_000;
    private static final int ITERATIONS_V1 = 210_000;

    private CryptoUtil() {}

    public static boolean isEncrypted(byte[] data) {
        if (data == null || data.length < MAGIC.length + 16 + 12 + 16) return false;
        boolean v2 = true, v1 = true;
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[i] != MAGIC[i]) v2 = false;
            if (data[i] != MAGIC_V1[i]) v1 = false;
        }
        return v2 || v1;
    }

    private static SecretKeySpec derive(char[] passphrase, byte[] salt) throws Exception {
        return derive(passphrase, salt, ITERATIONS);
    }

    private static SecretKeySpec derive(char[] passphrase, byte[] salt, int iterations)
            throws Exception {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, iterations, 256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
            SecretKeySpec result = new SecretKeySpec(key, "AES");
            Arrays.fill(key, (byte) 0);
            return result;
        } finally {
            spec.clearPassword();
        }
    }

    public static byte[] encrypt(byte[] plain, char[] passphrase) throws Exception {
        SecureRandom random = new SecureRandom();
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        random.nextBytes(salt);
        random.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, derive(passphrase, salt), new GCMParameterSpec(128, iv));
        byte[] cipherText = cipher.doFinal(plain);
        byte[] out = new byte[MAGIC.length + 4 + salt.length + iv.length + cipherText.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        out[5] = (byte) (ITERATIONS >>> 24); out[6] = (byte) (ITERATIONS >>> 16);
        out[7] = (byte) (ITERATIONS >>> 8); out[8] = (byte) ITERATIONS;
        System.arraycopy(salt, 0, out, MAGIC.length + 4, salt.length);
        System.arraycopy(iv, 0, out, MAGIC.length + 4 + salt.length, iv.length);
        System.arraycopy(cipherText, 0, out, MAGIC.length + 4 + salt.length + iv.length,
                cipherText.length);
        return out;
    }

    public static byte[] decrypt(byte[] data, char[] passphrase) throws Exception {
        if (!isEncrypted(data)) throw new IllegalArgumentException("Not an SMS Vault encrypted file.");
        boolean v2 = data[4] == '2';
        int offset = MAGIC.length + (v2 ? 4 : 0);
        int iterations = v2
                ? ((data[5] & 0xFF) << 24) | ((data[6] & 0xFF) << 16)
                        | ((data[7] & 0xFF) << 8) | (data[8] & 0xFF)
                : ITERATIONS_V1;
        if (iterations < 10_000 || iterations > 5_000_000) {
            throw new IllegalArgumentException("Corrupt encrypted backup file.");
        }
        byte[] salt = Arrays.copyOfRange(data, offset, offset + 16);
        byte[] iv = Arrays.copyOfRange(data, offset + 16, offset + 16 + 12);
        byte[] cipherText = Arrays.copyOfRange(data, offset + 16 + 12, data.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, derive(passphrase, salt, iterations),
                new GCMParameterSpec(128, iv));
        return cipher.doFinal(cipherText); // throws AEADBadTagException on wrong passphrase
    }

    /** Streaming encryption with the same file format; avoids holding the whole
     *  backup in memory. Caller closes both streams. */
    public static void encryptStream(InputStream in, OutputStream out, char[] passphrase)
            throws Exception {
        SecureRandom random = new SecureRandom();
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        random.nextBytes(salt);
        random.nextBytes(iv);
        out.write(MAGIC);
        out.write(new byte[]{(byte) (ITERATIONS >>> 24), (byte) (ITERATIONS >>> 16),
                (byte) (ITERATIONS >>> 8), (byte) ITERATIONS});
        out.write(salt);
        out.write(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, derive(passphrase, salt), new GCMParameterSpec(128, iv));
        try (CipherOutputStream cos = new CipherOutputStream(out, cipher)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) cos.write(buffer, 0, n);
        }
    }

    /** Streaming decryption. Throws on wrong passphrase / tampered data when the
     *  final block is read. Caller closes both streams. */
    public static void decryptStream(InputStream in, OutputStream out, char[] passphrase)
            throws Exception {
        byte[] header = new byte[MAGIC.length + 4 + 16 + 12];
        int read = 0;
        while (read < header.length) {
            int n = in.read(header, read, header.length - read);
            if (n < 0) throw new IOException("Truncated encrypted backup file.");
            read += n;
        }
        boolean v2 = header[4] == '2';
        byte[] expected = v2 ? MAGIC : MAGIC_V1;
        for (int i = 0; i < MAGIC.length; i++) {
            if (header[i] != expected[i]) {
                throw new IllegalArgumentException("Not an SMS Vault encrypted file.");
            }
        }
        int iterations = ITERATIONS_V1;
        byte[] salt, iv;
        if (v2) {
            iterations = ((header[5] & 0xFF) << 24) | ((header[6] & 0xFF) << 16)
                    | ((header[7] & 0xFF) << 8) | (header[8] & 0xFF);
            salt = Arrays.copyOfRange(header, 9, 25);
            iv = Arrays.copyOfRange(header, 25, 37);
        } else {
            // V1 header is 4 bytes shorter: the extra 4 bytes read are ciphertext.
            salt = Arrays.copyOfRange(header, 5, 21);
            iv = Arrays.copyOfRange(header, 21, 33);
            byte[] extra = Arrays.copyOfRange(header, 33, 37);
            in = new java.io.SequenceInputStream(
                    new java.io.ByteArrayInputStream(extra), in);
        }
        if (iterations < 10_000 || iterations > 5_000_000) {
            throw new IllegalArgumentException("Corrupt encrypted backup file.");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, derive(passphrase, salt, iterations),
                new GCMParameterSpec(128, iv));
        try (CipherInputStream cis = new CipherInputStream(in, cipher)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = cis.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }
}
