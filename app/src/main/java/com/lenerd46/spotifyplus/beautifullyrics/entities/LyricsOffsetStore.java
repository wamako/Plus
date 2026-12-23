package com.lenerd46.spotifyplus.beautifullyrics.entities;

import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Persists per-song lyrics sync timing offsets (in milliseconds) in "SpotifyPlus" preferences
 * so user nudges survive restarts and backup/restore cycles.
 */
public final class LyricsOffsetStore {
    public static final String PREF_PREFIX = "lyrics_offset_";
    public static final int MIN_OFFSET_MS = -10000;
    public static final int MAX_OFFSET_MS = 10000;
    public static final int COARSE_STEP_MS = 250;
    public static final int FINE_STEP_MS = 50;

    /** The provider responsible for the displayed timing, independent of credits or selection. */
    public enum Owner {
        ORIGINAL("original"), LRCLIB("lrclib"), LYRICS_PLUS("lyricsplus"), LOCAL("local"), IMPORTED("imported"), EXTERNAL("external");

        public final String key;
        Owner(String key) { this.key = key; }
    }

    private static final java.util.Map<String, String> externalVersions = new java.util.LinkedHashMap<>();

    public static synchronized void bindExternal(String id, String scope, String version) {
        externalVersions.put(id, scope + "_" + version);
        if (externalVersions.size() > 100) externalVersions.remove(externalVersions.keySet().iterator().next());
    }

    private static synchronized String deltaKey(SharedPreferences prefs, String uri, Owner owner) {
        String track = normalizeTrackKey(uri);
        String prefix = "spotify:track:";
        if (owner == null || track == null || !track.startsWith(prefix) || track.length() != prefix.length() + 22) return null;
        for (int i = prefix.length(); i < track.length(); i++) {
            char c = track.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9')) return null;
        }
        if (owner == Owner.EXTERNAL && prefs != null) {
            String id = track.substring(prefix.length());
            String scope = com.lenerd46.spotifyplus.hooks.ExternalLyricsProvider.scope(prefs);
            String binding = externalVersions.getOrDefault(id, "");
            if (!binding.startsWith(scope + "_")) binding = scope;
            return "lyrics_external_delta_" + binding + "_" + id;
        }
        return "lyrics_source_delta_v1_" + owner.key + "_" + track.substring(prefix.length());
    }

    public static int sourceDelta(SharedPreferences prefs, String uri, Owner owner) {
        String key = deltaKey(prefs, uri, owner);
        if (prefs == null || key == null) return 0;
        try { return clampOffsetMs(prefs.getInt(key, 0)); }
        catch (ClassCastException invalidBackup) { return 0; }
    }

    public static void setSourceDelta(SharedPreferences prefs, String uri, Owner owner, int ms) {
        String key = deltaKey(prefs, uri, owner);
        if (prefs == null || key == null) return;
        if (ms == 0) prefs.edit().remove(key).apply();
        else prefs.edit().putInt(key, clampOffsetMs(ms)).apply();
    }

    public static int effectiveMs(SharedPreferences prefs, String uri, Owner owner) {
        long sum = (long) getOffsetMs(prefs, uri) + sourceDelta(prefs, uri, owner);
        return (int) Math.max(MIN_OFFSET_MS, Math.min(MAX_OFFSET_MS, sum));
    }

    private LyricsOffsetStore() {
    }

    public static String normalizeTrackKey(String rawUriOrUrl) {
        if (rawUriOrUrl == null) return null;
        String trimmed = rawUriOrUrl.trim();
        if (trimmed.isEmpty()) return null;

        int queryIdx = trimmed.indexOf('?');
        if (queryIdx >= 0) trimmed = trimmed.substring(0, queryIdx);
        int hashIdx = trimmed.indexOf('#');
        if (hashIdx >= 0) trimmed = trimmed.substring(0, hashIdx);

        if (trimmed.startsWith("https://open.spotify.com/") || trimmed.startsWith("http://open.spotify.com/")) {
            String path = trimmed.replaceFirst("^https?://open\\.spotify\\.com/", "");
            String[] parts = path.split("/");
            int offset = (parts.length > 0 && parts[0].startsWith("intl-")) ? 1 : 0;
            if (parts.length - offset >= 2) {
                String type = parts[offset].trim();
                String id = parts[offset + 1].trim();
                if (!type.isEmpty() && !id.isEmpty()) {
                    return "spotify:" + type + ":" + id;
                }
            }
        }
        return trimmed;
    }

    public static int clampOffsetMs(int offsetMs) {
        return Math.max(MIN_OFFSET_MS, Math.min(MAX_OFFSET_MS, offsetMs));
    }

    public static String formatOffsetLabel(int offsetMs) {
        int clamped = clampOffsetMs(offsetMs);
        if (clamped == 0) return "0ms";
        return String.format(Locale.US, "%+dms", clamped);
    }

    public static String prefKeyForTrack(String trackUri) {
        String normalized = normalizeTrackKey(trackUri);
        return normalized == null ? null : PREF_PREFIX + normalized;
    }

    public static int getOffsetMs(SharedPreferences prefs, String trackUri) {
        if (prefs == null) return 0;
        String key = prefKeyForTrack(trackUri);
        if (key == null) return 0;
        return clampOffsetMs(prefs.getInt(key, 0));
    }

    public static int setOffsetMs(SharedPreferences prefs, String trackUri, int offsetMs) {
        int clamped = clampOffsetMs(offsetMs);
        if (prefs == null) return clamped;
        String key = prefKeyForTrack(trackUri);
        if (key == null) return clamped;
        SharedPreferences.Editor editor = prefs.edit();
        if (clamped == 0) {
            editor.remove(key);
        } else {
            editor.putInt(key, clamped);
        }
        editor.apply();
        return clamped;
    }

    public static int nudgeOffsetMs(SharedPreferences prefs, String trackUri, int deltaMs) {
        int current = getOffsetMs(prefs, trackUri);
        return setOffsetMs(prefs, trackUri, current + deltaMs);
    }
}
