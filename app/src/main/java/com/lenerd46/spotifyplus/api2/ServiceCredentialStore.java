package com.lenerd46.spotifyplus.api2;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts external service credentials (e.g. ListenBrainz user tokens) using Android Keystore
 * AES-GCM bound to service + hashed account key via GCM Associated Authenticated Data (AAD).
 * Stores metadata in {@link #AUTH_PREFS_NAME} (excluded from backups) and sealed ciphertext in
 * the app's no-backup directory. Never falls back to plaintext storage.
 */
public final class ServiceCredentialStore {
    public static final String AUTH_PREFS_NAME = "SpotifyPlusServiceAuth";
    public static final String DEFAULT_ACCOUNT_KEY = "default";
    static final String KEY_ALIAS = "spotifyplus_service_auth_aes_v1";
    static final String LISTENBRAINZ_AAD_PREFIX = "https://api.listenbrainz.org|";
    static final String PREF_IV_PREFIX = "lb_token_iv_v1_";
    static final String PREF_REVISION_PREFIX = "lb_token_rev_v1_";
    static final String PREF_BOUND_PREFIX = "lb_token_bound_v1_";
    static final String SEALED_FILE_PREFIX = "spotifyplus-listenbrainz-token-v1-";
    static final String SEALED_FILE_SUFFIX = ".bin";
    static final String REDACTED = "[redacted]";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;
    private static final int MAX_TOKEN_LENGTH = 256;
    private static final int MIN_TOKEN_LENGTH = 8;
    private static final int MAX_SEALED_BYTES = MAX_TOKEN_LENGTH + 64;
    private static final Pattern TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9._~+-]{8,256}$");
    private static final Pattern ACCOUNT_KEY_PATTERN = Pattern.compile("^(default|[0-9a-f]{16})$");
    private static final Pattern AUTH_HEADER_PATTERN =
            Pattern.compile("(?i)(Authorization\\s*:\\s*(?:Token|Bearer)\\s+)([^\\s,;]+)");

    public interface KeyProvider {
        SecretKey getOrCreateKey() throws Exception;
        SecretKey getExistingKey() throws Exception;
        void deleteKey() throws Exception;
    }

    public interface CipherFactory {
        Cipher createCipher() throws Exception;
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

    public static final CipherFactory DEFAULT_CIPHER_FACTORY = () -> Cipher.getInstance(TRANSFORMATION);

    public static final ServiceCredentialStore SHARED =
            new ServiceCredentialStore(ANDROID_KEYSTORE_PROVIDER, DEFAULT_CIPHER_FACTORY);

    private final KeyProvider keyProvider;
    private final CipherFactory cipherFactory;
    private volatile Path privateDirectory;

    public ServiceCredentialStore(KeyProvider keyProvider) {
        this(keyProvider, DEFAULT_CIPHER_FACTORY);
    }

    public ServiceCredentialStore(KeyProvider keyProvider, CipherFactory cipherFactory) {
        this.keyProvider = keyProvider;
        this.cipherFactory = cipherFactory != null ? cipherFactory : DEFAULT_CIPHER_FACTORY;
    }

    public static SharedPreferences authPrefs(Context context) {
        return context == null ? null : context.getSharedPreferences(AUTH_PREFS_NAME, Context.MODE_PRIVATE);
    }

    synchronized void usePrivateDirectory(Path directory) {
        this.privateDirectory = directory;
    }

    public synchronized void ensurePrivateDirectory(Context context) {
        if (context == null) return;
        if (privateDirectory == null) {
            usePrivateDirectory(context.getNoBackupFilesDir().toPath());
        }
    }

    /**
     * Derives a 16-char lowercase SHA-256 hex account key from a normalized Spotify username,
     * falling back to {@link #DEFAULT_ACCOUNT_KEY} when blank.
     */
    public static String accountKeyForUsername(String spotifyUsername) {
        if (spotifyUsername == null) return DEFAULT_ACCOUNT_KEY;
        String normalized = spotifyUsername.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) return DEFAULT_ACCOUNT_KEY;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                int v = hash[i] & 0xFF;
                hex.append(Character.forDigit((v >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(v & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            return DEFAULT_ACCOUNT_KEY;
        }
    }

    public static boolean isValidListenBrainzToken(String rawToken) {
        if (rawToken == null) return false;
        if (rawToken.indexOf('\r') >= 0 || rawToken.indexOf('\n') >= 0 || rawToken.indexOf('\0') >= 0) {
            return false;
        }
        String clean = rawToken.trim();
        if (clean.length() < MIN_TOKEN_LENGTH || clean.length() > MAX_TOKEN_LENGTH) {
            return false;
        }
        return TOKEN_PATTERN.matcher(clean).matches();
    }

    public static String redactToken(String token) {
        return REDACTED;
    }

    public static String redactSecrets(String text, String... secrets) {
        if (text == null || text.isEmpty()) return "";
        String out = AUTH_HEADER_PATTERN.matcher(text).replaceAll("$1" + REDACTED);
        if (secrets != null) {
            for (String secret : secrets) {
                if (secret != null && !secret.isEmpty()) {
                    out = out.replace(secret, REDACTED);
                }
            }
        }
        return out;
    }

    private Path sealedFileForAccountKey(String accountKey) {
        if (privateDirectory == null || accountKey == null || !ACCOUNT_KEY_PATTERN.matcher(accountKey).matches()) {
            return null;
        }
        return privateDirectory.resolve(SEALED_FILE_PREFIX + accountKey + SEALED_FILE_SUFFIX);
    }

    private void writeSealed(Path file, byte[] ciphertext) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = Files.createTempFile(parent, "service-key-", ".tmp");
        try {
            Files.write(tmp, ciphertext);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException | UnsupportedOperationException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean hasAnyStoredMetadata(SharedPreferences authPrefs) {
        if (authPrefs == null) return false;
        Map<String, ?> all = authPrefs.getAll();
        if (all == null || all.isEmpty()) return false;
        for (String key : all.keySet()) {
            if (key != null && (key.startsWith(PREF_IV_PREFIX) || key.startsWith(PREF_BOUND_PREFIX))) {
                Object val = all.get(key);
                if (val instanceof String s && !s.isEmpty()) return true;
            }
        }
        return false;
    }

    public synchronized boolean saveListenBrainzToken(
            SharedPreferences authPrefs,
            String spotifyUsername,
            String rawToken
    ) {
        if (authPrefs == null || !isValidListenBrainzToken(rawToken)) {
            return false;
        }
        String accountKey = accountKeyForUsername(spotifyUsername);
        String cleanToken = rawToken.trim();
        String boundAad = LISTENBRAINZ_AAD_PREFIX + accountKey;
        try {
            SecretKey key = keyProvider.getOrCreateKey();
            if (key == null) return false;
            Path sealedFile = sealedFileForAccountKey(accountKey);
            if (sealedFile == null) return false;
            Cipher cipher = cipherFactory.createCipher();
            cipher.init(Cipher.ENCRYPT_MODE, key);
            cipher.updateAAD(boundAad.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(cleanToken.getBytes(StandardCharsets.UTF_8));
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length == 0) return false;
            writeSealed(sealedFile, ciphertext);
            return authPrefs.edit()
                    .putString(PREF_REVISION_PREFIX + accountKey, UUID.randomUUID().toString())
                    .putString(PREF_IV_PREFIX + accountKey, Base64.getEncoder().encodeToString(iv))
                    .putString(PREF_BOUND_PREFIX + accountKey, boundAad)
                    .commit();
        } catch (Exception unavailableOrInvalid) {
            return false;
        }
    }

    public synchronized String loadListenBrainzToken(
            SharedPreferences authPrefs,
            String spotifyUsername
    ) {
        if (authPrefs == null) {
            return null;
        }
        String accountKey = accountKeyForUsername(spotifyUsername);
        String expectedAad = LISTENBRAINZ_AAD_PREFIX + accountKey;
        try {
            String bound = authPrefs.getString(PREF_BOUND_PREFIX + accountKey, "");
            String ivB64 = authPrefs.getString(PREF_IV_PREFIX + accountKey, "");
            if (!expectedAad.equals(bound) || ivB64 == null || ivB64.length() != 16) {
                return null;
            }
            SecretKey key = keyProvider.getExistingKey();
            if (key == null) return null;
            Path sealedFile = sealedFileForAccountKey(accountKey);
            if (sealedFile == null || !Files.isRegularFile(sealedFile) || Files.size(sealedFile) > MAX_SEALED_BYTES) {
                return null;
            }
            byte[] ciphertext = Files.readAllBytes(sealedFile);
            byte[] iv = Base64.getDecoder().decode(ivB64);
            Cipher cipher = cipherFactory.createCipher();
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(expectedAad.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(ciphertext);
            String token = new String(plain, StandardCharsets.UTF_8).trim();
            return isValidListenBrainzToken(token) ? token : null;
        } catch (Exception corruptedOrInvalidated) {
            // Never erase a saved credential on transient keystore failure.
            return null;
        }
    }

    public boolean hasListenBrainzToken(SharedPreferences authPrefs, String spotifyUsername) {
        return loadListenBrainzToken(authPrefs, spotifyUsername) != null;
    }

    public synchronized void clearListenBrainzToken(SharedPreferences authPrefs, String spotifyUsername) {
        if (authPrefs == null) return;
        String accountKey = accountKeyForUsername(spotifyUsername);
        authPrefs.edit()
                .remove(PREF_IV_PREFIX + accountKey)
                .remove(PREF_REVISION_PREFIX + accountKey)
                .remove(PREF_BOUND_PREFIX + accountKey)
                .commit();
        try {
            Path sealedFile = sealedFileForAccountKey(accountKey);
            if (sealedFile != null) Files.deleteIfExists(sealedFile);
        } catch (Exception ignored) {
        }
        if (!hasAnyStoredMetadata(authPrefs)) {
            try {
                keyProvider.deleteKey();
            } catch (Exception ignored) {
            }
        }
    }
}
