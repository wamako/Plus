package com.lenerd46.spotifyplus.api2;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Handles cross-extension shared suite storage (@suite/*) and full backup/restore (@backup/*). */
public final class StorageBackupHelper {
    public static final String BACKUP_FORMAT = "spotifyplus-backup-v1";
    public static final String SETTINGS_SCRIPT_ID = "com.lenerd.settings";
    public static final String SUITE_PREFIX = "com.wamako.";
    public static final String SUITE_SHARED_PREFS = "com.wamako.suite";
    public static final String SUITE_KEY_PREFIX = "@suite/";
    public static final String BACKUP_KEY_PREFIX = "@backup/";
    private static final String EXTENSION_STATE_FILE = ".spotifyplus-extension-state.json";
    public static final int REQUEST_BACKUP_RESTORE_FILE = 0x5350424B;

    private static final String TAG = "SpotifyPlus:Backup";
    // A 25,000-session history alone can exceed 10 MiB before JSON escaping.
    private static final int MAX_BACKUP_MIB = 32;
    static final int MAX_BACKUP_BYTES = MAX_BACKUP_MIB * 1024 * 1024;

    private static int resultSequence = 0;
    private static String lastResultJson = "{\"sequence\":0,\"ok\":true,\"action\":\"idle\",\"message\":\"Ready\"}";
    private static String pendingRestoreJson = "";
    private static JSONObject pendingRestorePreview;
    private static String lastDiagnosticReport = "";

    private StorageBackupHelper() {}

    public static String resolvePrefsName(String scriptId, String key) {
        if (scriptId != null && scriptId.startsWith(SUITE_PREFIX)
                && key != null && key.startsWith(SUITE_KEY_PREFIX)) {
            return SUITE_SHARED_PREFS;
        }
        return scriptId;
    }

    public static boolean isBackupKey(String scriptId, String key) {
        return SETTINGS_SCRIPT_ID.equals(scriptId) && key != null && key.startsWith(BACKUP_KEY_PREFIX);
    }

    public static boolean localProviderKey(String store, String key) {
        if (!"SpotifyPlus".equals(store) || key == null) return false;
        return key.startsWith("lyrics_external_")
                || key.startsWith("lyrics_genius_token")
                || key.startsWith("genius_token")
                || "genius_client_access_token".equals(key);
    }

    public static boolean isAllowedBackupPrefName(String name, Set<String> extraExtensionIds) {
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            return false;
        }
        // Local lyric copies and external provider auth tokens stay outside exports.
        if ("SpotifyPlusImportedLyrics".equals(name)
                || "SpotifyPlusExternalLyricsAuth".equals(name)
                || "SpotifyPlusServiceAuth".equals(name)) return false;
        if ("SpotifyPlus".equals(name)
                || "SpotifyPlusGlass".equals(name)
                || "SpotifyPlusLayout".equals(name)
                || "SpotifyPlusAPI2".equals(name)
                || "spotifyplus_elevated".equals(name)
                || SUITE_SHARED_PREFS.equals(name)) {
            return true;
        }
        if (name.startsWith(SUITE_PREFIX) || name.startsWith("com.lenerd.") || name.startsWith("spotifyplus_")) {
            return true;
        }
        return extraExtensionIds != null && extraExtensionIds.contains(name);
    }

    public static JSONObject serializePrefValue(Object value) throws Exception {
        JSONObject entry = new JSONObject();
        if (value instanceof Boolean) {
            entry.put("t", "b");
            entry.put("v", value);
        } else if (value instanceof Integer) {
            entry.put("t", "i");
            entry.put("v", value);
        } else if (value instanceof Long) {
            entry.put("t", "l");
            entry.put("v", String.valueOf(value));
        } else if (value instanceof Float) {
            entry.put("t", "f");
            entry.put("v", ((Float) value).doubleValue());
        } else if (value instanceof Set<?>) {
            entry.put("t", "ss");
            JSONArray arr = new JSONArray();
            for (Object item : (Set<?>) value) {
                if (item != null) arr.put(String.valueOf(item));
            }
            entry.put("v", arr);
        } else {
            entry.put("t", "s");
            entry.put("v", value == null ? "" : String.valueOf(value));
        }
        return entry;
    }

    private static Object decodePrefEntry(Object rawEntry) throws Exception {
        if (rawEntry instanceof JSONObject entry && entry.has("t") && entry.has("v")) {
            String type = entry.getString("t");
            switch (type) {
                case "b": return entry.getBoolean("v");
                case "i": return entry.getInt("v");
                case "l":
                    Object lv = entry.get("v");
                    return lv instanceof Number ? ((Number) lv).longValue() : Long.parseLong(String.valueOf(lv));
                case "f": return (float) entry.getDouble("v");
                case "ss":
                    JSONArray arr = entry.getJSONArray("v");
                    Set<String> set = new LinkedHashSet<>();
                    for (int i=0;i<arr.length();i++) set.add(arr.getString(i));
                    return set;
                default: return String.valueOf(entry.get("v"));
            }
        }
        if (rawEntry instanceof Boolean || rawEntry instanceof Integer || rawEntry instanceof Long) return rawEntry;
        if (rawEntry instanceof Double || rawEntry instanceof Float) return ((Number)rawEntry).floatValue();
        return String.valueOf(rawEntry);
    }

    public static void applyPrefEntry(SharedPreferences.Editor editor, String key, Object rawEntry) throws Exception {
        Object value=decodePrefEntry(rawEntry);
        if (value instanceof Boolean b) editor.putBoolean(key,b);
        else if (value instanceof Integer i) editor.putInt(key,i);
        else if (value instanceof Long l) editor.putLong(key,l);
        else if (value instanceof Float f) editor.putFloat(key,f);
        else if (value instanceof Set<?> set) {
            Set<String> strings=new LinkedHashSet<>();
            for (Object item:set) strings.add((String)item);
            editor.putStringSet(key,strings);
        } else editor.putString(key,(String)value);
    }

    public static JSONObject validateBackupObject(JSONObject root, Set<String> extraExtensionIds) throws Exception {
        if (root == null) throw new IllegalArgumentException("Backup JSON must be an object.");
        String format = root.optString("format", "");
        if (!BACKUP_FORMAT.equals(format)) {
            throw new IllegalArgumentException("Unsupported backup format: " + (format.isEmpty() ? "(missing)" : format));
        }
        JSONObject prefs = root.optJSONObject("sharedPrefs");
        if (prefs == null) {
            throw new IllegalArgumentException("Backup JSON is missing sharedPrefs.");
        }
        Iterator<String> names = prefs.keys();
        while (names.hasNext()) {
            String prefName = names.next();
            if (!isAllowedBackupPrefName(prefName, extraExtensionIds)) {
                throw new IllegalArgumentException("Disallowed preference store in backup: " + prefName);
            }
            if (prefs.optJSONObject(prefName) == null) {
                throw new IllegalArgumentException("Invalid preference map for store: " + prefName);
            }
            if ("SpotifyPlusLayout".equals(prefName)) decodeLayoutBackup(prefs.getJSONObject(prefName));
        }
        if (root.has("theme") && root.opt("theme") != JSONObject.NULL && root.optJSONObject("theme") == null) {
            throw new IllegalArgumentException("Backup theme block must be a JSON object.");
        }
        if (root.has("extensionManagement")) {
            JSONObject extensionManagement = root.optJSONObject("extensionManagement");
            if (extensionManagement == null) throw new IllegalArgumentException("Backup extensionManagement block must be a JSON object.");
            validateExtensionManagementState(extensionManagement);
        }
        return root;
    }

    private static com.lenerd46.spotifyplus.features.LayoutProfiles.Profile decodeLayoutBackup(JSONObject entries) throws Exception {
        JSONObject profile = new JSONObject();
        for (String key : new String[]{"schema_version","density","width"}) {
            if (!entries.has(key)) continue;
            Object value = decodePrefEntry(entries.get(key));
            profile.put(key,value);
        }
        if (profile.length() == 0) return null;
        return UnifiedSettingsBridge.layout(profile);
    }
    private static JSONObject validateExtensionManagementState(JSONObject state) throws Exception {
        JSONObject normalized = new JSONObject();
        Iterator<String> ids = state.keys();
        while (ids.hasNext()) {
            String id = ids.next();
            if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) throw new IllegalArgumentException("Invalid extension ID in management backup.");
            JSONObject raw = state.optJSONObject(id);
            if (raw == null) throw new IllegalArgumentException("Invalid management state for extension " + id + ".");
            JSONObject item = new JSONObject();
            if (raw.has("enabled")) {
                if (!(raw.opt("enabled") instanceof Boolean)) throw new IllegalArgumentException("Invalid enabled state for extension " + id + ".");
                item.put("enabled", raw.getBoolean("enabled"));
            }
            if (raw.has("quarantined")) {
                if (!(raw.opt("quarantined") instanceof Boolean)) throw new IllegalArgumentException("Invalid quarantine state for extension " + id + ".");
                item.put("quarantined", raw.getBoolean("quarantined"));
            }
            if (raw.has("quarantineReason")) {
                String reason = raw.optString("quarantineReason", "");
                if (reason.length() > 500) throw new IllegalArgumentException("Quarantine reason is too long for extension " + id + ".");
                item.put("quarantineReason", reason);
            }
            if (raw.has("quarantinedAt")) {
                String time = raw.optString("quarantinedAt", "");
                if (time.length() > 40) throw new IllegalArgumentException("Quarantine timestamp is invalid for extension " + id + ".");
                item.put("quarantinedAt", time);
            }
            normalized.put(id, item);
        }
        return normalized;
    }

    private static JSONObject readExtensionManagementState(Context context) {
        File stateFile = new File(new File(context.getFilesDir(), "spotifyplus-installed-extensions"), EXTENSION_STATE_FILE);
        if (!stateFile.isFile()) return new JSONObject();
        try {
            String raw = new String(Files.readAllBytes(stateFile.toPath()), StandardCharsets.UTF_8);
            return validateExtensionManagementState(new JSONObject(raw));
        } catch (Exception error) {
            Log.w(TAG, "Skipping invalid extension management state during backup", error);
            return new JSONObject();
        }
    }

    private static void restoreExtensionManagementState(Context context, JSONObject rawState) throws Exception {
        JSONObject state = validateExtensionManagementState(rawState);
        File root = new File(context.getFilesDir(), "spotifyplus-installed-extensions");
        if (!root.isDirectory() && !root.mkdirs()) throw new IllegalStateException("Could not create extension storage for restored settings.");
        File destination = new File(root, EXTENSION_STATE_FILE);
        File temporary = new File(root, EXTENSION_STATE_FILE + ".tmp");
        byte[] bytes = state.toString(2).getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            out.write(bytes);
            out.flush();
        }
        try {
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static synchronized String handleBackupGet(Context context, String key) {
        if (context == null) return null;
        try {
            return switch (key) {
                case "@backup/stats" -> buildStatsJson(context).toString();
                case "@backup/export-json" -> buildBackupObject(context).toString();
                case "@backup/last-result" -> lastResultJson;
                case "@backup/pending-preview" -> pendingRestorePreview == null ? null : pendingRestorePreview.toString();
                case "@backup/diagnostic-preview" -> buildDiagnosticPreview(context).toString();
                default -> null;
            };
        } catch (Exception e) {
            Log.e(TAG, "Backup read failed for " + key, e);
            return recordResult(false, key, "Backup read failed: " + safeMsg(e), null);
        }
    }

    public static synchronized void handleBackupSet(Activity activity, String key, Object rawValue) {
        if (activity == null) return;
        try {
            String text = unwrapJsonString(rawValue);
            switch (key) {
                case "@backup/save-downloads" -> saveBackupToDownloads(activity);
                case "@backup/import-json" -> importBackupJson(activity, text, "import-json");
                case "@backup/pick-file" -> launchFilePicker(activity);
                case "@backup/confirm-pending" -> confirmPendingRestore(activity, text);
                case "@backup/cancel-pending" -> cancelPendingRestore();
                case "@backup/share-diagnostics" -> shareDiagnostics(activity);
                default -> recordResult(false, key, "Unknown backup command: " + key, null);
            }
        } catch (Exception e) {
            Log.e(TAG, "Backup action failed for " + key, e);
            recordResult(false, key, safeMsg(e), null);
        }
    }

    public static synchronized boolean handleActivityResult(Context context, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_BACKUP_RESTORE_FILE) return false;
        if (context == null) {
            clearPendingRestore();
            recordResult(false, "pick-file", "Could not read the selected backup.", null);
            return true;
        }
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            clearPendingRestore();
            recordResult(true, "pick-file-cancel", "File picker cancelled; no settings were changed.", null);
            return true;
        }
        Uri uri = data.getData();
        try {
            ContentResolver resolver = context.getContentResolver();
            String jsonText;
            try (InputStream in = resolver.openInputStream(uri)) {
                if (in == null) throw new IllegalStateException("Could not open selected file.");
                jsonText = readBackupFile(in);
            }
            previewBackupJson(context, jsonText, "file", safeFileName(uri));
            recordResult(true, "preview-file", "Backup passed validation. Review the preview before restoring.", null);
            com.lenerd46.spotifyplus.features.FeatureSheets.toast("Backup preview ready in Spotify Plus settings.");
        } catch (Exception e) {
            Log.e(TAG, "Failed restoring selected backup file", e);
            clearPendingRestore();
            recordResult(false, "pick-file", "Restore failed: " + safeMsg(e), null);
            com.lenerd46.spotifyplus.features.FeatureSheets.toast("Backup preview failed: " + safeMsg(e));
        }
        return true;
    }

    private static JSONObject previewBackupJson(Context context, String rawJson, String source, String fileName) throws Exception {
        if (rawJson == null || rawJson.isBlank()) throw new IllegalArgumentException("Backup JSON is empty.");
        Object parsed = new JSONTokener(rawJson).nextValue();
        if (!(parsed instanceof JSONObject backup)) throw new IllegalArgumentException("Backup JSON must be an object.");
        validateBackupObject(backup, discoverExtensionIds(context));

        JSONObject prefs = backup.getJSONObject("sharedPrefs");
        int totalKeys = 0;
        Iterator<String> names = prefs.keys();
        while (names.hasNext()) {
            JSONObject entries = prefs.getJSONObject(names.next());
            totalKeys += entries.length();
        }
        JSONObject management = backup.optJSONObject("extensionManagement");
        JSONObject preview = new JSONObject();
        preview.put("token", UUID.randomUUID().toString());
        preview.put("source", source);
        preview.put("fileName", fileName == null ? "" : fileName);
        preview.put("exportedAt", backup.optLong("exportedAt", 0));
        preview.put("spotifyVersion", backup.optString("spotifyVersion", "Unknown"));
        preview.put("moduleVersion", backup.optString("moduleVersion", "Unknown"));
        preview.put("prefStores", prefs.length());
        preview.put("totalKeys", totalKeys);
        preview.put("hasTheme", backup.optJSONObject("theme") != null);
        preview.put("managedExtensions", management == null ? 0 : management.length());
        pendingRestoreJson = rawJson;
        pendingRestorePreview = preview;
        return preview;
    }

    private static String safeFileName(Uri uri) {
        if (uri == null) return "";
        String name = uri.getLastPathSegment();
        if (name == null) return "";
        int slash = name.lastIndexOf('/');
        return slash >= 0 ? name.substring(slash + 1) : name;
    }

    private static void confirmPendingRestore(Context context, String requestJson) throws Exception {
        if (pendingRestorePreview == null || pendingRestoreJson.isEmpty()) {
            throw new IllegalStateException("The selected backup preview expired. Select the file again.");
        }
        JSONObject request = new JSONObject(requestJson);
        String token = request.optString("token", "");
        if (!pendingRestorePreview.optString("token", "").equals(token)) {
            throw new IllegalArgumentException("The backup preview changed. Select the file again.");
        }
        String raw = pendingRestoreJson;
        clearPendingRestore();
        importBackupJson(context, raw, "file-restore");
        com.lenerd46.spotifyplus.features.FeatureSheets.toast("Spotify Plus backup restored. Restart Spotify to apply.");
    }

    private static void cancelPendingRestore() {
        clearPendingRestore();
        recordResult(true, "cancel-preview", "Backup preview cancelled; no settings were changed.", null);
    }

    private static void clearPendingRestore() {
        pendingRestoreJson = "";
        pendingRestorePreview = null;
    }

    private static JSONObject buildDiagnosticPreview(Context context) throws Exception {
        lastDiagnosticReport = com.lenerd46.spotifyplus.StartupDiagnostics.buildBoundedReport(context);
        JSONObject preview = new JSONObject();
        preview.put("text", lastDiagnosticReport);
        preview.put("utf8Bytes", lastDiagnosticReport.getBytes(StandardCharsets.UTF_8).length);
        preview.put("maxUtf8Bytes", DiagnosticDigest.DEFAULT_MAX_UTF8_BYTES);
        preview.put("restorableBackup", false);
        return preview;
    }

    private static void shareDiagnostics(Activity activity) {
        if (lastDiagnosticReport == null || lastDiagnosticReport.isBlank()) {
            recordResult(false, "share-diagnostics", "Preview the diagnostic report before sharing it.", null);
            return;
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "Spotify Plus diagnostic report");
            send.putExtra(Intent.EXTRA_TEXT, lastDiagnosticReport);
            activity.startActivity(Intent.createChooser(send, "Share diagnostic report"));
            recordResult(true, "share-diagnostics", "Android share sheet opened. Choose a destination or cancel.", null);
        } catch (Throwable error) {
            Log.e(TAG, "Could not open the diagnostic share sheet", error);
            recordResult(false, "share-diagnostics", "Could not open share sheet: " + safeMsg(error), null);
        }
    }

    private static String unwrapJsonString(Object rawValue) throws Exception {
        if (rawValue == null || rawValue == JSONObject.NULL) return "";
        String s = String.valueOf(rawValue).trim();
        if (s.startsWith("\"")) {
            Object parsed = new JSONTokener(s).nextValue();
            if (parsed instanceof String str) return str;
        }
        return s;
    }

    private static Set<String> discoverExtensionIds(Context context) {
        Set<String> ids = new HashSet<>();
        File filesDir = context.getFilesDir();
        File[] roots = new File[] {
                new File(filesDir, "spotifyplus-installed-extensions"),
                new File(filesDir, "spotifyplus-local-extensions"),
                new File(filesDir, "nodejs/elevated"),
                new File(filesDir, "nodejs/scriptss")
        };
        for (File root : roots) {
            if (!root.isDirectory()) continue;
            File[] dirs = root.listFiles();
            if (dirs == null) continue;
            for (File dir : dirs) {
                File manifest = new File(dir, "manifest.json");
                if (!manifest.isFile()) continue;
                try {
                    String content = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
                    String id = new JSONObject(content).optString("id", "").trim();
                    if (!id.isEmpty()) ids.add(id);
                } catch (Exception ignored) {}
            }
        }
        return ids;
    }

    private static List<String> discoverBackupPrefNames(Context context, Set<String> extraIds) {
        Set<String> names = new LinkedHashSet<>();
        names.add(SUITE_SHARED_PREFS);
        names.add("spotifyplus_elevated");
        names.add("SpotifyPlus");
        names.add("SpotifyPlusGlass");
        names.add("SpotifyPlusLayout");
        names.add("SpotifyPlusAPI2");
        File sharedPrefsDir = new File(context.getApplicationInfo().dataDir, "shared_prefs");
        File[] xmlFiles = sharedPrefsDir.listFiles();
        if (xmlFiles != null) {
            for (File file : xmlFiles) {
                String fname = file.getName();
                if (!fname.endsWith(".xml")) continue;
                String prefName = fname.substring(0, fname.length() - 4);
                if (isAllowedBackupPrefName(prefName, extraIds)) {
                    names.add(prefName);
                }
            }
        }
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        return sorted;
    }

    private static JSONObject buildStatsJson(Context context) {
        Set<String> extraIds = discoverExtensionIds(context);
        List<String> prefNames = discoverBackupPrefNames(context, extraIds);
        int nonEmptyStores = 0;
        int totalKeys = 0;
        for (String name : prefNames) {
            Map<String, ?> entries = context.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
            if (entries != null && !entries.isEmpty()) {
                nonEmptyStores++;
                totalKeys += entries.size();
            }
        }
        File themeFile = new File(context.getFilesDir(), "spotifyplus-theme.json");
        JSONObject extensionManagement = readExtensionManagementState(context);
        JSONObject out = new JSONObject();
        try {
            out.put("ok", true);
            out.put("format", BACKUP_FORMAT);
            out.put("prefStores", nonEmptyStores);
            out.put("totalKeys", totalKeys);
            out.put("hasTheme", themeFile.isFile());
            out.put("managedExtensions", extensionManagement.length());
            out.put("timestamp", System.currentTimeMillis());
        } catch (Exception ignored) {}
        return out;
    }

    private static JSONObject buildBackupObject(Context context) throws Exception {
        Set<String> extraIds = discoverExtensionIds(context);
        List<String> prefNames = discoverBackupPrefNames(context, extraIds);
        JSONObject sharedPrefs = new JSONObject();
        for (String name : prefNames) {
            Map<String, ?> all = context.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
            if (all == null || all.isEmpty()) continue;
            JSONObject entries = new JSONObject();
            List<String> keys = new ArrayList<>(all.keySet());
            Collections.sort(keys);
            for (String key : keys) {
                if (!localProviderKey(name, key)) entries.put(key, serializePrefValue(all.get(key)));
            }
            sharedPrefs.put(name, entries);
        }

        JSONObject root = new JSONObject();
        root.put("format", BACKUP_FORMAT);
        root.put("exportedAt", System.currentTimeMillis());
        root.put("spotifyVersion", com.lenerd.spotifyplus.module.Utils.spotifyVersion);
        root.put("moduleVersion", com.lenerd46.spotifyplus.BuildConfig.VERSION_NAME);
        File themeFile = new File(context.getFilesDir(), "spotifyplus-theme.json");
        if (themeFile.isFile()) {
            try {
                String raw = new String(Files.readAllBytes(themeFile.toPath()), StandardCharsets.UTF_8);
                root.put("theme", new JSONObject(raw));
            } catch (Exception e) {
                Log.w(TAG, "Skipping unreadable theme file during export", e);
            }
        }
        root.put("sharedPrefs", sharedPrefs);
        root.put("extensionManagement", readExtensionManagementState(context));
        return root;
    }

    private static void saveBackupToDownloads(Context context) throws Exception {
        JSONObject backup = buildBackupObject(context);
        byte[] bytes = encodeBackupFile(backup.toString(2));
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String fileName = "spotifyplus-backup-" + stamp + ".json";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SpotifyPlus");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("Could not create file in Downloads/SpotifyPlus.");
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("Could not open Downloads output stream.");
                out.write(bytes);
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SpotifyPlus");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("Cannot create Downloads/SpotifyPlus folder.");
            File target = new File(dir, fileName);
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(bytes);
                out.flush();
            }
        }
        recordResult(true, "save-downloads", "Saved Downloads/SpotifyPlus/" + fileName, fileName);
    }

    private static void importBackupJson(Context context, String rawJson, String action) throws Exception {
        if (rawJson == null || rawJson.isBlank()) throw new IllegalArgumentException("Backup JSON is empty.");
        Object parsed = new JSONTokener(rawJson).nextValue();
        if (!(parsed instanceof JSONObject obj)) {
            throw new IllegalArgumentException("Backup JSON must be an object.");
        }
        Set<String> extraIds = discoverExtensionIds(context);
        validateBackupObject(obj, extraIds);

        JSONObject sharedPrefs = obj.getJSONObject("sharedPrefs");
        if (sharedPrefs.has("SpotifyPlusLayout") && !com.lenerd46.spotifyplus.features.LayoutPreferences.editable(context))
            throw new IllegalStateException("Layout has a newer schema");
        int restoredStores = 0;
        int restoredKeys = 0;
        Iterator<String> prefNames = sharedPrefs.keys();
        while (prefNames.hasNext()) {
            String prefName = prefNames.next();
            JSONObject entries = sharedPrefs.getJSONObject(prefName);
            if ("SpotifyPlusGlass".equals(prefName)) {
                Map<String,Object> profile=new LinkedHashMap<>();
                Iterator<String> keys=entries.keys();
                while (keys.hasNext()) {
                    String key=keys.next();
                    profile.put(key,decodePrefEntry(entries.get(key)));
                }
                if (!com.lenerd46.spotifyplus.features.AppearanceController.restoreProfile(context,profile))
                    throw new IllegalStateException("Failed writing preferences for " + prefName);
                restoredKeys+=profile.size();
            } else if ("SpotifyPlusLayout".equals(prefName)) {
                var profile = decodeLayoutBackup(entries);
                if (profile != null) {
                    if (!com.lenerd46.spotifyplus.features.LayoutPreferences.save(context,profile))
                        throw new IllegalStateException("Layout has a newer schema or could not be saved");
                    restoredKeys += 3;
                }
            } else {
                SharedPreferences.Editor editor = context.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit();
                Iterator<String> keys = entries.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if (localProviderKey(prefName, k)) continue;
                    applyPrefEntry(editor, k, entries.get(k));
                    restoredKeys++;
                }
                if (!editor.commit()) throw new IllegalStateException("Failed writing preferences for " + prefName);
            }
            restoredStores++;
        }

        boolean themeRestored = false;
        JSONObject theme = obj.optJSONObject("theme");
        if (theme != null) {
            File themeFile = new File(context.getFilesDir(), "spotifyplus-theme.json");
            File tempFile = new File(context.getFilesDir(), "spotifyplus-theme.json.tmp");
            byte[] themeBytes = theme.toString(2).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(tempFile)) {
                out.write(themeBytes);
                out.flush();
            }
            if (themeFile.exists() && !themeFile.delete()) {
                throw new IllegalStateException("Could not replace existing theme configuration.");
            }
            if (!tempFile.renameTo(themeFile)) {
                throw new IllegalStateException("Could not finalize restored theme configuration.");
            }
            themeRestored = true;
        }

        boolean extensionManagementRestored = false;
        if (obj.has("extensionManagement")) {
            restoreExtensionManagementState(context, obj.getJSONObject("extensionManagement"));
            extensionManagementRestored = true;
        }

        String msg = "Restored " + restoredStores + " stores (" + restoredKeys + " keys)"
                + (themeRestored ? " and theme settings" : "")
                + (extensionManagementRestored ? " and extension enable/quarantine settings" : "") + ". Restart Spotify to apply.";
        recordResult(true, action, msg, null);
    }

    private static void launchFilePicker(Activity activity) {
        clearPendingRestore();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/json", "text/plain" });
        activity.startActivityForResult(intent, REQUEST_BACKUP_RESTORE_FILE);
        recordResult(true, "pick-file-launched", "Opened Android file picker for backup JSON.", null);
    }

    private static void checkBackupSize(int bytes) {
        if (bytes > MAX_BACKUP_BYTES) {
            throw new IllegalArgumentException("Backup exceeds the " + MAX_BACKUP_MIB + " MiB file limit.");
        }
    }

    static byte[] encodeBackupFile(String json) {
        // Check before creating a Downloads entry so every saved file fits the restore limit.
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        checkBackupSize(bytes.length);
        return bytes;
    }

    static String readBackupFile(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            checkBackupSize(total);
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String safeMsg(Throwable error) {
        String msg = error == null ? "" : error.getMessage();
        return msg == null || msg.isBlank() ? (error == null ? "Unknown error" : error.getClass().getSimpleName()) : msg;
    }

    private static String recordResult(boolean ok, String action, String message, String fileName) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("sequence", ++resultSequence);
            obj.put("ok", ok);
            obj.put("action", action);
            obj.put("message", message);
            if (fileName != null) obj.put("fileName", fileName);
            lastResultJson = obj.toString();
        } catch (Exception ignored) {}
        return lastResultJson;
    }
}
