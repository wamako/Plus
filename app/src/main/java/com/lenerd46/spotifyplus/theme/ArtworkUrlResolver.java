package com.lenerd46.spotifyplus.theme;

import java.util.Map;

/**
 * Resolves artwork URLs and fallback extracted colors from Spotify player metadata
 * for both music tracks ({@code spotify:track:}) and podcast episodes ({@code spotify:episode:}).
 */
public final class ArtworkUrlResolver {
    private static final String SPOTIFY_IMAGE_PREFIX = "spotify:image:";
    private static final String CDN_IMAGE_PREFIX = "https://i.scdn.co/image/";

    private static final String[] ARTWORK_KEYS = {
            "image_large_url",
            "image_xlarge_url",
            "image_url",
            "image_small_url",
            "show_image_large_url",
            "show_image_xlarge_url",
            "show_image_url",
            "show_image_small_url",
            "context_image_url",
            "album_image_url",
            "artwork_url"
    };

    private static final String[] COLOR_KEYS = {
            "extracted_color",
            "extracted_color_raw",
            "extracted_color_dark",
            "color"
    };

    public record ResolvedArtwork(String url, Integer fallbackColor) {}

    private ArtworkUrlResolver() {}

    public static ResolvedArtwork resolve(Map<?, ?> metadata) {
        if (metadata == null || metadata.isEmpty()) return null;
        String url = null;
        for (String key : ARTWORK_KEYS) {
            Object raw = metadata.get(key);
            if (!(raw instanceof String value) || value.isBlank()) continue;
            String normalized = normalizeUrl(value);
            if (normalized != null) {
                url = normalized;
                break;
            }
        }
        Integer fallback = resolveFallbackColor(metadata);
        if (url == null && fallback == null) return null;
        return new ResolvedArtwork(url, fallback);
    }

    public static String normalizeUrl(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith(SPOTIFY_IMAGE_PREFIX)) {
            String id = trimmed.substring(SPOTIFY_IMAGE_PREFIX.length()).trim();
            if (id.isEmpty() || id.contains("/") || id.contains(" ")) return null;
            return CDN_IMAGE_PREFIX + id;
        }
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            return trimmed;
        }
        // Podcast/show metadata occasionally carries a bare Spotify CDN hex image ID.
        if (trimmed.matches("[a-fA-F0-9]{24,64}")) {
            return CDN_IMAGE_PREFIX + trimmed;
        }
        return null;
    }

    public static Integer resolveFallbackColor(Map<?, ?> metadata) {
        if (metadata == null) return null;
        for (String key : COLOR_KEYS) {
            Object raw = metadata.get(key);
            if (!(raw instanceof String text) || text.isBlank()) continue;
            Integer parsed = parseHexColor(text);
            if (parsed != null) return parsed;
        }
        return null;
    }

    public static Integer parseHexColor(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.startsWith("#")) trimmed = trimmed.substring(1);
        if (trimmed.matches("[0-9a-fA-F]{6}")) {
            return 0xFF000000 | Integer.parseInt(trimmed, 16);
        }
        if (trimmed.matches("[0-9a-fA-F]{8}")) {
            return (int) Long.parseLong(trimmed, 16);
        }
        return null;
    }
}
