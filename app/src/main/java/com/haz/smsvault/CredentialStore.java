package com.haz.smsvault;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores the Gmail app password encrypted with a hardware-backed Android
 * Keystore key (AES-256-GCM). The plaintext never touches disk.
 */
public final class CredentialStore {
    private static final String KEY_ALIAS = "sms_vault_credential_key";
    private final SharedPreferences prefs;

    public CredentialStore(Context context) {
        prefs = context.getSharedPreferences("sms_vault", Context.MODE_PRIVATE);
    }

    public void save(String email, String appPassword) throws Exception {
        save(email, appPassword, "gmail", "imap.gmail.com", 993);
    }

    public void save(String email, String appPassword, String providerId,
                     String host, int port) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(appPassword.getBytes(StandardCharsets.UTF_8));
        prefs.edit()
                .putString("imapEmail", email)
                .putString("imapProvider", providerId)
                .putString("imapHost", host)
                .putInt("imapPort", port)
                .putString("imapPasswordEnc",
                        Base64.encodeToString(iv, Base64.NO_WRAP) + ":"
                                + Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .apply();
    }

    public String email() {
        return prefs.getString("imapEmail", null);
    }

    public String appPassword() {
        String stored = prefs.getString("imapPasswordEnc", null);
        if (stored == null) return null;
        try {
            String[] parts = stored.split(":", 2);
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] ciphertext = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    public String providerId() { return prefs.getString("imapProvider", "gmail"); }
    public String host() { return prefs.getString("imapHost", "imap.gmail.com"); }
    public int port() { return prefs.getInt("imapPort", 993); }

    public boolean hasCredentials() {
        return email() != null && appPassword() != null;
    }

    public void clear() {
        prefs.edit().remove("imapEmail").remove("imapPasswordEnc")
                .remove("imapProvider").remove("imapHost").remove("imapPort").apply();
    }

    private SecretKey key() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
