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
import java.util.function.LongSupplier;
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
    public static final long SEEK_CONFIRM_TIMEOUT_MS = 4_000L;
    public static final long SEEK_CONFIRM_EARLY_TOLERANCE_MS = 1_500L;
    public static final long SEEK_CONFIRM_LATE_TOLERANCE_MS = 1_500L;
    public static final long NATURAL_DRIFT_SLACK_MS = 500L;

    public static final List<String> ALL_CATEGORIES = Collections.unmodifiableList(Arrays.asList(
            "sponsor", "selfpromo", "interaction", "intro", "outro", "preview", "filler", "poi_highlight"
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
        return base + "/" + prefix + "?service=Spotify&categories=" + encodedCategories + "&actionTypes=%5B%22skip%22%2C%22poi%22%5D";
    }

    static JsonObject submission(String episodeId, String userId, String category,
            long startMs, long endMs, long durationMs, boolean highlight) {
        if (extractEpisodeId("spotify:episode:" + episodeId) == null
                || userId == null || userId.isEmpty() || !ALL_CATEGORIES.contains(category)
                || highlight != "poi_highlight".equals(category)
                || durationMs <= 0 || startMs < 0 || startMs >= durationMs || endMs > durationMs
                || (highlight ? startMs != endMs : startMs >= endMs)) {
            throw new IllegalArgumentException("Choose valid timestamps within the episode.");
        }
        JsonArray bounds = new JsonArray();
        bounds.add(startMs / 1000.0);
        bounds.add(endMs / 1000.0);
        JsonObject segment = new JsonObject();
        segment.add("segment", bounds);
        segment.addProperty("category", category);
        segment.addProperty("actionType", highlight ? "poi" : "skip");
        JsonArray segments = new JsonArray();
        segments.add(segment);
        JsonObject body = new JsonObject();
        body.addProperty("service", "Spotify");
        body.addProperty("videoID", episodeId);
        body.addProperty("userID", userId);
        body.addProperty("videoDuration", durationMs / 1000.0);
        body.addProperty("userAgent", "SpotifyPlus-Android/0.3");
        body.add("segments", segments);
        return body;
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

            String videoId = optStrictString(obj, "videoID");
            if (!expectedEpisodeId.equals(videoId)) {
                continue;
            }
            if (obj.has("service")) {
                String service = optStrictString(obj, "service");
                if (service == null || !"spotify".equalsIgnoreCase(service)) {
                    continue;
                }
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
        boolean highlight = "poi".equalsIgnoreCase(actionType);
        if (!highlight && actionType != null && !actionType.isEmpty() && !"skip".equalsIgnoreCase(actionType)) {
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
        if (highlight != "poi_highlight".equals(category)) return null;

        JsonElement boundsEl = segObj.get("segment");
        if (boundsEl == null || !boundsEl.isJsonArray()) return null;
        JsonArray bounds = boundsEl.getAsJsonArray();
        if (bounds.size() != 2) return null;

        Double startSec = optFiniteDouble(bounds.get(0));
        Double endSec = optFiniteDouble(bounds.get(1));
        if (startSec == null || endSec == null || startSec < 0.0 || (highlight ? !startSec.equals(endSec) : endSec <= startSec)) {
            return null;
        }
        long startMs = Math.round(startSec * 1000.0);
        long endMs = Math.round(endSec * 1000.0);
        if (!highlight && endMs <= startMs) return null;

        long videoDurationMs = 0L;
        Double durSec = optFiniteDouble(segObj.get("videoDuration"));
        if (segObj.has("videoDuration") && (durSec == null || durSec < 0.0)) return null;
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
        return usableSegments(segments, episodeDurationMs, categories, false);
    }

    /**
     * Filters, clamps, and merges SponsorBlock segments for an episode.
     *
     * Manual inspection/Skip ({@code requirePositiveDurationEvidence = false}) retains segments whose
     * {@code videoDuration} was omitted by older SponsorBlock submissions while still rejecting any
     * explicit duration mismatch exceeding {@link #DURATION_TOLERANCE_MS}.
     * Automatic skipping ({@code requirePositiveDurationEvidence = true}) strictly requires positive
     * duration evidence on both the active episode and every candidate segment within {@code ±3000 ms}.
     */
    public static List<Segment> usableSegments(
            List<Segment> segments,
            long episodeDurationMs,
            Set<String> categories,
            boolean requirePositiveDurationEvidence
    ) {
        if (segments == null || segments.isEmpty()) {
            return Collections.emptyList();
        }
        if (requirePositiveDurationEvidence && episodeDurationMs <= 0L) {
            return Collections.emptyList();
        }
        Set<String> allowed = normalizeCategories(categories);
        List<Segment> filtered = new ArrayList<>();
        List<Segment> highlights = new ArrayList<>();
        for (Segment seg : segments) {
            if (seg == null) continue;
            String cat = seg.category == null ? "" : seg.category.trim().toLowerCase(Locale.ROOT);
            if (!allowed.contains(cat) && (requirePositiveDurationEvidence || !seg.isHighlight())) continue;

            if (requirePositiveDurationEvidence && !seg.hasPositiveDurationEvidence()) {
                continue;
            }
            if (episodeDurationMs > 0L && seg.videoDurationMs > 0L
                    && Math.abs(seg.videoDurationMs - episodeDurationMs) > DURATION_TOLERANCE_MS) {
                continue;
            }
            if (seg.isHighlight()) {
                if (!requirePositiveDurationEvidence && seg.startMs >= 0
                        && (episodeDurationMs <= 0 || seg.startMs < episodeDurationMs)) highlights.add(seg);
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
            return highlights;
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
                long mergedDuration = (current.videoDurationMs > 0L && next.videoDurationMs > 0L)
                        ? current.videoDurationMs
                        : 0L;
                current = new Segment(mergedUuid, mergedCat, current.startMs, mergedEnd, mergedDuration);
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        merged.addAll(highlights);
        merged.sort(Comparator.comparingLong(segment -> segment.startMs));
        return Collections.unmodifiableList(merged);
    }

    public static Optional<SkipDecision> nextSkip(long positionMs, List<Segment> usableSegments, Set<String> suppressedKeys) {
        if (positionMs < 0L || usableSegments == null || usableSegments.isEmpty()) {
            return Optional.empty();
        }
        Set<String> suppressed = suppressedKeys == null ? Collections.emptySet() : suppressedKeys;
        for (Segment seg : usableSegments) {
            if (seg == null || seg.isHighlight()) continue;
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

    private static String optStrictString(JsonObject obj, String member) {
        JsonElement el = obj.get(member);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        return el.getAsString().trim();
    }

    private static String optString(JsonObject obj, String member) {
        JsonElement el = obj.get(member);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        return el.getAsString().trim();
    }

    private static int optInt(JsonObject obj, String member, int fallback) {
        JsonElement el = obj.get(member);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        try {
            return el.getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static Double optFiniteDouble(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return null;
        }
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

        public boolean isHighlight() { return "poi_highlight".equals(category); }

        public long durationMs() {
            return Math.max(0L, endMs - startMs);
        }

        public boolean hasPositiveDurationEvidence() {
            return videoDurationMs > 0L;
        }

        public String key() {
            return startMs + ":" + endMs + ":" + category;
        }

        public String summary() {
            return isHighlight() ? "Highlight at " + formatTimestamp(startMs) : "[" + category + "] " + formatTimestamp(startMs) + " – " + formatTimestamp(endMs)
                    + (hasPositiveDurationEvidence() ? "" : " (duration unverified)");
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

        synchronized void suppressForPendingUndo(Segment segment, long targetPositionMs, long nowMs) {
            if (segment == null) return;
            long zoneStart = Math.max(0L, segment.startMs - SUPPRESSION_PRE_WINDOW_MS);
            boolean targetInsideZone = targetPositionMs >= zoneStart && targetPositionMs < segment.endMs;
            suppressed.put(segment.key(), new SuppressedState(segment, nowMs, targetInsideZone));
        }

        synchronized void clearSuppressionKey(String key) {
            if (key != null) {
                suppressed.remove(key);
            }
        }

        synchronized Optional<AppliedSkip> confirmPendingUndo(long confirmedPositionMs, long nowMs) {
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
            boolean insideZone = confirmedPositionMs >= zoneStart && confirmedPositionMs < undone.segment.endMs;
            if (insideZone) {
                suppressed.put(undone.segment.key(), new SuppressedState(undone.segment, nowMs, false));
            } else {
                suppressed.remove(undone.segment.key());
            }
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
            return evaluateAutoSkip(
                    episodeId,
                    positionMs,
                    usableSegments,
                    null,
                    hostSeekVerified,
                    autoSkipOptIn,
                    isPlaying,
                    isPaused,
                    isBuffering,
                    isAd,
                    nowMs
            );
        }

        synchronized Optional<SkipDecision> evaluateAutoSkip(
                String episodeId,
                long positionMs,
                List<Segment> usableSegments,
                Set<String> extraBlockedKeys,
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
            if (usableSegments == null || usableSegments.isEmpty()) {
                return Optional.empty();
            }
            List<Segment> verifiedOnly = new ArrayList<>(usableSegments.size());
            for (Segment seg : usableSegments) {
                if (seg != null && seg.hasPositiveDurationEvidence()) {
                    verifiedOnly.add(seg);
                }
            }
            if (verifiedOnly.isEmpty()) {
                return Optional.empty();
            }
            Set<String> blocked = new LinkedHashSet<>(suppressedKeys());
            if (extraBlockedKeys != null) {
                blocked.addAll(extraBlockedKeys);
            }
            return nextSkip(positionMs, verifiedOnly, blocked);
        }
    }

    public interface SeekTransport {
        boolean seekTo(long positionMs);
    }

    public interface ConfirmationListener {
        void onSkipConfirmed(AppliedSkip applied, boolean manualFeedback);

        void onSkipFailed(String reason, boolean manualFeedback);

        void onUndoConfirmed(AppliedSkip undone);

        void onUndoFailed(String reason);
    }

    public static boolean isSeekLandingConfirmed(
            long fromPositionMs,
            long targetPositionMs,
            long observedPositionMs,
            long requestedAtMs,
            long nowMs,
            double playbackSpeed
    ) {
        return isSeekLandingConfirmed(
                fromPositionMs,
                targetPositionMs,
                observedPositionMs,
                requestedAtMs,
                nowMs,
                playbackSpeed,
                true,
                playbackSpeed,
                true
        );
    }

    /**
     * Confirms that Spotify actually moved the playhead to {@code targetPositionMs} rather than
     * ignoring the seek and reaching {@code targetPositionMs} through normal linear playback.
     */
    public static boolean isSeekLandingConfirmed(
            long originPositionMs,
            long targetPositionMs,
            long observedPositionMs,
            long requestedAtMs,
            long nowMs,
            double originPlaybackSpeed,
            boolean originActivePlayback,
            double observedPlaybackSpeed,
            boolean observedActivePlayback
    ) {
        if (observedPositionMs < 0L || targetPositionMs < 0L || nowMs < requestedAtMs) {
            return false;
        }
        long distance = Math.abs(targetPositionMs - originPositionMs);
        if (distance == 0L) {
            return false;
        }
        long elapsedMs = Math.max(0L, nowMs - requestedAtMs);
        double origRate = (Double.isFinite(originPlaybackSpeed) && originPlaybackSpeed > 0.0) ? originPlaybackSpeed : 1.0;
        double obsRate = (Double.isFinite(observedPlaybackSpeed) && observedPlaybackSpeed > 0.0) ? observedPlaybackSpeed : 1.0;
        double maxRate = Math.max(origRate, obsRate);
        boolean anyActive = originActivePlayback || observedActivePlayback;

        long maxNaturalAdvance = anyActive ? Math.round(elapsedMs * maxRate) : 0L;
        long unseekedMin = Math.max(0L, originPositionMs - NATURAL_DRIFT_SLACK_MS);
        long unseekedMax = originPositionMs + maxNaturalAdvance + NATURAL_DRIFT_SLACK_MS;
        if (observedPositionMs >= unseekedMin && observedPositionMs <= unseekedMax) {
            return false;
        }

        long earlyTolerance = Math.min(SEEK_CONFIRM_EARLY_TOLERANCE_MS, Math.max(250L, distance / 3L));
        long postSeekAdvance = anyActive ? Math.round(elapsedMs * maxRate) : 0L;
        long minExpected = Math.max(0L, targetPositionMs - earlyTolerance);
        long maxExpected = Math.max(minExpected, targetPositionMs + postSeekAdvance + SEEK_CONFIRM_LATE_TOLERANCE_MS);
        return observedPositionMs >= minExpected && observedPositionMs <= maxExpected;
    }

    /**
     * Coordinates pending manual/automatic skip seeks and retryable Undo seeks, recording
     * an {@link AppliedSkip} or consuming Undo only after a fresh playback observation on
     * the same episode confirms actual playhead movement.
     */
    public static final class SkipCoordinator {
        private static final class PendingSkip {
            final String episodeId;
            final SkipDecision decision;
            final long originPositionMs;
            final long requestedAtMs;
            final long baselineStateTimestampMs;
            final double originPlaybackSpeed;
            final boolean originActivePlayback;
            final boolean manualFeedback;

            PendingSkip(
                    String episodeId,
                    SkipDecision decision,
                    long originPositionMs,
                    long requestedAtMs,
                    long baselineStateTimestampMs,
                    double originPlaybackSpeed,
                    boolean originActivePlayback,
                    boolean manualFeedback
            ) {
                this.episodeId = episodeId;
                this.decision = decision;
                this.originPositionMs = originPositionMs;
                this.requestedAtMs = requestedAtMs;
                this.baselineStateTimestampMs = baselineStateTimestampMs;
                this.originPlaybackSpeed = originPlaybackSpeed;
                this.originActivePlayback = originActivePlayback;
                this.manualFeedback = manualFeedback;
            }
        }

        private static final class PendingUndo {
            final AppliedSkip applied;
            final long originPositionMs;
            final long targetPositionMs;
            final long requestedAtMs;
            final long baselineStateTimestampMs;
            final double originPlaybackSpeed;
            final boolean originActivePlayback;
            final boolean wasAlreadySuppressed;

            PendingUndo(
                    AppliedSkip applied,
                    long originPositionMs,
                    long targetPositionMs,
                    long requestedAtMs,
                    long baselineStateTimestampMs,
                    double originPlaybackSpeed,
                    boolean originActivePlayback,
                    boolean wasAlreadySuppressed
            ) {
                this.applied = applied;
                this.originPositionMs = originPositionMs;
                this.targetPositionMs = targetPositionMs;
                this.requestedAtMs = requestedAtMs;
                this.baselineStateTimestampMs = baselineStateTimestampMs;
                this.originPlaybackSpeed = originPlaybackSpeed;
                this.originActivePlayback = originActivePlayback;
                this.wasAlreadySuppressed = wasAlreadySuppressed;
            }
        }

        private final SeekTransport transport;
        private final LongSupplier clock;
        private final ConfirmationListener listener;
        private final EpisodeTracker tracker = new EpisodeTracker();
        private final Map<String, Segment> completedSegmentsUntilExit = new LinkedHashMap<>();
        private final Map<String, Segment> attemptedAutoSegmentsUntilExit = new LinkedHashMap<>();
        private PendingSkip pendingSkip;
        private PendingUndo pendingUndo;
        private String lastObservedEpisodeId;
        private long lastObservedPositionMs = -1L;
        private double lastObservedSpeed = 1.0;
        private boolean lastObservedActivePlayback = true;

        public SkipCoordinator(SeekTransport transport, LongSupplier clock, ConfirmationListener listener) {
            this.transport = Objects.requireNonNull(transport, "transport");
            this.clock = Objects.requireNonNull(clock, "clock");
            this.listener = listener;
        }

        public synchronized void reset() {
            pendingSkip = null;
            pendingUndo = null;
            completedSegmentsUntilExit.clear();
            attemptedAutoSegmentsUntilExit.clear();
            lastObservedEpisodeId = null;
            lastObservedPositionMs = -1L;
            lastObservedSpeed = 1.0;
            lastObservedActivePlayback = true;
            tracker.reset();
        }

        public synchronized AppliedSkip lastAppliedSkip() {
            return tracker.lastAppliedSkip();
        }

        public synchronized Set<String> suppressedKeys() {
            return tracker.suppressedKeys();
        }

        public synchronized boolean hasPendingSkip() {
            return pendingSkip != null;
        }

        public synchronized boolean hasPendingUndo() {
            return pendingUndo != null;
        }

        public synchronized boolean requestManualSkip(
                String episodeId,
                SkipDecision decision,
                long baselineStateTimestampMs,
                boolean manualFeedback
        ) {
            boolean hasPriorObs = episodeId != null && Objects.equals(lastObservedEpisodeId, episodeId) && lastObservedPositionMs >= 0L;
            long originPos = decision != null ? decision.fromPositionMs : (hasPriorObs ? lastObservedPositionMs : 0L);
            double originSpeed = hasPriorObs ? lastObservedSpeed : 1.0;
            boolean originActive = !hasPriorObs || lastObservedActivePlayback;
            return requestManualSkip(episodeId, decision, originPos, baselineStateTimestampMs, originSpeed, originActive, manualFeedback);
        }

        public synchronized boolean requestManualSkip(
                String episodeId,
                SkipDecision decision,
                long originPositionMs,
                long baselineStateTimestampMs,
                double originPlaybackSpeed,
                boolean originActivePlayback,
                boolean manualFeedback
        ) {
            if (episodeId == null || decision == null) {
                notifySkipFailed("invalid", manualFeedback);
                return false;
            }
            if (pendingSkip != null || pendingUndo != null) {
                return false;
            }
            long nowMs = clock.getAsLong();
            boolean accepted = safeSeek(Math.max(0L, decision.targetPositionMs));
            if (!accepted) {
                pendingSkip = null;
                notifySkipFailed("rejected", manualFeedback);
                return false;
            }
            pendingSkip = new PendingSkip(
                    episodeId,
                    decision,
                    Math.max(0L, originPositionMs),
                    nowMs,
                    baselineStateTimestampMs,
                    originPlaybackSpeed,
                    originActivePlayback,
                    manualFeedback
            );
            return true;
        }

        public synchronized boolean requestUndo(long baselineStateTimestampMs) {
            AppliedSkip currentApplied = tracker.lastAppliedSkip();
            boolean hasPriorObs = currentApplied != null
                    && Objects.equals(lastObservedEpisodeId, currentApplied.episodeId)
                    && lastObservedPositionMs >= 0L;
            long originPos = hasPriorObs
                    ? lastObservedPositionMs
                    : (currentApplied != null ? currentApplied.targetPositionMs : 0L);
            double originSpeed = hasPriorObs ? lastObservedSpeed : 1.0;
            boolean originActive = !hasPriorObs || lastObservedActivePlayback;
            return requestUndo(originPos, baselineStateTimestampMs, originSpeed, originActive);
        }

        public synchronized boolean requestUndo(
                long originPositionMs,
                long baselineStateTimestampMs,
                double originPlaybackSpeed,
                boolean originActivePlayback
        ) {
            AppliedSkip currentApplied = tracker.lastAppliedSkip();
            if (currentApplied == null) {
                notifyUndoFailed("no-applied-skip");
                return false;
            }
            String activeEp = tracker.currentEpisodeId();
            if (activeEp != null && !activeEp.equals(currentApplied.episodeId)) {
                notifyUndoFailed("episode-changed");
                return false;
            }
            if (pendingUndo != null || pendingSkip != null) {
                return false;
            }
            long nowMs = clock.getAsLong();
            long targetMs = Math.max(0L, currentApplied.fromPositionMs);
            boolean alreadySuppressed = tracker.suppressedKeys().contains(currentApplied.segment.key());
            boolean accepted = safeSeek(targetMs);
            if (!accepted) {
                notifyUndoFailed("rejected");
                return false;
            }
            tracker.suppressForPendingUndo(currentApplied.segment, targetMs, nowMs);
            pendingUndo = new PendingUndo(
                    currentApplied,
                    Math.max(0L, originPositionMs),
                    targetMs,
                    nowMs,
                    baselineStateTimestampMs,
                    originPlaybackSpeed,
                    originActivePlayback,
                    alreadySuppressed
            );
            return true;
        }

        public synchronized void onPlaybackState(
                String episodeId,
                long episodeDurationMs,
                long observedPositionMs,
                long stateTimestampMs,
                double playbackSpeed,
                boolean isPlaying,
                boolean isPaused,
                boolean isBuffering,
                boolean isAd,
                List<Segment> rawSegments,
                Set<String> selectedCategories,
                boolean featureEnabled,
                boolean hostSeekVerified,
                boolean autoSkipOptIn
        ) {
            long nowMs = clock.getAsLong();
            boolean observedActive = isPlaying && !isPaused && !isBuffering;
            String trackedEpisode = tracker.currentEpisodeId();
            boolean episodeChanged = !Objects.equals(trackedEpisode, episodeId);

            if (pendingSkip != null && !Objects.equals(pendingSkip.episodeId, episodeId)) {
                PendingSkip cancelled = pendingSkip;
                pendingSkip = null;
                notifySkipFailed("episode-changed", cancelled.manualFeedback);
            }
            if (pendingUndo != null && !Objects.equals(pendingUndo.applied.episodeId, episodeId)) {
                pendingUndo = null;
                notifyUndoFailed("episode-changed");
            }
            if (episodeChanged) {
                completedSegmentsUntilExit.clear();
                attemptedAutoSegmentsUntilExit.clear();
            }
            if (episodeId == null) {
                lastObservedEpisodeId = null;
                lastObservedPositionMs = -1L;
                tracker.reset();
                return;
            }

            if (pendingSkip != null) {
                boolean fresh = isFreshObservation(pendingSkip.baselineStateTimestampMs, stateTimestampMs, pendingSkip.requestedAtMs, nowMs);
                if (fresh && isSeekLandingConfirmed(
                        pendingSkip.originPositionMs,
                        pendingSkip.decision.targetPositionMs,
                        observedPositionMs,
                        pendingSkip.requestedAtMs,
                        nowMs,
                        pendingSkip.originPlaybackSpeed,
                        pendingSkip.originActivePlayback,
                        playbackSpeed,
                        observedActive
                )) {
                    PendingSkip confirmed = pendingSkip;
                    pendingSkip = null;
                    tracker.recordAppliedSkip(episodeId, confirmed.decision, nowMs);
                    completedSegmentsUntilExit.put(confirmed.decision.segment.key(), confirmed.decision.segment);
                    tracker.onPosition(episodeId, observedPositionMs, nowMs);
                    pruneZoneMap(completedSegmentsUntilExit, observedPositionMs);
                    pruneZoneMap(attemptedAutoSegmentsUntilExit, observedPositionMs);
                    recordObservedState(episodeId, observedPositionMs, playbackSpeed, observedActive);
                    AppliedSkip applied = tracker.lastAppliedSkip();
                    if (applied != null && listener != null) {
                        listener.onSkipConfirmed(applied, confirmed.manualFeedback);
                    }
                    return;
                }
                if ((nowMs - pendingSkip.requestedAtMs) >= SEEK_CONFIRM_TIMEOUT_MS) {
                    PendingSkip expired = pendingSkip;
                    pendingSkip = null;
                    notifySkipFailed("timeout", expired.manualFeedback);
                }
            }

            if (pendingUndo != null) {
                boolean fresh = isFreshObservation(pendingUndo.baselineStateTimestampMs, stateTimestampMs, pendingUndo.requestedAtMs, nowMs);
                if (fresh && isSeekLandingConfirmed(
                        pendingUndo.originPositionMs,
                        pendingUndo.targetPositionMs,
                        observedPositionMs,
                        pendingUndo.requestedAtMs,
                        nowMs,
                        pendingUndo.originPlaybackSpeed,
                        pendingUndo.originActivePlayback,
                        playbackSpeed,
                        observedActive
                )) {
                    PendingUndo confirmed = pendingUndo;
                    pendingUndo = null;
                    completedSegmentsUntilExit.remove(confirmed.applied.segment.key());
                    attemptedAutoSegmentsUntilExit.remove(confirmed.applied.segment.key());
                    Optional<AppliedSkip> undone = tracker.confirmPendingUndo(observedPositionMs, nowMs);
                    tracker.onPosition(episodeId, observedPositionMs, nowMs);
                    recordObservedState(episodeId, observedPositionMs, playbackSpeed, observedActive);
                    if (undone.isPresent() && listener != null) {
                        listener.onUndoConfirmed(undone.get());
                    }
                    return;
                }
                if ((nowMs - pendingUndo.requestedAtMs) >= SEEK_CONFIRM_TIMEOUT_MS) {
                    PendingUndo expired = pendingUndo;
                    pendingUndo = null;
                    if (!expired.wasAlreadySuppressed) {
                        tracker.clearSuppressionKey(expired.applied.segment.key());
                    }
                    notifyUndoFailed("timeout");
                }
            }

            tracker.onPosition(episodeId, observedPositionMs, nowMs);
            pruneZoneMap(completedSegmentsUntilExit, observedPositionMs);
            pruneZoneMap(attemptedAutoSegmentsUntilExit, observedPositionMs);
            recordObservedState(episodeId, observedPositionMs, playbackSpeed, observedActive);

            if (!featureEnabled || pendingSkip != null || pendingUndo != null) {
                return;
            }
            if (rawSegments == null || rawSegments.isEmpty() || episodeDurationMs <= 0L) {
                return;
            }
            List<Segment> autoUsable = usableSegments(rawSegments, episodeDurationMs, selectedCategories, true);
            if (autoUsable.isEmpty()) {
                return;
            }
            Set<String> extraBlocked = new LinkedHashSet<>(completedSegmentsUntilExit.keySet());
            extraBlocked.addAll(attemptedAutoSegmentsUntilExit.keySet());
            Optional<SkipDecision> autoDecision = tracker.evaluateAutoSkip(
                    episodeId,
                    observedPositionMs,
                    autoUsable,
                    extraBlocked,
                    hostSeekVerified,
                    autoSkipOptIn,
                    isPlaying,
                    isPaused,
                    isBuffering,
                    isAd,
                    nowMs
            );
            if (autoDecision.isPresent()) {
                SkipDecision decision = autoDecision.get();
                attemptedAutoSegmentsUntilExit.put(decision.segment.key(), decision.segment);
                boolean accepted = safeSeek(Math.max(0L, decision.targetPositionMs));
                if (accepted) {
                    pendingSkip = new PendingSkip(
                            episodeId,
                            decision,
                            Math.max(0L, observedPositionMs),
                            nowMs,
                            stateTimestampMs,
                            playbackSpeed,
                            observedActive,
                            false
                    );
                } else {
                    notifySkipFailed("rejected", false);
                }
            }
        }

        private void recordObservedState(String episodeId, long observedPositionMs, double playbackSpeed, boolean activePlayback) {
            this.lastObservedEpisodeId = episodeId;
            this.lastObservedPositionMs = observedPositionMs;
            this.lastObservedSpeed = (Double.isFinite(playbackSpeed) && playbackSpeed > 0.0) ? playbackSpeed : 1.0;
            this.lastObservedActivePlayback = activePlayback;
        }

        private static boolean isFreshObservation(long baselineStateTs, long currentStateTs, long requestedAtMs, long nowMs) {
            if (baselineStateTs > 0L && currentStateTs > 0L) {
                return currentStateTs > baselineStateTs;
            }
            return nowMs > requestedAtMs;
        }

        private static void pruneZoneMap(Map<String, Segment> map, long observedPositionMs) {
            if (map.isEmpty()) return;
            List<String> clearKeys = new ArrayList<>();
            for (Map.Entry<String, Segment> entry : map.entrySet()) {
                Segment seg = entry.getValue();
                long zoneStart = Math.max(0L, seg.startMs - SUPPRESSION_PRE_WINDOW_MS);
                if (observedPositionMs < zoneStart || observedPositionMs >= seg.endMs) {
                    clearKeys.add(entry.getKey());
                }
            }
            for (String key : clearKeys) {
                map.remove(key);
            }
        }

        private boolean safeSeek(long positionMs) {
            try {
                return transport.seekTo(positionMs);
            } catch (RuntimeException e) {
                return false;
            }
        }

        private void notifySkipFailed(String reason, boolean manualFeedback) {
            if (listener != null) {
                listener.onSkipFailed(reason, manualFeedback);
            }
        }

        private void notifyUndoFailed(String reason) {
            if (listener != null) {
                listener.onUndoFailed(reason);
            }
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

        public synchronized void invalidate(String episodeId) { entries.remove(episodeId); }

        public synchronized long cooldownRemainingMs(String episodeId, long nowMs) {
            if (episodeId == null) return 0L;
            CacheEntry entry = entries.get(episodeId);
            if (entry == null || !entry.transientFailure) return 0L;
            return Math.max(0L, entry.retryAfterMs - nowMs);
        }
    }
}
