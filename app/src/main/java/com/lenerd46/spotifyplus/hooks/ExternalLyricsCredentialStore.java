package com.lenerd46.spotifyplus.hooks;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts external lyrics backend bearer credentials using Android Keystore AES-GCM
 * bound to the normalized backend endpoint via GCM Associated Authenticated Data (AAD).
 * Never falls back to plaintext storage and never migrates legacy plaintext tokens.
 */
public final class ExternalLyricsCredentialStore {
    public static final String AUTH_PREFS_NAME = "SpotifyPlusExternalLyricsAuth";
    static final String KEY_ALIAS = "spotifyplus_external_lyrics_aes_v1";
    static final String PREF_CIPHERTEXT = "lyrics_external_enc_v1";
    static final String PREF_REVISION = "lyrics_external_revision";
    static final String PREF_IV = "lyrics_external_iv_v1";
    static final String PREF_BOUND_ENDPOINT = "lyrics_external_bound_endpoint_v1";
    static final String LEGACY_PLAINTEXT_KEY = "lyrics_external_token";
    public static final String GENIUS_ENDPOINT_AAD = "https://api.genius.com";
    static final String GENIUS_PREF_IV = "genius_token_iv_v1";
    static final String GENIUS_PREF_REVISION = "genius_token_revision";
    static final String GENIUS_PREF_BOUND = "genius_token_bound_v1";
    static final String GENIUS_LEGACY_PLAINTEXT_KEY = "genius_client_access_token";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    public interface KeyProvider {
        SecretKey getOrCreateKey() throws Exception;
        SecretKey getExistingKey() throws Exception;
        void deleteKey() throws Exception;
    }

    public static final KeyProvider ANDROID_KEYSTORE_PROVIDER = new KeyProvider() {
        @Override
        public SecretKey getOrCreateKey() throws Exception {
            SecretKey existing = getExistingKey();
            if (existing != null) return existing;
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return gen.generateKey();
        }

        @Override
        public SecretKey getExistingKey() throws Exception {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry secretEntry) {
                return secretEntry.getSecretKey();
            }
            return null;
        }

