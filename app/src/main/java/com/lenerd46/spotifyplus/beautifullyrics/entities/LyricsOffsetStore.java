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

    /**
     * Parses a pasted timing correction for {@code expectedTrackUri}. Accepts either plain signed
     * milliseconds (e.g. {@code "+150"}, {@code "-200ms"}, {@code "+150 ms"}) or a tagged correction
     * ({@code "<uri-or-url> <ms>"}). Returns {@code null} for mismatched tracks, out-of-range
     * values outside {@code [-10000, 10000]}, or malformed inputs.
     */
    public static Integer parseCorrectionInput(String rawInput, String expectedTrackUri) {
        if (rawInput == null || expectedTrackUri == null) return null;
        String expected = normalizeTrackKey(expectedTrackUri);
        String trimmed = rawInput.trim();
        if (expected == null || trimmed.isEmpty()) return null;
        String[] parts = trimmed.split("\\s+");
        if (parts.length >= 2 && "ms".equalsIgnoreCase(parts[parts.length - 1])
                && parts[parts.length - 2].toLowerCase(java.util.Locale.ROOT).endsWith("ms")) return null;
        if (parts.length == 1) {
            return parseSignedMs(parts[0]);
        }
        if (parts.length == 2) {
            if ("ms".equalsIgnoreCase(parts[1])) {
                return parseSignedMs(parts[0]);
            }
            String candidate = normalizeTrackKey(parts[0]);
            if (!expected.equals(candidate)) return null;
            return parseSignedMs(parts[1]);
        }
        if (parts.length == 3 && "ms".equalsIgnoreCase(parts[2])) {
            String candidate = normalizeTrackKey(parts[0]);
            if (!expected.equals(candidate)) return null;
            return parseSignedMs(parts[1]);
        }
        return null;
    }

    private static Integer parseSignedMs(String token) {
        if (token == null || token.isEmpty()) return null;
        String value = token;
        if (value.length() > 2 && value.regionMatches(true, value.length() - 2, "ms", 0, 2)) {
            value = value.substring(0, value.length() - 2);
        }
        if (value.isEmpty()) return null;
        try {
            int parsed = Integer.parseInt(value);
            return parsed == clampOffsetMs(parsed) ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** Returns the chip contentDescription, appending the offset inline only on API < 30 where stateDescription is unavailable. */
    public static String chipContentDescription(String formattedOffset, int sdkInt) {
        String base = "Adjust lyrics timing offset";
        if (sdkInt >= 30 || formattedOffset == null || formattedOffset.isEmpty()) {
            return base;
        }
        return base + ", " + formattedOffset;
    }

    /** Returns the chip stateDescription for API >= 30, or {@code null} on API < 30. */
    public static String chipStateDescription(String formattedOffset, int sdkInt) {
        if (sdkInt < 30 || formattedOffset == null || formattedOffset.isEmpty()) {
            return null;
        }
        return formattedOffset;
    }

    /** Formats a concise polite live-region announcement after one or more coalesced timing nudges. */
    public static String formatNudgeAnnouncement(int trackOffsetMs, Integer sourceDeltaMs, int totalOffsetMs, boolean sourceOnly) {
        if (sourceDeltaMs == null) {
            return "Timing offset " + formatOffsetLabel(trackOffsetMs);
        }
        if (sourceOnly) {
            return "Source offset " + formatOffsetLabel(sourceDeltaMs) + ", total " + formatOffsetLabel(totalOffsetMs);
        }
        return "Track offset " + formatOffsetLabel(trackOffsetMs) + ", total " + formatOffsetLabel(totalOffsetMs);
    }

    /**
     * Checks the current-track guard BEFORE firing haptic feedback or mutating offsets so stale
     * dialogs never vibrate as if a timing adjustment succeeded.
     */
    public static boolean applyGuardedNudge(
            java.util.function.BooleanSupplier isCurrentTrack,
            Runnable onHaptic,
            Runnable onApply,
            Runnable onStale
    ) {
        if (isCurrentTrack == null || !isCurrentTrack.getAsBoolean()) {
            if (onStale != null) onStale.run();
            return false;
        }
        if (onHaptic != null) onHaptic.run();
        if (onApply != null) onApply.run();
        return true;
    }

    /**
     * Returns {@code 4} when all four nudge buttons fit on a single row without clipping {@code ±250ms},
     * or {@code 2} to wrap cleanly into two {@code 2×2} rows (e.g. at {@code 320dp} / {@code 200%} font scale).
     */
    public static int nudgeButtonColumns(int availableWidthPx, int widestLabelPx, int buttonHorizontalPaddingPx, int gapPx) {
        int perButton = Math.max(0, widestLabelPx) + Math.max(0, buttonHorizontalPaddingPx);
        int singleRowNeeded = 4 * perButton + 3 * Math.max(0, gapPx);
        if (availableWidthPx <= 0 || availableWidthPx >= singleRowNeeded) {
            return 4;
        }
        return 2;
    }

    /** Coalesces rapid sequential timing nudges so polite live regions announce only the settled offset. */
    public static final class NudgeAnnouncementCoalescer {
        private int generation;
        private String pendingMessage;

        public synchronized int enqueue(String message) {
            pendingMessage = message;
            return ++generation;
        }

        public synchronized String consumeIfCurrent(int expectedGeneration) {
            if (expectedGeneration != generation || pendingMessage == null) {
                return null;
            }
            String message = pendingMessage;
            pendingMessage = null;
            return message;
        }

        public synchronized void cancel() {
            generation++;
            pendingMessage = null;
        }
    }
}
