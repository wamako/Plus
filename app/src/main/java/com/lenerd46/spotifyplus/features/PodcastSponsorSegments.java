package com.lenerd46.spotifyplus.features;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure protocol, validation, cache, and skip/undo state engine for experimental
 * podcast SponsorBlock support. Kept free of Android UI dependencies for JVM testing.
 */
public final class PodcastSponsorSegments {
    public static final String DEFAULT_SKIP_SEGMENTS_ENDPOINT = "https://sponsor.ajay.app/api/skipSegments";
    public static final long DURATION_TOLERANCE_MS = 3_000L;
    public static final long MIN_SEGMENT_DURATION_MS = 1_000L;
    public static final long MERGE_GAP_MS = 1_000L;
    public static final long SEEK_COOLDOWN_MS = 1_500L;
    public static final long FAILURE_COOLDOWN_MS = 60_000L;
    public static final long SUCCESS_TTL_MS = 30L * 60_000L;
    public static final long SUPPRESSION_PRE_WINDOW_MS = 1_500L;
    public static final long UNDO_ENTRY_GRACE_MS = 5_000L;
    public static final long END_TAIL_GUARD_MS = 250L;

    public static final List<String> ALL_CATEGORIES = Collections.unmodifiableList(Arrays.asList(
            "sponsor", "selfpromo", "interaction", "intro", "outro", "preview", "filler"
    ));
    public static final Set<String> DEFAULT_CATEGORIES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("sponsor", "selfpromo"))
    );

    private static final Pattern EPISODE_URI_PATTERN = Pattern.compile("^spotify:episode:([0-9A-Za-z]{22})$");
    private static final Pattern EPISODE_URL_PATTERN = Pattern.compile(
            "^https?://open\\.spotify\\.com/(?:intl-[A-Za-z0-9-]+/)?episode/([0-9A-Za-z]{22})(?:[/?#].*)?$"
    );
    private static final Pattern BASE62_ID_PATTERN = Pattern.compile("^[0-9A-Za-z]{22}$");

    private PodcastSponsorSegments() {}

    public static String extractEpisodeId(String uriOrUrl) {
        if (uriOrUrl == null) return null;
        String trimmed = uriOrUrl.trim();
        if (trimmed.isEmpty()) return null;
        Matcher uriMatcher = EPISODE_URI_PATTERN.matcher(trimmed);
        if (uriMatcher.matches()) {
            return uriMatcher.group(1);
        }
        Matcher urlMatcher = EPISODE_URL_PATTERN.matcher(trimmed);
        if (urlMatcher.matches()) {
            return urlMatcher.group(1);
        }
        return null;
    }

    public static String hashPrefix(String episodeId) {
        if (episodeId == null || !BASE62_ID_PATTERN.matcher(episodeId).matches()) {
            throw new IllegalArgumentException("Expected a 22-character base62 Spotify episode ID");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(episodeId.getBytes(StandardCharsets.UTF_8));
            return String.format(Locale.ROOT, "%02x%02x", bytes[0] & 0xff, bytes[1] & 0xff);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 digest unavailable", e);
        }
    }

    public static Set<String> normalizeCategories(Set<String> categories) {
        if (categories == null || categories.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String cat : categories) {
            if (cat == null) continue;
            String clean = cat.trim().toLowerCase(Locale.ROOT);
            if (ALL_CATEGORIES.contains(clean)) {
                normalized.add(clean);
            }
        }
        return normalized;
    }

    public static String buildLookupUrl(String baseUrl, String episodeId, Set<String> categories) {
        String prefix = hashPrefix(episodeId);
        String base = (baseUrl == null || baseUrl.trim().isEmpty())
                ? DEFAULT_SKIP_SEGMENTS_ENDPOINT
                : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        Set<String> allowed = normalizeCategories(categories);
        if (allowed.isEmpty()) {
            allowed = DEFAULT_CATEGORIES;
        }
        JsonArray catArray = new JsonArray();
        for (String cat : allowed) {
            catArray.add(cat);
        }
        String encodedCategories = URLEncoder.encode(catArray.toString(), StandardCharsets.UTF_8);
        return base + "/" + prefix + "?service=Spotify&categories=" + encodedCategories;
    }

    public static List<Segment> parseSegments(String jsonBody, String expectedEpisodeId) {
        if (jsonBody == null || expectedEpisodeId == null || !BASE62_ID_PATTERN.matcher(expectedEpisodeId).matches()) {
            return Collections.emptyList();
        }
        String trimmed = jsonBody.trim();
        if (trimmed.isEmpty()) {
            return Collections.emptyList();
        }
        final JsonElement root;
        try {
            root = JsonParser.parseString(trimmed);
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
        if (root == null || !root.isJsonArray()) {
            return Collections.emptyList();
        }
        List<Segment> out = new ArrayList<>();
        JsonArray entries = root.getAsJsonArray();
        for (JsonElement element : entries) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject obj = element.getAsJsonObject();

            String videoId = optString(obj, "videoID");
            if (!expectedEpisodeId.equals(videoId)) {
                continue;
            }
            String service = optString(obj, "service");
            if (service != null && !service.isEmpty() && !"spotify".equalsIgnoreCase(service)) {
                continue;
            }
            JsonElement segmentsEl = obj.get("segments");
            if (segmentsEl == null || !segmentsEl.isJsonArray()) {
                continue;
            }
            for (JsonElement segEl : segmentsEl.getAsJsonArray()) {
                Segment parsed = parseSingleSegment(segEl);
                if (parsed != null) {
                    out.add(parsed);
                }
            }
        }
        return out;
    }

    private static Segment parseSingleSegment(JsonElement segEl) {
        if (segEl == null || !segEl.isJsonObject()) return null;
        JsonObject segObj = segEl.getAsJsonObject();

        String actionType = optString(segObj, "actionType");
        if (actionType != null && !actionType.isEmpty() && !"skip".equalsIgnoreCase(actionType)) {
            return null;
        }
        int locked = optInt(segObj, "locked", 0);
        int votes = optInt(segObj, "votes", 0);
        if (locked <= 0 && votes <= -2) {
            return null;
        }
        String category = optString(segObj, "category");
        if (category == null || category.isEmpty()) {
            return null;
        }
        category = category.toLowerCase(Locale.ROOT);

        JsonElement boundsEl = segObj.get("segment");
        if (boundsEl == null || !boundsEl.isJsonArray()) return null;
        JsonArray bounds = boundsEl.getAsJsonArray();
        if (bounds.size() != 2) return null;

        Double startSec = optFiniteDouble(bounds.get(0));
        Double endSec = optFiniteDouble(bounds.get(1));
        if (startSec == null || endSec == null || startSec < 0.0 || endSec <= startSec) {
            return null;
        }
        long startMs = Math.round(startSec * 1000.0);
        long endMs = Math.round(endSec * 1000.0);
        if (endMs <= startMs) return null;

        long videoDurationMs = 0L;
        Double durSec = optFiniteDouble(segObj.get("videoDuration"));
        if (durSec != null && durSec > 0.0) {
            videoDurationMs = Math.round(durSec * 1000.0);
        }
        String uuid = optString(segObj, "UUID");
        if (uuid == null || uuid.isEmpty()) {
            uuid = category + ":" + startMs + "-" + endMs;
        }
        return new Segment(uuid, category, startMs, endMs, videoDurationMs);
    }

    public static List<Segment> usableSegments(List<Segment> segments, long episodeDurationMs, Set<String> categories) {
        if (segments == null || segments.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> allowed = normalizeCategories(categories);
        if (allowed.isEmpty()) {
            return Collections.emptyList();
        }
        List<Segment> filtered = new ArrayList<>();
        for (Segment seg : segments) {
            if (seg == null) continue;
            String cat = seg.category == null ? "" : seg.category.trim().toLowerCase(Locale.ROOT);
            if (!allowed.contains(cat)) continue;

            if (episodeDurationMs > 0L && seg.videoDurationMs > 0L
                    && Math.abs(seg.videoDurationMs - episodeDurationMs) > DURATION_TOLERANCE_MS) {
                continue;
            }
            long startMs = Math.max(0L, seg.startMs);
            long endMs = seg.endMs;
            if (episodeDurationMs > 0L) {
                if (startMs >= episodeDurationMs) continue;
                endMs = Math.min(endMs, episodeDurationMs);
            }
            if (endMs - startMs < MIN_SEGMENT_DURATION_MS) {
                continue;
            }
            filtered.add(new Segment(seg.uuid, cat, startMs, endMs, seg.videoDurationMs));
        }
        if (filtered.isEmpty()) {
            return Collections.emptyList();
        }
        filtered.sort(Comparator.comparingLong((Segment s) -> s.startMs)
                .thenComparing(Comparator.comparingLong((Segment s) -> s.endMs).reversed()));

        List<Segment> merged = new ArrayList<>();
        Segment current = filtered.get(0);
        for (int i = 1; i < filtered.size(); i++) {
            Segment next = filtered.get(i);
            if (next.startMs <= current.endMs + MERGE_GAP_MS) {
                long mergedEnd = Math.max(current.endMs, next.endMs);
                String mergedCat = current.category.equals(next.category)
                        ? current.category
                        : (current.category.contains(next.category) ? current.category : current.category + "+" + next.category);
                String mergedUuid = current.uuid + "+" + next.uuid;
                current = new Segment(mergedUuid, mergedCat, current.startMs, mergedEnd,
                        current.videoDurationMs > 0 ? current.videoDurationMs : next.videoDurationMs);
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return Collections.unmodifiableList(merged);
    }

    public static Optional<SkipDecision> nextSkip(long positionMs, List<Segment> usableSegments, Set<String> suppressedKeys) {
        if (positionMs < 0L || usableSegments == null || usableSegments.isEmpty()) {
            return Optional.empty();
        }
        Set<String> suppressed = suppressedKeys == null ? Collections.emptySet() : suppressedKeys;
        for (Segment seg : usableSegments) {
            if (seg == null) continue;
            if (suppressed.contains(seg.key())) continue;
            if (positionMs >= seg.startMs && positionMs < seg.endMs - END_TAIL_GUARD_MS) {
                return Optional.of(new SkipDecision(seg, positionMs, seg.endMs));
            }
        }
        return Optional.empty();
    }

    public static String formatTimestamp(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long hours = totalSec / 3600L;
        long minutes = (totalSec % 3600L) / 60L;
        long seconds = totalSec % 60L;
        if (hours > 0L) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }

    public static long interpolatePositionMs(
            long positionMs,
            long timestampMs,
            long nowMs,
            double playbackSpeed,
            long durationMs,
            boolean activePlayback
    ) {
        long base = Math.max(0L, positionMs);
        if (!activePlayback || timestampMs <= 0L) {
            return durationMs > 0L ? Math.min(durationMs, base) : base;
        }
        double rate = (Double.isFinite(playbackSpeed) && playbackSpeed > 0.0) ? playbackSpeed : 1.0;
        long elapsedMs = Math.max(0L, nowMs - timestampMs);
        long scaledDelta = Math.round(elapsedMs * rate);
        long interpolated = base + Math.max(0L, scaledDelta);
        return durationMs > 0L ? Math.min(durationMs, interpolated) : interpolated;
    }

    public static final class TimestampGuard {
        private long lastAcceptedTimestampMs = 0L;

        public synchronized void reset() {
            lastAcceptedTimestampMs = 0L;
        }

        public synchronized boolean accept(long timestampMs, boolean hasEpisode) {
            if (timestampMs > 0L && timestampMs < lastAcceptedTimestampMs) {
                return false;
            }
            if (timestampMs <= 0L && !hasEpisode && lastAcceptedTimestampMs > 0L) {
                return false;
            }
            if (timestampMs > lastAcceptedTimestampMs) {
                lastAcceptedTimestampMs = timestampMs;
            }
            return true;
        }
    }

    private static String optString(JsonObject obj, String member) {
        JsonElement el = obj.get(member);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        try {
            return el.getAsString().trim();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static int optInt(JsonObject obj, String member, int fallback) {
        JsonElement el = obj.get(member);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return fallback;
        try {
            return el.getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static Double optFiniteDouble(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        try {
            double v = el.getAsDouble();
            return Double.isFinite(v) ? v : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static final class Segment {
        public final String uuid;
        public final String category;
        public final long startMs;
        public final long endMs;
        public final long videoDurationMs;

        public Segment(String uuid, String category, long startMs, long endMs, long videoDurationMs) {
            this.uuid = uuid == null ? "" : uuid;
            this.category = category == null ? "sponsor" : category;
            this.startMs = startMs;
            this.endMs = endMs;
            this.videoDurationMs = videoDurationMs;
        }

        public long durationMs() {
            return Math.max(0L, endMs - startMs);
        }

        public String key() {
            return startMs + ":" + endMs + ":" + category;
        }

        public String summary() {
            return "[" + category + "] " + formatTimestamp(startMs) + " – " + formatTimestamp(endMs);
        }
    }

    public static final class SkipDecision {
        public final Segment segment;
        public final long fromPositionMs;
        public final long targetPositionMs;

        public SkipDecision(Segment segment, long fromPositionMs, long targetPositionMs) {
            this.segment = Objects.requireNonNull(segment, "segment");
            this.fromPositionMs = fromPositionMs;
            this.targetPositionMs = targetPositionMs;
        }
    }

    public static final class AppliedSkip {
        public final String episodeId;
        public final Segment segment;
        public final long fromPositionMs;
        public final long targetPositionMs;
        public final long appliedAtMs;

        public AppliedSkip(String episodeId, Segment segment, long fromPositionMs, long targetPositionMs, long appliedAtMs) {
            this.episodeId = episodeId;
            this.segment = segment;
            this.fromPositionMs = fromPositionMs;
            this.targetPositionMs = targetPositionMs;
            this.appliedAtMs = appliedAtMs;
        }
    }

    public static final class EpisodeTracker {
        private static final class SuppressedState {
            final Segment segment;
            final long suppressedAtMs;
            boolean awaitingEntry;

            SuppressedState(Segment segment, long suppressedAtMs, boolean awaitingEntry) {
                this.segment = segment;
                this.suppressedAtMs = suppressedAtMs;
                this.awaitingEntry = awaitingEntry;
            }
        }

        private String currentEpisodeId;
        private AppliedSkip lastAppliedSkip;
        private long lastSeekAtMs = -1L;
        private final Map<String, SuppressedState> suppressed = new LinkedHashMap<>();

        public synchronized void reset() {
            currentEpisodeId = null;
            lastAppliedSkip = null;
            lastSeekAtMs = -1L;
            suppressed.clear();
        }

        public synchronized String currentEpisodeId() {
            return currentEpisodeId;
        }

        public synchronized AppliedSkip lastAppliedSkip() {
            return lastAppliedSkip;
        }

        public synchronized Set<String> suppressedKeys() {
            return Collections.unmodifiableSet(new LinkedHashSet<>(suppressed.keySet()));
        }

        public synchronized void onPosition(String episodeId, long positionMs) {
            onPosition(episodeId, positionMs, System.currentTimeMillis());
        }

        public synchronized void onPosition(String episodeId, long positionMs, long nowMs) {
            if (!Objects.equals(currentEpisodeId, episodeId)) {
                currentEpisodeId = episodeId;
                lastAppliedSkip = null;
                lastSeekAtMs = -1L;
                suppressed.clear();
                return;
            }
            if (episodeId == null || suppressed.isEmpty()) {
                return;
            }
            List<String> toRemove = new ArrayList<>();
            for (Map.Entry<String, SuppressedState> entry : suppressed.entrySet()) {
                SuppressedState st = entry.getValue();
                long zoneStart = Math.max(0L, st.segment.startMs - SUPPRESSION_PRE_WINDOW_MS);
                long zoneEnd = st.segment.endMs;
                boolean insideZone = positionMs >= zoneStart && positionMs < zoneEnd;
                if (insideZone) {
                    st.awaitingEntry = false;
                } else if (!st.awaitingEntry || (nowMs - st.suppressedAtMs) >= UNDO_ENTRY_GRACE_MS) {
                    toRemove.add(entry.getKey());
                }
            }
            for (String key : toRemove) {
                suppressed.remove(key);
            }
        }

        public synchronized void recordAppliedSkip(String episodeId, SkipDecision decision, long nowMs) {
            if (episodeId == null || decision == null) return;
            if (!Objects.equals(currentEpisodeId, episodeId)) {
                currentEpisodeId = episodeId;
                suppressed.clear();
            }
            lastAppliedSkip = new AppliedSkip(episodeId, decision.segment, decision.fromPositionMs, decision.targetPositionMs, nowMs);
            lastSeekAtMs = nowMs;
        }

        public synchronized Optional<AppliedSkip> undoSkip(long nowMs) {
            if (lastAppliedSkip == null) {
                return Optional.empty();
            }
            if (currentEpisodeId != null && !currentEpisodeId.equals(lastAppliedSkip.episodeId)) {
                lastAppliedSkip = null;
                return Optional.empty();
            }
            AppliedSkip undone = lastAppliedSkip;
            lastAppliedSkip = null;
            lastSeekAtMs = nowMs;
            long zoneStart = Math.max(0L, undone.segment.startMs - SUPPRESSION_PRE_WINDOW_MS);
            boolean targetInsideZone = undone.fromPositionMs >= zoneStart && undone.fromPositionMs < undone.segment.endMs;
            suppressed.put(undone.segment.key(), new SuppressedState(undone.segment, nowMs, targetInsideZone));
            return Optional.of(undone);
        }

        public synchronized Optional<SkipDecision> evaluateAutoSkip(
                String episodeId,
                long positionMs,
                List<Segment> usableSegments,
                boolean hostSeekVerified,
                boolean autoSkipOptIn,
                boolean isPlaying,
                boolean isPaused,
                boolean isBuffering,
                boolean isAd,
                long nowMs
        ) {
            if (!hostSeekVerified || !autoSkipOptIn || !isPlaying || isPaused || isBuffering || isAd || episodeId == null) {
                return Optional.empty();
            }
            onPosition(episodeId, positionMs, nowMs);
            if (lastSeekAtMs >= 0L && (nowMs - lastSeekAtMs) < SEEK_COOLDOWN_MS) {
                return Optional.empty();
            }
            return nextSkip(positionMs, usableSegments, suppressedKeys());
        }
    }

    public static final class SegmentCache {
        private static final class CacheEntry {
            final List<Segment> segments;
            final boolean transientFailure;
            final int statusCode;
            final long storedAtMs;
            final long expiresAtMs;
            final long retryAfterMs;

            CacheEntry(List<Segment> segments, boolean transientFailure, int statusCode, long storedAtMs, long expiresAtMs, long retryAfterMs) {
                this.segments = segments;
                this.transientFailure = transientFailure;
                this.statusCode = statusCode;
                this.storedAtMs = storedAtMs;
                this.expiresAtMs = expiresAtMs;
                this.retryAfterMs = retryAfterMs;
            }
        }

        private final int maxEntries;
        private final LinkedHashMap<String, CacheEntry> entries;

        public SegmentCache() {
            this(64);
        }

        public SegmentCache(int maxEntries) {
            final int cap = Math.max(1, maxEntries);
            this.maxEntries = cap;
            this.entries = new LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > cap;
                }
            };
        }

        public synchronized void clear() {
            entries.clear();
        }

        public synchronized void putSuccess(String episodeId, List<Segment> segments, long nowMs) {
            if (episodeId == null) return;
            List<Segment> copy = segments == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(segments));
            entries.put(episodeId, new CacheEntry(copy, false, 200, nowMs, nowMs + SUCCESS_TTL_MS, 0L));
        }

        public synchronized void putNotFound(String episodeId, long nowMs) {
            if (episodeId == null) return;
            entries.put(episodeId, new CacheEntry(Collections.emptyList(), false, 404, nowMs, nowMs + SUCCESS_TTL_MS, 0L));
        }

        public synchronized void putTransientFailure(String episodeId, int statusCode, long nowMs) {
            if (episodeId == null) return;
            entries.put(episodeId, new CacheEntry(null, true, statusCode, nowMs, 0L, nowMs + FAILURE_COOLDOWN_MS));
        }

        public synchronized boolean canFetch(String episodeId, long nowMs) {
            if (episodeId == null) return false;
            CacheEntry entry = entries.get(episodeId);
            if (entry == null) return true;
            if (entry.transientFailure) {
                return nowMs >= entry.retryAfterMs;
            }
            return nowMs >= entry.expiresAtMs;
        }

        public synchronized Optional<List<Segment>> getSegments(String episodeId, long nowMs) {
            if (episodeId == null) return Optional.empty();
            CacheEntry entry = entries.get(episodeId);
            if (entry == null || entry.transientFailure || nowMs >= entry.expiresAtMs) {
                return Optional.empty();
            }
            return Optional.of(entry.segments);
        }

        public synchronized long cooldownRemainingMs(String episodeId, long nowMs) {
            if (episodeId == null) return 0L;
            CacheEntry entry = entries.get(episodeId);
            if (entry == null || !entry.transientFailure) return 0L;
            return Math.max(0L, entry.retryAfterMs - nowMs);
        }
    }
}