        @Override
        public void deleteKey() throws Exception {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS);
            }
        }
    };

    private final KeyProvider keyProvider;
    private volatile Path sealedFile;
    private volatile Path geniusSealedFile;

    synchronized void usePrivateDirectory(Path directory) {
        sealedFile = directory.resolve("spotifyplus-lyrics-key-v1.bin");
        geniusSealedFile = directory.resolve("spotifyplus-genius-token-v1.bin");
    }

    public synchronized void ensurePrivateDirectory(Context context) {
        if (context == null) return;
        if (sealedFile == null || geniusSealedFile == null) {
            usePrivateDirectory(context.getNoBackupFilesDir().toPath());
        }
    }

    private void writeSealed(Path file, byte[] ciphertext) throws java.io.IOException {
        Path tmp = Files.createTempFile(file.getParent(), "lyrics-key-", ".tmp");
        try {
            Files.write(tmp, ciphertext);
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean hasExternalStoredMetadata(SharedPreferences authPrefs) {
        if (authPrefs == null) return false;
        return !authPrefs.getString(PREF_IV, "").isEmpty()
                || !authPrefs.getString(PREF_BOUND_ENDPOINT, "").isEmpty();
    }

    private static boolean hasGeniusStoredMetadata(SharedPreferences authPrefs) {
        if (authPrefs == null) return false;
        return !authPrefs.getString(GENIUS_PREF_IV, "").isEmpty()
                || !authPrefs.getString(GENIUS_PREF_BOUND, "").isEmpty();
    }

    public static final ExternalLyricsCredentialStore SHARED =
            new ExternalLyricsCredentialStore(ANDROID_KEYSTORE_PROVIDER);

    public ExternalLyricsCredentialStore(KeyProvider keyProvider) {
        this.keyProvider = keyProvider;
    }

    public static SharedPreferences authPrefs(Context context) {
        return context == null ? null : context.getSharedPreferences(AUTH_PREFS_NAME, Context.MODE_PRIVATE);
    }

    static boolean validToken(String token) {
        return token != null && token.length() <= 448 && token.matches("[A-Za-z0-9._~+/-]+=*");
    }

    public synchronized boolean saveCredential(SharedPreferences authPrefs, String normalizedEndpoint, String rawToken) {
        if (authPrefs == null || normalizedEndpoint == null || normalizedEndpoint.isEmpty()
                || rawToken == null || rawToken.isBlank()) {
            return false;
        }
        String cleanToken = rawToken.trim();
        if (!validToken(cleanToken)) {
            return false;
        }
        try {
            SecretKey key = keyProvider.getOrCreateKey();
            if (key == null) return false;
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            cipher.updateAAD(normalizedEndpoint.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(cleanToken.getBytes(StandardCharsets.UTF_8));
            byte[] iv = cipher.getIV();
            if (sealedFile == null) return false;
            writeSealed(sealedFile, ciphertext);
            var editor = authPrefs.edit().remove(PREF_CIPHERTEXT);
            return editor.putString(PREF_REVISION, java.util.UUID.randomUUID().toString())
                    .putString(PREF_IV, Base64.getEncoder().encodeToString(iv))
                    .putString(PREF_BOUND_ENDPOINT, normalizedEndpoint)
                    .remove(LEGACY_PLAINTEXT_KEY)
                    .commit();
        } catch (Exception unavailableOrInvalid) {
            return false;
        }
    }

    public synchronized String loadCredential(SharedPreferences authPrefs, String normalizedEndpoint) {
        if (authPrefs == null || normalizedEndpoint == null || normalizedEndpoint.isEmpty()) {
            return null;
        }
        try {
            String bound = authPrefs.getString(PREF_BOUND_ENDPOINT, "");
            String ivB64 = authPrefs.getString(PREF_IV, "");
            if (!normalizedEndpoint.equals(bound) || ivB64.length() != 16) return null;
            SecretKey key = keyProvider.getExistingKey();
            if (key == null) return null;
            if (sealedFile == null || Files.size(sealedFile) > 464) return null;
            byte[] ciphertext = Files.readAllBytes(sealedFile);
            byte[] iv = Base64.getDecoder().decode(ivB64);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(normalizedEndpoint.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(ciphertext);
            String token = new String(plain, StandardCharsets.UTF_8).trim();
            return validToken(token) ? token : null;
        } catch (Exception corruptedOrInvalidated) {
            // A transient Keystore failure must not erase the saved credential.
            return null;
        }
    }

    public boolean hasCredential(SharedPreferences authPrefs, String normalizedEndpoint) {
        if (authPrefs == null || normalizedEndpoint == null || normalizedEndpoint.isEmpty()) {
            return false;
        }
        return loadCredential(authPrefs, normalizedEndpoint) != null;
    }

    public synchronized void clearCredential(SharedPreferences authPrefs) {
        if (authPrefs == null) return;
        authPrefs.edit().remove(PREF_CIPHERTEXT).remove(PREF_IV).remove(PREF_REVISION)
                .remove(PREF_BOUND_ENDPOINT).remove(LEGACY_PLAINTEXT_KEY).commit();
        try {
            if (sealedFile != null) Files.deleteIfExists(sealedFile);
        } catch (Exception ignored) {
            // Still delete the key if the private directory is unavailable.
        }
        if (!hasGeniusStoredMetadata(authPrefs)) {
            try {
                keyProvider.deleteKey();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Encrypts and stores the user's Genius Client Access Token using Android Keystore AES-GCM
     * bound to {@link #GENIUS_ENDPOINT_AAD}. Never falls back to plaintext storage.
     */
    public synchronized boolean saveGeniusToken(SharedPreferences authPrefs, String rawToken) {
        if (authPrefs == null || rawToken == null || rawToken.isBlank()) {
            return false;
        }
        String cleanToken = rawToken.trim();
        if (!validToken(cleanToken)) {
            return false;
        }
        try {
            SecretKey key = keyProvider.getOrCreateKey();
            if (key == null) return false;
            if (geniusSealedFile == null) return false;
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            cipher.updateAAD(GENIUS_ENDPOINT_AAD.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(cleanToken.getBytes(StandardCharsets.UTF_8));
            byte[] iv = cipher.getIV();
            writeSealed(geniusSealedFile, ciphertext);
            return authPrefs.edit()
                    .putString(GENIUS_PREF_REVISION, java.util.UUID.randomUUID().toString())
                    .putString(GENIUS_PREF_IV, Base64.getEncoder().encodeToString(iv))
                    .putString(GENIUS_PREF_BOUND, GENIUS_ENDPOINT_AAD)
                    .remove(GENIUS_LEGACY_PLAINTEXT_KEY)
                    .commit();
        } catch (Exception unavailableOrInvalid) {
            return false;
        }
    }

    public synchronized String loadGeniusToken(SharedPreferences authPrefs) {
        if (authPrefs == null) {
            return null;
        }
        try {
            String bound = authPrefs.getString(GENIUS_PREF_BOUND, "");
            String ivB64 = authPrefs.getString(GENIUS_PREF_IV, "");
            if (!GENIUS_ENDPOINT_AAD.equals(bound) || ivB64.length() != 16) return null;
            SecretKey key = keyProvider.getExistingKey();
            if (key == null) return null;
            if (geniusSealedFile == null || Files.size(geniusSealedFile) > 464) return null;
            byte[] ciphertext = Files.readAllBytes(geniusSealedFile);
            byte[] iv = Base64.getDecoder().decode(ivB64);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(GENIUS_ENDPOINT_AAD.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(ciphertext);
            String token = new String(plain, StandardCharsets.UTF_8).trim();
            return validToken(token) ? token : null;
        } catch (Exception corruptedOrInvalidated) {
            // Never erase stored credential on transient keystore failure.
            return null;
        }
    }

    public boolean hasGeniusToken(SharedPreferences authPrefs) {
        return loadGeniusToken(authPrefs) != null;
    }

    public synchronized void clearGeniusToken(SharedPreferences authPrefs) {
        if (authPrefs == null) return;
        authPrefs.edit()
                .remove(GENIUS_PREF_IV)
                .remove(GENIUS_PREF_REVISION)
                .remove(GENIUS_PREF_BOUND)
                .remove(GENIUS_LEGACY_PLAINTEXT_KEY)
                .commit();
        try {
            if (geniusSealedFile != null) Files.deleteIfExists(geniusSealedFile);
        } catch (Exception ignored) {
        }
        if (!hasExternalStoredMetadata(authPrefs)) {
            try {
                keyProvider.deleteKey();
            } catch (Exception ignored) {
            }
        }
    }
}
