package com.lenerd46.spotifyplus.features;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure JVM protocol, validation, cache, navigation, and session guard engine for on-demand
 * song credits. Kept strictly free of Android framework dependencies for JUnit 4 verification.
 */
public final class TrackCredits {
    public static final int EXT_TRACK_EXTENDED_CREDITS = 96;
    public static final int EXT_CREDITS_TRAIT = 131;
    public static final int EXT_CREDITS_V2_TRAIT = 186;
    public static final int EXT_SONGDNA_CREDITS = 232;

    public static final int[] DEFAULT_EXTENSION_KINDS = {
            EXT_SONGDNA_CREDITS,
            EXT_CREDITS_V2_TRAIT,
            EXT_TRACK_EXTENDED_CREDITS
    };

    public static final String MENU_ITEM_ID = "spotifyplus_song_credits";

    public static final int MAX_PROTOBUF_BYTES = 4 * 1024 * 1024;
    public static final int MAX_JSON_BYTES = 1 * 1024 * 1024;
    public static final int MAX_PROTOBUF_DEPTH = 32;
    public static final int MAX_BATCH_TRACKS = 20;
    public static final int DEFAULT_BATCH_TRACKS = 10;

    public static final long TTL_LOADED_MS = 30L * 60_000L;
    public static final long TTL_CONFIRMED_EMPTY_MS = 10L * 60_000L;
    public static final long TTL_UNSUPPORTED_MS = 5L * 60_000L;

    public static final String PROVIDER_SONGDNA_CREDITS = "songdna_credits";
    public static final String PROVIDER_CREDITS_V2_TRAIT = "credits_v2_trait";
    public static final String PROVIDER_CREDITS_TRAIT = "credits_trait";
    public static final String PROVIDER_TRACK_EXTENDED_CREDITS = "track_extended_credits";
    public static final String PROVIDER_TRACK_CREDITS_VIEW = "track_credits_view";

    private static final String TYPE_URL_PREFIX = "type.googleapis.com/";

    /**
     * Exact full protobuf message names paired with the credits {@code ExtensionKind} values.
     *
     * <p>Live Spotify 9.2.0.2053 S24 Ultra captures confirmed:
     * <ul>
     *   <li>{@code EXT_SONGDNA_CREDITS (232)} -> {@code type.googleapis.com/spotify.songdna.credits.v1.Credits}</li>
     *   <li>{@code EXT_CREDITS_V2_TRAIT (186)} -> {@code type.googleapis.com/spotify.contentagnostic.v2.CreditsTrait}</li>
     *   <li>{@code EXT_TRACK_EXTENDED_CREDITS (96)} -> {@code type.googleapis.com/spotify.extendedcredits.ExtendedCredits}</li>
     *   <li>{@code EXT_CREDITS_TRAIT (131)} returned 404 across all sampled tracks and is omitted from {@link #DEFAULT_EXTENSION_KINDS}.</li>
     * </ul>
     *
     * <p>The {@code com.spotify.*} / {@code extendedcreditsimpl} entries remain DEX-evidenced fallback names;
     * empty-vs-404 wire encoding on {@code 232}/{@code 186}/{@code 96} remains unverified until an empty track is observed.
     */
    private static final Set<String> SONGDNA_FULL_MESSAGE_NAMES = Set.of(
            "spotify.songdna.credits.v1.Credits",
            "com.spotify.songdna.credits.v1.Credits"
    );
    private static final Set<String> CREDITS_TRAIT_FULL_MESSAGE_NAMES = Set.of(
            "spotify.contentagnostic.v2.CreditsTrait",
            "com.spotify.contentagnostic.v2.CreditsTrait"
    );
    private static final Set<String> EXTENDED_CREDITS_FULL_MESSAGE_NAMES = Set.of(
            "spotify.extendedcredits.ExtendedCredits",
            "spotify.extendedmetadata.extensions.extendedcreditsimpl.ExtendedCredits",
            "spotify.extendedmetadata.extensions.extendedcreditsimpl.proto.ExtendedCredits",
            "com.spotify.extendedmetadata.extensions.extendedcreditsimpl.proto.ExtendedCredits"
    );
    private static final Set<String> ALLOWED_DIAGNOSTIC_MESSAGE_NAMES;

    static {
        Set<String> allowed = new LinkedHashSet<>();
        allowed.addAll(SONGDNA_FULL_MESSAGE_NAMES);
        allowed.addAll(CREDITS_TRAIT_FULL_MESSAGE_NAMES);
        allowed.addAll(EXTENDED_CREDITS_FULL_MESSAGE_NAMES);
        ALLOWED_DIAGNOSTIC_MESSAGE_NAMES = Collections.unmodifiableSet(allowed);
    }

    private static final Pattern TRACK_URI_PATTERN = Pattern.compile("^spotify:track:([A-Za-z0-9]{22})$");
    private static final Pattern ARTIST_URI_PATTERN = Pattern.compile("^spotify:artist:([A-Za-z0-9]{22})$");
    private static final Pattern ARTIST_URL_PATTERN = Pattern.compile(
            "^https://open\\.spotify\\.com/(?:intl-[A-Za-z0-9-]+/)?artist/([A-Za-z0-9]{22})(?:[?#].*)?$"
    );
    private static final Pattern BASE62_ID_PATTERN = Pattern.compile("^[A-Za-z0-9]{22}$");
    private static final Pattern HEX32_PATTERN = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final String BASE62_ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final BigInteger BASE62_RADIX = BigInteger.valueOf(62);

    private TrackCredits() {}

    public static boolean isValidTrackUri(String uri) {
        return uri != null && TRACK_URI_PATTERN.matcher(uri).matches();
    }

    public static String extractTrackId(String uri) {
        if (uri == null) return null;
        Matcher matcher = TRACK_URI_PATTERN.matcher(uri);
        return matcher.matches() ? matcher.group(1) : null;
    }

    /**
     * Normalizes an untrusted URI field to a canonical {@code spotify:artist:<22-char Base62>} URI.
     * Accepts only exact {@code spotify:artist:<22>} URIs and canonical
     * {@code https://open.spotify.com/(intl-...)artist/<22>} URLs (ignoring query/fragment).
     */
    public static String normalizeArtistUri(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        Matcher uriMatcher = ARTIST_URI_PATTERN.matcher(trimmed);
        if (uriMatcher.matches()) {
            return "spotify:artist:" + uriMatcher.group(1);
        }
        Matcher urlMatcher = ARTIST_URL_PATTERN.matcher(trimmed);
        if (urlMatcher.matches()) {
            return "spotify:artist:" + urlMatcher.group(1);
        }
        return null;
    }

    /**
     * Explicit helper for dedicated artist ID/GID fields: accepts a bare 22-character Base62 ID
     * or a 32-hex Spotify GID and converts it into a canonical {@code spotify:artist:<22>} URI.
     */
    public static String normalizeArtistId(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (BASE62_ID_PATTERN.matcher(trimmed).matches()) {
            return "spotify:artist:" + trimmed;
        }
        if (HEX32_PATTERN.matcher(trimmed).matches()) {
            BigInteger value = new BigInteger(trimmed, 16);
            char[] chars = new char[22];
            Arrays.fill(chars, '0');
            int index = chars.length - 1;
            while (value.signum() > 0 && index >= 0) {
                BigInteger[] divRem = value.divideAndRemainder(BASE62_RADIX);
                chars[index--] = BASE62_ALPHABET.charAt(divRem[1].intValue());
                value = divRem[0];
            }
            if (value.signum() != 0) {
                return null;
            }
            return "spotify:artist:" + new String(chars);
        }
        return null;
    }

    public static boolean shouldAddMenuAction(String trackUri, Collection<String> existingIds, String creditsId) {
        return isValidTrackUri(trackUri)
                && creditsId != null
                && !creditsId.isEmpty()
                && (existingIds == null || !existingIds.contains(creditsId));
    }

    public enum Status {
        LOADED,
        CONFIRMED_EMPTY,
        UNSUPPORTED,
        TRANSIENT_FAILURE
    }

    public static final class Contributor {
        public final String name;
        public final String artistUri;
        public final boolean linkable;
        public final List<String> subroles;
        public final boolean songwriter;

        public Contributor(String name, String rawArtistUri, boolean linkable, List<String> subroles) {
            this(name, rawArtistUri, linkable, subroles, false);
        }

        public Contributor(
                String name,
                String rawArtistUri,
                boolean linkable,
                List<String> subroles,
                boolean songwriter
        ) {
            if (name == null || name.trim().isEmpty()) {
                throw new IllegalArgumentException("Contributor name must be non-empty");
            }
            this.name = name.trim();
            this.artistUri = normalizeArtistUri(rawArtistUri);
            this.linkable = this.artistUri != null && linkable;
            this.subroles = sanitizeDistinctList(subroles);
            this.songwriter = songwriter;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Contributor that)) return false;
            return linkable == that.linkable
                    && songwriter == that.songwriter
                    && name.equals(that.name)
                    && Objects.equals(artistUri, that.artistUri)
                    && subroles.equals(that.subroles);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, artistUri, linkable, subroles, songwriter);
        }

        @Override
        public String toString() {
            return "Contributor{name='" + name + "', artistUri='" + artistUri + "', linkable=" + linkable
                    + ", songwriter=" + songwriter + ", subroles=" + subroles + '}';
        }
    }

    public static final class RoleGroup {
        public final String title;
        public final List<Contributor> contributors;

        public RoleGroup(String title, List<Contributor> contributors) {
            if (title == null || title.trim().isEmpty()) {
                throw new IllegalArgumentException("RoleGroup title must be non-empty");
            }
            this.title = title.trim();
            this.contributors = deduplicateContributors(contributors);
        }

        private static List<Contributor> deduplicateContributors(List<Contributor> input) {
            if (input == null || input.isEmpty()) {
                return Collections.emptyList();
            }
            List<Contributor> merged = new ArrayList<>();
            for (Contributor candidate : input) {
                if (candidate == null) continue;
                String candidateKey = candidate.name.toLowerCase(Locale.ROOT);
                int targetIndex = -1;
                if (candidate.artistUri != null) {
                    // Prefer exact same-URI match; otherwise upgrade a single name-only entry with the same name.
                    // Never collapse two homonymous artists carrying different validated artist URIs.
                    int nameOnlyIndex = -1;
                    for (int i = 0; i < merged.size(); i++) {
                        Contributor existing = merged.get(i);
                        if (!existing.name.toLowerCase(Locale.ROOT).equals(candidateKey)) continue;
                        if (candidate.artistUri.equals(existing.artistUri)) {
                            targetIndex = i;
                            break;
                        }
                        if (existing.artistUri == null && nameOnlyIndex < 0) {
                            nameOnlyIndex = i;
                        }
                    }
                    if (targetIndex < 0) {
                        targetIndex = nameOnlyIndex;
                    }
                } else {
                    // Name-only candidate: merge into existing name-only entry, or into a unique matching-name artist.
                    int nameOnlyIndex = -1;
                    int singleNamedIndex = -1;
                    int namedCount = 0;
                    for (int i = 0; i < merged.size(); i++) {
                        Contributor existing = merged.get(i);
                        if (!existing.name.toLowerCase(Locale.ROOT).equals(candidateKey)) continue;
                        if (existing.artistUri == null && nameOnlyIndex < 0) {
                            nameOnlyIndex = i;
                        }
                        namedCount++;
                        singleNamedIndex = i;
                    }
                    if (nameOnlyIndex >= 0) {
                        targetIndex = nameOnlyIndex;
                    } else if (namedCount == 1) {
                        targetIndex = singleNamedIndex;
                    }
                }

                if (targetIndex < 0) {
                    merged.add(candidate);
                } else {
                    Contributor existing = merged.get(targetIndex);
                    String mergedUri = existing.artistUri;
                    boolean mergedLinkable = existing.linkable;
                    if (!mergedLinkable && candidate.linkable && candidate.artistUri != null) {
                        mergedUri = candidate.artistUri;
                        mergedLinkable = true;
                    } else if (mergedUri == null && candidate.artistUri != null) {
                        mergedUri = candidate.artistUri;
                        mergedLinkable = candidate.linkable;
                    }
                    List<String> mergedSubroles = new ArrayList<>(existing.subroles);
                    mergedSubroles.addAll(candidate.subroles);
                    boolean mergedSongwriter = existing.songwriter || candidate.songwriter;
                    merged.set(targetIndex, new Contributor(
                            existing.name, mergedUri, mergedLinkable, mergedSubroles, mergedSongwriter
                    ));
                }
            }
            return Collections.unmodifiableList(merged);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof RoleGroup that)) return false;
            return title.equals(that.title) && contributors.equals(that.contributors);
        }

        @Override
        public int hashCode() {
            return Objects.hash(title, contributors);
        }

        @Override
        public String toString() {
            return "RoleGroup{title='" + title + "', contributors=" + contributors + '}';
        }
    }

    public static final class CreditsData {
        public final String recordingUri;
        public final List<RoleGroup> roleGroups;
        public final List<String> sources;
        public final String providerKind;

        public CreditsData(String recordingUri, List<RoleGroup> roleGroups, List<String> sources, String providerKind) {
            if (!isValidTrackUri(recordingUri)) {
                throw new IllegalArgumentException("Invalid Spotify track URI");
            }
            this.recordingUri = recordingUri;
            List<RoleGroup> nonEmptyGroups = new ArrayList<>();
            if (roleGroups != null) {
                for (RoleGroup group : roleGroups) {
                    if (group != null && !group.contributors.isEmpty()) {
                        nonEmptyGroups.add(group);
                    }
                }
            }
            this.roleGroups = Collections.unmodifiableList(nonEmptyGroups);
            this.sources = sanitizeDistinctList(sources);
            this.providerKind = (providerKind == null || providerKind.trim().isEmpty())
                    ? "unknown"
                    : providerKind.trim();
        }

        public boolean isEmpty() {
            return roleGroups.isEmpty() && sources.isEmpty();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof CreditsData that)) return false;
            return recordingUri.equals(that.recordingUri)
                    && roleGroups.equals(that.roleGroups)
                    && sources.equals(that.sources)
                    && providerKind.equals(that.providerKind);
        }

        @Override
        public int hashCode() {
            return Objects.hash(recordingUri, roleGroups, sources, providerKind);
        }
    }

    public static final class LookupResult {
        public final Status status;
        public final String recordingUri;
        public final CreditsData data;
        public final String reasonCode;
        public final String userMessage;
        public final boolean fromCache;
        public final long retryAfterMs;
        public final boolean rateLimited;

        public LookupResult(
                Status status,
                String recordingUri,
                CreditsData data,
                String reasonCode,
                String userMessage,
                boolean fromCache,
                long retryAfterMs
        ) {
            this(status, recordingUri, data, reasonCode, userMessage, fromCache, retryAfterMs, false);
        }

        public LookupResult(
                Status status,
                String recordingUri,
                CreditsData data,
                String reasonCode,
                String userMessage,
                boolean fromCache,
                long retryAfterMs,
                boolean rateLimited
        ) {
            this.status = Objects.requireNonNull(status, "status");
            this.recordingUri = recordingUri;
            this.data = data;
            this.reasonCode = reasonCode == null ? "" : reasonCode;
            this.userMessage = userMessage == null ? "" : userMessage;
            this.fromCache = fromCache;
            this.retryAfterMs = Math.max(0L, retryAfterMs);
            this.rateLimited = rateLimited;
        }

        public static LookupResult loaded(String recordingUri, CreditsData data) {
            return loaded(recordingUri, data, false, 0L);
        }

        public static LookupResult loaded(String recordingUri, CreditsData data, boolean rateLimited, long retryAfterMs) {
            return new LookupResult(Status.LOADED, recordingUri, Objects.requireNonNull(data, "data"),
                    "ok", "", false, rateLimited ? retryAfterMs : 0L, rateLimited);
        }

        public static LookupResult confirmedEmpty(String recordingUri) {
            return new LookupResult(Status.CONFIRMED_EMPTY, recordingUri, null,
                    "empty", "No credits are listed for this song.", false, 0L, false);
        }

        public static LookupResult unsupported(String recordingUri, String reasonCode, String userMessage) {
            return unsupported(recordingUri, reasonCode, userMessage, false);
        }

        public static LookupResult unsupported(
                String recordingUri,
                String reasonCode,
                String userMessage,
                boolean rateLimited
        ) {
            return new LookupResult(Status.UNSUPPORTED, recordingUri, null,
                    reasonCode, userMessage, false, 0L, rateLimited);
        }

        public static LookupResult transientFailure(
                String recordingUri,
                String reasonCode,
                String userMessage,
                long retryAfterMs
        ) {
            return transientFailure(recordingUri, reasonCode, userMessage, retryAfterMs, false);
        }

        public static LookupResult transientFailure(
                String recordingUri,
                String reasonCode,
                String userMessage,
                long retryAfterMs,
                boolean rateLimited
        ) {
            return new LookupResult(Status.TRANSIENT_FAILURE, recordingUri, null,
                    reasonCode, userMessage, false, retryAfterMs,
                    rateLimited || "rate_limited".equals(reasonCode));
        }

        public LookupResult withFromCache(boolean cached) {
            if (this.fromCache == cached && !this.rateLimited) return this;
            return new LookupResult(status, recordingUri, data, reasonCode, userMessage, cached,
                    cached ? 0L : retryAfterMs, cached ? false : rateLimited);
        }

        public LookupResult forCacheStorage() {
            return new LookupResult(status, recordingUri, data, reasonCode, userMessage, false, 0L, false);
        }

        public boolean isCacheable() {
            if (!isValidTrackUri(recordingUri)) return false;
            if (status == Status.LOADED || status == Status.CONFIRMED_EMPTY) {
                return true;
            }
            return status == Status.UNSUPPORTED && "kind_unavailable".equals(reasonCode) && !rateLimited;
        }
    }

    public interface ArtistNavigator {
        boolean openArtist(String artistUri);
    }

    public enum ArtistNavigationOutcome {
        OPENED,
        NO_USABLE_ID,
        LAUNCH_FAILED
    }

    public static String resolveNavigableArtistUri(Contributor contributor) {
        if (contributor == null || !contributor.linkable) {
            return null;
        }
        return normalizeArtistUri(contributor.artistUri);
    }

    public static ArtistNavigationOutcome openArtist(Contributor contributor, ArtistNavigator navigator) {
        String artistUri = resolveNavigableArtistUri(contributor);
        if (artistUri == null) {
            return ArtistNavigationOutcome.NO_USABLE_ID;
        }
        if (navigator == null) {
            return ArtistNavigationOutcome.LAUNCH_FAILED;
        }
        try {
            return navigator.openArtist(artistUri)
                    ? ArtistNavigationOutcome.OPENED
                    : ArtistNavigationOutcome.LAUNCH_FAILED;
        } catch (RuntimeException ignored) {
            return ArtistNavigationOutcome.LAUNCH_FAILED;
        }
    }

    public static final class BatchDecodeResult {
        public final Map<String, LookupResult> resultsByUri;
        public final boolean sawRateLimit;
        public final int matchedEntities;
        public final int totalEntries;
        public final boolean batchRejected;

        public BatchDecodeResult(
                Map<String, LookupResult> resultsByUri,
                boolean sawRateLimit,
                int matchedEntities,
                int totalEntries,
                boolean batchRejected
        ) {
            this.resultsByUri = Collections.unmodifiableMap(new LinkedHashMap<>(resultsByUri));
            this.sawRateLimit = sawRateLimit;
            this.matchedEntities = Math.max(0, matchedEntities);
            this.totalEntries = Math.max(0, totalEntries);
            this.batchRejected = batchRejected;
        }
    }

    /**
     * Encodes Spotify's {@code BatchedEntityRequest} protobuf wire payload for a single track URI
     * and the requested extension kind numbers.
     */
    public static byte[] encodeExtendedMetadataRequest(String trackUri, int... extensionKinds) {
        return encodeExtendedMetadataBatchRequest(Collections.singletonList(trackUri), extensionKinds);
    }

    /**
     * Encodes Spotify's {@code BatchedEntityRequest} protobuf wire payload for a bounded batch of
     * unique {@code spotify:track:<22>} URIs and the requested extension kind numbers.
     */
    public static byte[] encodeExtendedMetadataBatchRequest(List<String> trackUris, int... extensionKinds) {
        if (trackUris == null || trackUris.isEmpty()) {
            throw new IllegalArgumentException("Expected at least 1 track URI");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String uri : trackUris) {
            if (!isValidTrackUri(uri)) {
                throw new IllegalArgumentException("Expected valid spotify:track:<22> URI");
            }
            unique.add(uri);
        }
        if (unique.size() > MAX_BATCH_TRACKS) {
            throw new IllegalArgumentException("Batch accepts at most " + MAX_BATCH_TRACKS + " unique tracks");
        }
        int[] kinds = (extensionKinds == null || extensionKinds.length == 0)
                ? DEFAULT_EXTENSION_KINDS
                : extensionKinds;

        ByteArrayOutputStream batched = new ByteArrayOutputStream();
        for (String trackUri : unique) {
            ByteArrayOutputStream entityRequest = new ByteArrayOutputStream();
            writeStringField(entityRequest, 1, trackUri);
            for (int kind : kinds) {
                ByteArrayOutputStream query = new ByteArrayOutputStream();
                writeVarintField(query, 1, kind);
                writeBytesField(entityRequest, 2, query.toByteArray());
            }
            writeBytesField(batched, 2, entityRequest.toByteArray());
        }
        return batched.toByteArray();
    }

    private static final class EntityDecodeState {
        int matchedEntries;
        int bestLoadedPriority = -1;
        CreditsData bestLoadedData;
        boolean sawExplicitZeroLengthValue;
        boolean sawKindUnavailable;
        boolean sawUnrecognizedSchema;
        boolean sawIncompletePayload;
        boolean sawMalformedInner;
        int transientSeverity = -1;
        String transientReason;
        String transientMessage;

        void recordTransient(int severity, String reason, String message) {
            if (severity > transientSeverity) {
                transientSeverity = severity;
                transientReason = reason;
                transientMessage = message;
            }
        }
    }

    private static int transientSeverityForStatus(int code) {
        if (code == 429) return 4;
        if (code == 401) return 3;
        if (code == 403) return 2;
        if (code == 408 || (code >= 500 && code <= 599)) return 1;
        return -1;
    }

    private static String transientReasonForStatus(int code) {
        if (code == 429) return "rate_limited";
        if (code == 401) return "http_401";
        if (code == 403) return "http_403";
        if (code == 408 || (code >= 500 && code <= 599)) return "http_5xx";
        return null;
    }

    private static String transientMessageForStatus(int code) {
        if (code == 429) return "Spotify rate-limited credits requests. Try again shortly.";
        if (code == 401) return "Spotify session expired. Play a song or reopen Spotify and retry.";
        if (code == 403) return "Spotify denied access to credits right now. Retry shortly.";
        if (code == 408 || (code >= 500 && code <= 599)) {
            return "Spotify credits service is temporarily unavailable. Retry shortly.";
        }
        return null;
    }

    private static void decodeExtensionEntryIntoState(
            int extensionKind,
            ParsedExtensionEntry entry,
            String targetUri,
            EntityDecodeState state,
            Consumer<String> diag
    ) {
        int statusCode = entry.statusCode;
        int sev = transientSeverityForStatus(statusCode);
        if (sev >= 0) {
            state.recordTransient(sev, transientReasonForStatus(statusCode), transientMessageForStatus(statusCode));
            return;
        }
        if (statusCode != 200) {
            state.sawKindUnavailable = true;
            return;
        }

        int priority = priorityForKind(extensionKind);
        if (priority < 0) {
            state.sawUnrecognizedSchema = true;
            return;
        }
        if (!entry.hasAny) {
            state.sawIncompletePayload = true;
            return;
        }
        if (!isTypeUrlCompatible(extensionKind, entry.typeUrl)) {
            state.sawUnrecognizedSchema = true;
            return;
        }
        if (!entry.hasValue || entry.valueSlice == null) {
            state.sawIncompletePayload = true;
            return;
        }

        try {
            ParsedExtensionPayload parsed = parseRecognizedExtension(extensionKind, entry.valueSlice, targetUri);
            diag.accept("parsed kind=" + extensionKind
                    + " roleGroups=" + parsed.data.roleGroups.size()
                    + " sources=" + parsed.data.sources.size()
                    + " incomplete=" + parsed.hadIncompleteOrUnknownContent);
            if (!parsed.data.isEmpty()) {
                if (priority > state.bestLoadedPriority) {
                    state.bestLoadedPriority = priority;
                    state.bestLoadedData = parsed.data;
                }
            } else if (entry.valueSlice.length() == 0 && !parsed.hadIncompleteOrUnknownContent) {
                state.sawExplicitZeroLengthValue = true;
            } else {
                state.sawIncompletePayload = true;
            }
        } catch (ProtoFormatException malformed) {
            diag.accept("parsed kind=" + extensionKind + " error=malformed");
            state.sawMalformedInner = true;
        }
    }

    private static LookupResult resolveEntityState(
            String uri,
            EntityDecodeState state,
            boolean sawKnownTopField,
            boolean sawRateLimit,
            int totalEntries,
            int missingUriEntries,
            int wrongUriEntries
    ) {
        if (state.bestLoadedData != null) {
            return LookupResult.loaded(uri, state.bestLoadedData, sawRateLimit, 0L);
        }
        if (state.transientReason != null) {
            return LookupResult.transientFailure(uri, state.transientReason, state.transientMessage, 0L, sawRateLimit);
        }
        if (state.sawMalformedInner) {
            return LookupResult.unsupported(uri, "malformed_payload",
                    "Spotify returned malformed song credits data.", sawRateLimit);
        }
        if (state.sawIncompletePayload) {
            return LookupResult.unsupported(uri, "incomplete_payload",
                    "Spotify returned incomplete song credits data without a confirmed empty payload.", sawRateLimit);
        }
        if (state.sawUnrecognizedSchema) {
            return LookupResult.unsupported(uri, "unrecognized_schema",
                    "Spotify returned an unrecognized song credits schema.", sawRateLimit);
        }
        if (wrongUriEntries > 0) {
            return LookupResult.unsupported(uri, "uri_mismatch",
                    "Credits response did not match the requested song.", sawRateLimit);
        }
        if (missingUriEntries > 0) {
            return LookupResult.unsupported(uri, "missing_attribution",
                    "Credits response was missing track attribution.", sawRateLimit);
        }
        if (state.sawExplicitZeroLengthValue && state.matchedEntries > 0) {
            return LookupResult.unsupported(uri, "unverified_empty_payload",
                    "Song credits availability could not be verified from an empty metadata extension.",
                    sawRateLimit);
        }
        if (state.sawKindUnavailable) {
            return LookupResult.unsupported(uri, "kind_unavailable",
                    "Song credits metadata extension is unavailable for this track.", sawRateLimit);
        }
        if (!sawKnownTopField) {
            return LookupResult.unsupported(uri, "unrecognized_schema",
                    "Spotify returned an unrecognized metadata payload.", sawRateLimit);
        }
        if (state.matchedEntries == 0 && totalEntries == 0) {
            return LookupResult.unsupported(uri, "kind_unavailable",
                    "Song credits metadata extension was not returned for this track.", sawRateLimit);
        }
        return LookupResult.unsupported(uri, "kind_unavailable",
                "Song credits are unavailable for this track.", sawRateLimit);
    }

    /**
     * Decodes Spotify's {@code BatchedExtensionResponse} protobuf wire payload for a single track
     * with strict recording attribution, extension priority (232 -> 186 -> 131 -> 96), and fail-closed
     * classification.
     */
    public static LookupResult decodeExtendedMetadataResponse(byte[] bytes, String requestedUri) {
        return decodeExtendedMetadataResponse(bytes, requestedUri, ignored -> {});
    }

    static LookupResult decodeExtendedMetadataResponse(byte[] bytes, String requestedUri,
            java.util.function.Consumer<String> diagnostic) {
        java.util.function.Consumer<String> diag = diagnostic == null ? ignored -> {} : diagnostic;
        if (!isValidTrackUri(requestedUri)) {
            return LookupResult.unsupported(requestedUri, "invalid_uri", "Credits are only available for Spotify tracks.");
        }
        if (bytes == null || bytes.length == 0) {
            return LookupResult.unsupported(requestedUri, "malformed_payload", "Empty credits response.");
        }
        if (bytes.length > MAX_PROTOBUF_BYTES) {
            return LookupResult.unsupported(requestedUri, "malformed_payload", "Credits response exceeded size limit.");
        }

        boolean sawRateLimit = false;
        try {
            ProtoReader outer = new ProtoReader(bytes, 0, bytes.length, 0);
            boolean sawKnownTopField = false;
            int totalEntries = 0;
            int missingUriEntries = 0;
            int wrongUriEntries = 0;
            EntityDecodeState state = new EntityDecodeState();

            while (outer.hasRemaining()) {
                int tag = outer.readTag();
                int fieldNumber = tag >>> 3;
                int wireType = tag & 7;
                if (fieldNumber == 1) {
                    if (wireType != 2) throw new ProtoFormatException("Invalid header wire type");
                    sawKnownTopField = true;
                    outer.skipField(wireType);
                } else if (fieldNumber == 2) {
                    if (wireType != 2) throw new ProtoFormatException("Invalid array wire type");
                    sawKnownTopField = true;
                    ProtoReader arrayReader = outer.readSubMessage();
                    int extensionKind = 0;
                    int providerErrorStatus = 0;
                    List<ProtoReader.Slice> entrySlices = new ArrayList<>();
                    while (arrayReader.hasRemaining()) {
                        int aTag = arrayReader.readTag();
                        int aField = aTag >>> 3;
                        int aWire = aTag & 7;
                        if (aField == 1) {
                            if (aWire != 2) throw new ProtoFormatException("Invalid extension_array header wire type");
                            ProtoReader arrayHeader = arrayReader.readSubMessage();
                            while (arrayHeader.hasRemaining()) {
                                int hTag = arrayHeader.readTag();
                                int hField = hTag >>> 3;
                                int hWire = hTag & 7;
                                if (hField == 1) {
                                    if (hWire != 0) throw new ProtoFormatException("Invalid provider_error_status wire type");
                                    providerErrorStatus = arrayHeader.readVarint32();
                                } else {
                                    arrayHeader.skipField(hWire);
                                }
                            }
                        } else if (aField == 2) {
                            if (aWire != 0) throw new ProtoFormatException("Invalid extension_kind wire type");
                            extensionKind = arrayReader.readVarint32();
                        } else if (aField == 3) {
                            if (aWire != 2) throw new ProtoFormatException("Invalid extension_data wire type");
                            entrySlices.add(arrayReader.readLengthDelimitedSlice());
                        } else {
                            arrayReader.skipField(aWire);
                        }
                    }

                    boolean recognizedKind = priorityForKind(extensionKind) >= 0;
                    diag.accept("array kind=" + extensionKind + " providerStatus=" + providerErrorStatus
                            + " entries=" + entrySlices.size());
                    if (providerErrorStatus == 429) {
                        sawRateLimit = true;
                    }
                    if (providerErrorStatus != 0 && (recognizedKind || extensionKind == 0)) {
                        int sev = transientSeverityForStatus(providerErrorStatus);
                        if (sev >= 0) {
                            state.recordTransient(sev, transientReasonForStatus(providerErrorStatus),
                                    transientMessageForStatus(providerErrorStatus));
                        } else if (recognizedKind && providerErrorStatus != 200) {
                            state.sawKindUnavailable = true;
                        }
                    }

                    for (ProtoReader.Slice entrySlice : entrySlices) {
                        totalEntries++;
                        ParsedExtensionEntry entry = parseExtensionEntry(entrySlice);
                        boolean typeCompatible = isTypeUrlCompatible(extensionKind, entry.typeUrl);
                        diag.accept("entry kind=" + extensionKind + " status=" + entry.statusCode
                                + " attribution=" + (requestedUri.equals(entry.entityUri) ? "match"
                                : (entry.entityUri.isEmpty() ? "missing" : "mismatch"))
                                + " any=" + entry.hasAny
                                + " type=" + sanitizeTypeUrlForDiagnostic(entry.typeUrl)
                                + " recognized=" + typeCompatible
                                + " valueBytes=" + (entry.hasValue && entry.valueSlice != null
                                ? entry.valueSlice.length() : -1));
                        if (entry.statusCode == 429) {
                            sawRateLimit = true;
                        }
                        if (entry.entityUri == null || entry.entityUri.isEmpty()) {
                            missingUriEntries++;
                            continue;
                        }
                        if (!requestedUri.equals(entry.entityUri)) {
                            wrongUriEntries++;
                            continue;
                        }
                        state.matchedEntries++;
                        decodeExtensionEntryIntoState(extensionKind, entry, requestedUri, state, diag);
                    }
                } else {
                    outer.skipField(wireType);
                }
            }

            return resolveEntityState(requestedUri, state, sawKnownTopField, sawRateLimit,
                    totalEntries, missingUriEntries, wrongUriEntries);
        } catch (ProtoFormatException e) {
            return LookupResult.unsupported(requestedUri, "malformed_payload",
                    "Could not decode Spotify song credits payload.", sawRateLimit);
        }
    }

    /**
     * Decodes a multi-track {@code BatchedExtensionResponse} payload into per-recording results
     * attributed strictly by {@code entity_uri}. Unrequested or malformed entries never cross-contaminate
     * valid peers, and missing entries remain non-cacheable {@code entry_missing}.
     */
    public static BatchDecodeResult decodeExtendedMetadataBatchResponse(byte[] bytes, List<String> requestedUris) {
        return decodeExtendedMetadataBatchResponse(bytes, requestedUris, ignored -> {});
    }

    static BatchDecodeResult decodeExtendedMetadataBatchResponse(
            byte[] bytes,
            List<String> requestedUris,
            Consumer<String> diagnostic
    ) {
        Consumer<String> diag = diagnostic == null ? ignored -> {} : diagnostic;
        if (requestedUris == null || requestedUris.isEmpty()) {
            throw new IllegalArgumentException("Expected at least 1 requested track URI");
        }
        Set<String> uniqueRequested = new LinkedHashSet<>();
        for (String uri : requestedUris) {
            uniqueRequested.add(uri == null ? "" : uri);
        }
        if (uniqueRequested.size() > MAX_BATCH_TRACKS) {
            throw new IllegalArgumentException("Batch accepts at most " + MAX_BATCH_TRACKS + " unique tracks");
        }

        Map<String, LookupResult> orderedResults = new LinkedHashMap<>();
        Map<String, EntityDecodeState> statesByUri = new LinkedHashMap<>();
        for (String uri : uniqueRequested) {
            if (!isValidTrackUri(uri)) {
                orderedResults.put(uri, LookupResult.unsupported(uri, "invalid_uri",
                        "Credits are only available for Spotify tracks."));
            } else {
                statesByUri.put(uri, new EntityDecodeState());
                orderedResults.put(uri, null);
            }
        }
        if (statesByUri.isEmpty()) {
            return new BatchDecodeResult(orderedResults, false, 0, 0, false);
        }
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_PROTOBUF_BYTES) {
            for (String uri : statesByUri.keySet()) {
                orderedResults.put(uri, LookupResult.unsupported(uri, "malformed_payload",
                        bytes == null || bytes.length == 0 ? "Empty credits response." : "Credits response exceeded size limit."));
            }
            return new BatchDecodeResult(orderedResults, false, 0, 0, false);
        }

        boolean sawRateLimit = false;
        boolean sawKnownTopField = false;
        int totalEntries = 0;
        int matchedEntities = 0;
        int arrayTransientSeverity = -1;
        String arrayTransientReason = null;
        String arrayTransientMessage = null;
        boolean arraySawKindUnavailable = false;
        boolean sawCorruptEntrySlice = false;

        try {
            ProtoReader outer = new ProtoReader(bytes, 0, bytes.length, 0);
            while (outer.hasRemaining()) {
                int tag = outer.readTag();
                int fieldNumber = tag >>> 3;
                int wireType = tag & 7;
                if (fieldNumber == 1) {
                    if (wireType != 2) throw new ProtoFormatException("Invalid header wire type");
                    sawKnownTopField = true;
                    outer.skipField(wireType);
                } else if (fieldNumber == 2) {
                    if (wireType != 2) throw new ProtoFormatException("Invalid array wire type");
                    sawKnownTopField = true;
                    ProtoReader arrayReader = outer.readSubMessage();
                    int extensionKind = 0;
                    int providerErrorStatus = 0;
                    List<ProtoReader.Slice> entrySlices = new ArrayList<>();
                    while (arrayReader.hasRemaining()) {
                        int aTag = arrayReader.readTag();
                        int aField = aTag >>> 3;
                        int aWire = aTag & 7;
                        if (aField == 1) {
                            if (aWire != 2) throw new ProtoFormatException("Invalid extension_array header wire type");
                            ProtoReader arrayHeader = arrayReader.readSubMessage();
                            while (arrayHeader.hasRemaining()) {
                                int hTag = arrayHeader.readTag();
                                int hField = hTag >>> 3;
                                int hWire = hTag & 7;
                                if (hField == 1) {
                                    if (hWire != 0) throw new ProtoFormatException("Invalid provider_error_status wire type");
                                    providerErrorStatus = arrayHeader.readVarint32();
                                } else {
                                    arrayHeader.skipField(hWire);
                                }
                            }
                        } else if (aField == 2) {
                            if (aWire != 0) throw new ProtoFormatException("Invalid extension_kind wire type");
                            extensionKind = arrayReader.readVarint32();
                        } else if (aField == 3) {
                            if (aWire != 2) throw new ProtoFormatException("Invalid extension_data wire type");
                            entrySlices.add(arrayReader.readLengthDelimitedSlice());
                        } else {
                            arrayReader.skipField(aWire);
                        }
                    }

                    boolean recognizedKind = priorityForKind(extensionKind) >= 0;
                    diag.accept("batch array kind=" + extensionKind + " providerStatus=" + providerErrorStatus
                            + " entries=" + entrySlices.size());
                    if (providerErrorStatus == 429) {
                        sawRateLimit = true;
                    }
                    if (providerErrorStatus != 0 && (recognizedKind || extensionKind == 0)) {
                        int sev = transientSeverityForStatus(providerErrorStatus);
                        if (sev >= 0 && sev > arrayTransientSeverity) {
                            arrayTransientSeverity = sev;
                            arrayTransientReason = transientReasonForStatus(providerErrorStatus);
                            arrayTransientMessage = transientMessageForStatus(providerErrorStatus);
                        } else if (recognizedKind && providerErrorStatus != 200) {
                            arraySawKindUnavailable = true;
                        }
                    }

                    for (ProtoReader.Slice entrySlice : entrySlices) {
                        totalEntries++;
                        try {
                            ParsedExtensionEntry entry = parseExtensionEntry(entrySlice);
                            boolean matched = entry.entityUri != null && !entry.entityUri.isEmpty()
                                    && statesByUri.containsKey(entry.entityUri);
                            diag.accept("batch entry kind=" + extensionKind + " status=" + entry.statusCode
                                    + " attribution=" + (matched ? "match"
                                    : (entry.entityUri == null || entry.entityUri.isEmpty() ? "missing" : "unrequested"))
                                    + " any=" + entry.hasAny
                                    + " type=" + sanitizeTypeUrlForDiagnostic(entry.typeUrl)
                                    + " valueBytes=" + (entry.hasValue && entry.valueSlice != null
                                    ? entry.valueSlice.length() : -1));
                            if (entry.statusCode == 429) {
                                sawRateLimit = true;
                            }
                            if (!matched) {
                                continue;
                            }
                            EntityDecodeState state = statesByUri.get(entry.entityUri);
                            if (state.matchedEntries == 0) {
                                matchedEntities++;
                            }
                            state.matchedEntries++;
                            decodeExtensionEntryIntoState(extensionKind, entry, entry.entityUri, state, diag);
                        } catch (ProtoFormatException corruptEntry) {
                            sawCorruptEntrySlice = true;
                            diag.accept("batch entry kind=" + extensionKind + " error=malformed_entry");
                        }
                    }
                } else {
                    outer.skipField(wireType);
                }
            }

            boolean batchRejected = statesByUri.size() > 1
                    && matchedEntities == 0
                    && sawKnownTopField
                    && arrayTransientReason == null
                    && !sawCorruptEntrySlice;

            for (Map.Entry<String, EntityDecodeState> entry : statesByUri.entrySet()) {
                String uri = entry.getKey();
                EntityDecodeState state = entry.getValue();
                if (arrayTransientSeverity > state.transientSeverity && state.bestLoadedData == null) {
                    state.recordTransient(arrayTransientSeverity, arrayTransientReason, arrayTransientMessage);
                }
                if (state.matchedEntries == 0 && state.transientReason == null) {
                    if (!sawKnownTopField) {
                        orderedResults.put(uri, LookupResult.unsupported(uri, "unrecognized_schema",
                                "Spotify returned an unrecognized metadata payload.", sawRateLimit));
                    } else if (sawCorruptEntrySlice) {
                        orderedResults.put(uri, LookupResult.unsupported(uri, "malformed_payload",
                                "Batch credits response contained a malformed entry.", sawRateLimit));
                    } else if (batchRejected) {
                        orderedResults.put(uri, LookupResult.unsupported(uri, "batch_rejected",
                                "Spotify did not accept multi-track batch credits.", sawRateLimit));
                    } else if (arraySawKindUnavailable) {
                        orderedResults.put(uri, LookupResult.unsupported(uri, "kind_unavailable",
                                "Song credits metadata extension is unavailable for this track.", sawRateLimit));
                    } else {
                        orderedResults.put(uri, LookupResult.unsupported(uri, "entry_missing",
                                "Batch credits response omitted this track.", sawRateLimit));
                    }
                } else {
                    orderedResults.put(uri, resolveEntityState(
                            uri, state, sawKnownTopField, sawRateLimit, totalEntries, 0, 0));
                }
            }
            return new BatchDecodeResult(orderedResults, sawRateLimit, matchedEntities, totalEntries, batchRejected);
        } catch (ProtoFormatException e) {
            for (String uri : statesByUri.keySet()) {
                orderedResults.put(uri, LookupResult.unsupported(uri, "malformed_payload",
                        "Could not decode Spotify song credits payload.", sawRateLimit));
            }
            return new BatchDecodeResult(orderedResults, sawRateLimit, matchedEntities, totalEntries, false);
        }
    }

    /**
     * Decodes Spotify's legacy JSON fallback endpoint
     * ({@code /track-credits-view/v0/experimental/{trackId}/credits}) with strict track URI matching.
     */
    public static LookupResult decodeTrackCreditsViewJson(String json, String requestedUri) {
        if (!isValidTrackUri(requestedUri)) {
            return LookupResult.unsupported(requestedUri, "invalid_uri", "Credits are only available for Spotify tracks.");
        }
        if (json == null || json.isBlank()) {
            return LookupResult.unsupported(requestedUri, "malformed_payload", "Empty credits JSON response.");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            return LookupResult.unsupported(requestedUri, "malformed_payload", "Credits JSON response exceeded size limit.");
        }
        final JsonElement rootElement;
        try {
            rootElement = JsonParser.parseString(json);
        } catch (RuntimeException e) {
            return LookupResult.unsupported(requestedUri, "malformed_payload", "Malformed credits JSON response.");
        }
        if (rootElement == null || !rootElement.isJsonObject()) {
            return LookupResult.unsupported(requestedUri, "malformed_payload", "Credits JSON root must be an object.");
        }
        JsonObject root = rootElement.getAsJsonObject();

        String trackUri = readStrictString(root, "trackUri");
        if (trackUri == null || !requestedUri.equals(trackUri)) {
            return LookupResult.unsupported(requestedUri, "uri_mismatch",
                    "Credits response did not match the requested song.");
        }

        if (!root.has("roleCredits") || !root.get("roleCredits").isJsonArray()) {
            return LookupResult.unsupported(requestedUri, "malformed_payload",
                    "Credits JSON response is missing roleCredits array.");
        }

        Map<String, List<Contributor>> groupsByKey = new LinkedHashMap<>();
        Map<String, String> groupTitlesByKey = new LinkedHashMap<>();
        JsonArray roleCredits = root.getAsJsonArray("roleCredits");
        for (JsonElement roleEl : roleCredits) {
            if (roleEl == null || !roleEl.isJsonObject()) {
                return LookupResult.unsupported(requestedUri, "malformed_payload",
                        "Invalid roleCredits entry in credits JSON.");
            }
            JsonObject roleObj = roleEl.getAsJsonObject();
            String roleTitle = readOptionalString(roleObj, "roleTitle");
            String groupTitle = (roleTitle == null || roleTitle.trim().isEmpty()) ? "Contributors" : roleTitle.trim();
            if (!roleObj.has("artists") || roleObj.get("artists").isJsonNull() || !roleObj.get("artists").isJsonArray()) {
                return LookupResult.unsupported(requestedUri, "malformed_payload",
                        "Incomplete roleCredits entry: missing artists array in credits JSON.");
            }
            JsonArray artists = roleObj.getAsJsonArray("artists");
            if (artists.size() == 0) {
                return LookupResult.unsupported(requestedUri, "malformed_payload",
                        "Incomplete roleCredits entry: empty artists array in credits JSON.");
            }
            for (JsonElement artistEl : artists) {
                if (artistEl == null || !artistEl.isJsonObject()) {
                    return LookupResult.unsupported(requestedUri, "malformed_payload",
                            "Invalid artist entry in credits JSON.");
                }
                JsonObject artistObj = artistEl.getAsJsonObject();
                String name = readStrictString(artistObj, "name");
                if (name == null || name.trim().isEmpty()) {
                    return LookupResult.unsupported(requestedUri, "malformed_payload",
                            "Invalid contributor row missing name in credits JSON.");
                }
                String rawUri = readOptionalString(artistObj, "uri");
                String normalizedArtistUri = normalizeArtistUri(rawUri);
                List<String> subroles = new ArrayList<>();
                if (artistObj.has("subroles") && !artistObj.get("subroles").isJsonNull()) {
                    if (!artistObj.get("subroles").isJsonArray()) {
                        return LookupResult.unsupported(requestedUri, "malformed_payload",
                                "Invalid subroles array in credits JSON.");
                    }
                    for (JsonElement subEl : artistObj.getAsJsonArray("subroles")) {
                        if (subEl == null || !subEl.isJsonPrimitive() || !subEl.getAsJsonPrimitive().isString()) {
                            return LookupResult.unsupported(requestedUri, "malformed_payload",
                                    "Invalid subrole entry in credits JSON.");
                        }
                        String sub = subEl.getAsString().trim();
                        if (!sub.isEmpty()) {
                            subroles.add(sub);
                        }
                    }
                }
                Contributor contributor = new Contributor(
                        name,
                        normalizedArtistUri,
                        normalizedArtistUri != null,
                        subroles
                );
                addGroupedContributor(groupsByKey, groupTitlesByKey, groupTitle, contributor);
            }
        }

        List<String> sources = new ArrayList<>();
        if (root.has("sourceNames") && !root.get("sourceNames").isJsonNull()) {
            if (!root.get("sourceNames").isJsonArray()) {
                return LookupResult.unsupported(requestedUri, "malformed_payload",
                        "Invalid sourceNames array in credits JSON.");
            }
            for (JsonElement srcEl : root.getAsJsonArray("sourceNames")) {
                if (srcEl == null || !srcEl.isJsonPrimitive() || !srcEl.getAsJsonPrimitive().isString()) {
                    return LookupResult.unsupported(requestedUri, "malformed_payload",
                            "Invalid sourceNames entry in credits JSON.");
                }
                String source = srcEl.getAsString().trim();
                if (!source.isEmpty()) {
                    sources.add(source);
                }
            }
        }

        List<RoleGroup> roleGroups = buildRoleGroups(groupsByKey, groupTitlesByKey);
        CreditsData data = new CreditsData(requestedUri, roleGroups, sources, PROVIDER_TRACK_CREDITS_VIEW);
        if (data.isEmpty()) {
            if (roleCredits.size() > 0) {
                return LookupResult.unsupported(requestedUri, "malformed_payload",
                        "Credits JSON response contained incomplete roles.");
            }
            return LookupResult.confirmedEmpty(requestedUri);
        }
        return LookupResult.loaded(requestedUri, data);
    }

    /**
     * Bounded LRU cache keyed strictly by exact {@code spotify:track:<22>} recording URI.
     */
    public static final class CreditsCache {
        private final int maxEntries;
        private final LinkedHashMap<String, CacheEntry> entries;

        private static final class CacheEntry {
            final LookupResult result;
            final long expiresAtMs;

            CacheEntry(LookupResult result, long expiresAtMs) {
                this.result = result;
                this.expiresAtMs = expiresAtMs;
            }
        }

        public CreditsCache() {
            this(128);
        }

        public CreditsCache(int maxEntries) {
            this.maxEntries = Math.max(1, maxEntries);
            this.entries = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > CreditsCache.this.maxEntries;
                }
            };
        }

        public synchronized LookupResult get(String recordingUri, long nowMs) {
            if (!isValidTrackUri(recordingUri)) return null;
            CacheEntry entry = entries.get(recordingUri);
            if (entry == null) return null;
            if (nowMs >= entry.expiresAtMs) {
                entries.remove(recordingUri);
                return null;
            }
            return entry.result.withFromCache(true);
        }

        public synchronized void put(LookupResult result, long nowMs) {
            if (result == null || !result.isCacheable()) return;
            long ttlMs = 0L;
            if (result.status == Status.LOADED) {
                ttlMs = TTL_LOADED_MS;
            } else if (result.status == Status.CONFIRMED_EMPTY) {
                ttlMs = TTL_CONFIRMED_EMPTY_MS;
            } else if (result.status == Status.UNSUPPORTED) {
                ttlMs = TTL_UNSUPPORTED_MS;
            }
            if (ttlMs <= 0L) return;
            entries.put(result.recordingUri, new CacheEntry(result.forCacheStorage(), nowMs + ttlMs));
        }

        public synchronized void invalidate(String recordingUri) {
            if (recordingUri != null) {
                entries.remove(recordingUri);
            }
        }

        public synchronized void clear() {
            entries.clear();
        }

        public synchronized int size() {
            return entries.size();
        }
    }

    public static final class RequestToken {
        public final long generation;
        public final String recordingUri;

        RequestToken(long generation, String recordingUri) {
            this.generation = generation;
            this.recordingUri = recordingUri;
        }
    }

    /**
     * Cancellable session, playback revision tracker, and stale-response guard for an open credits view.
     */
    public static final class CreditsSession {
        public static final class PlaybackNotification {
            public final long playbackRevision;
            public final String activeTrackUri;
            public final boolean showBanner;

            PlaybackNotification(long playbackRevision, String activeTrackUri, boolean showBanner) {
                this.playbackRevision = playbackRevision;
                this.activeTrackUri = activeTrackUri;
                this.showBanner = showBanner;
            }
        }

        public static final class LoadCurrentDecision {
            public final boolean allowed;
            public final String targetTrackUri;
            public final long currentRevision;
            public final String currentActiveUri;
            public final boolean showBanner;

            LoadCurrentDecision(
                    boolean allowed,
                    String targetTrackUri,
                    long currentRevision,
                    String currentActiveUri,
                    boolean showBanner
            ) {
                this.allowed = allowed;
                this.targetTrackUri = targetTrackUri;
                this.currentRevision = currentRevision;
                this.currentActiveUri = currentActiveUri;
                this.showBanner = showBanner;
            }
        }

        private String boundRecordingUri;
        private final boolean followCurrentTrack;
        private String latestActiveTrackUri;
        private long playbackRevision;
        private boolean awaitingContentForBoundTrack;
        private boolean closed;
        private long generation;
        private Runnable cancelInFlight;

        public CreditsSession(String initialRecordingUri, boolean followCurrentTrack) {
            this(initialRecordingUri, followCurrentTrack ? initialRecordingUri : null, followCurrentTrack);
        }

        public CreditsSession(String initialRecordingUri, String initialActiveTrackUri, boolean followCurrentTrack) {
            this.boundRecordingUri = initialRecordingUri;
            this.latestActiveTrackUri = initialActiveTrackUri;
            this.followCurrentTrack = followCurrentTrack;
        }

        public synchronized String getBoundRecordingUri() {
            return boundRecordingUri;
        }

        public synchronized String getLatestActiveTrackUri() {
            return latestActiveTrackUri;
        }

        public synchronized long getPlaybackRevision() {
            return playbackRevision;
        }

        public synchronized boolean isFollowCurrentTrack() {
            return followCurrentTrack;
        }

        public synchronized boolean isClosed() {
            return closed;
        }

        public RequestToken beginRequest(String recordingUri) {
            Runnable toCancel;
            RequestToken token;
            synchronized (this) {
                if (closed) {
                    return new RequestToken(-1L, recordingUri);
                }
                toCancel = cancelInFlight;
                cancelInFlight = null;
                generation++;
                boundRecordingUri = recordingUri;
                awaitingContentForBoundTrack = true;
                token = new RequestToken(generation, recordingUri);
            }
            runCancelSafely(toCancel);
            return token;
        }

        public void attachCancellation(RequestToken token, Runnable cancelAction) {
            if (cancelAction == null) return;
            Runnable toCancelImmediately = null;
            synchronized (this) {
                if (isCurrentLocked(token)) {
                    if (cancelInFlight != null && cancelInFlight != cancelAction) {
                        toCancelImmediately = cancelInFlight;
                    }
                    cancelInFlight = cancelAction;
                } else {
                    toCancelImmediately = cancelAction;
                }
            }
            runCancelSafely(toCancelImmediately);
        }

        public synchronized boolean isCurrent(RequestToken token) {
            return isCurrentLocked(token);
        }

        public synchronized boolean markResultDelivered(RequestToken token) {
            if (!isCurrentLocked(token)) {
                return false;
            }
            awaitingContentForBoundTrack = false;
            cancelInFlight = null;
            return true;
        }

        private boolean isCurrentLocked(RequestToken token) {
            return token != null
                    && !closed
                    && token.generation > 0L
                    && token.generation == generation
                    && Objects.equals(boundRecordingUri, token.recordingUri);
        }

        /**
         * Records a playback track change, tracks the latest active URI separately from the
         * displayed recording, advances {@code playbackRevision}, and cancels any in-flight request
         * when following current playback (including {@code A -> B -> A} before UI rendering).
         */
        public PlaybackNotification onPlaybackTrackUpdated(String newTrackUri) {
            Runnable toCancel = null;
            PlaybackNotification notification = null;
            synchronized (this) {
                if (closed) {
                    return null;
                }
                if (Objects.equals(latestActiveTrackUri, newTrackUri)) {
                    return null;
                }
                latestActiveTrackUri = newTrackUri;
                playbackRevision++;
                if (followCurrentTrack) {
                    generation++;
                    toCancel = cancelInFlight;
                    cancelInFlight = null;
                    boolean showBanner = !Objects.equals(boundRecordingUri, newTrackUri) || awaitingContentForBoundTrack;
                    notification = new PlaybackNotification(playbackRevision, newTrackUri, showBanner);
                }
            }
            runCancelSafely(toCancel);
            return notification;
        }

        public boolean onActiveTrackChanged(String newTrackUri) {
            PlaybackNotification notification = onPlaybackTrackUpdated(newTrackUri);
            return notification != null && notification.showBanner;
        }

        public synchronized boolean isBannerUpdateCurrent(long expectedRevision) {
            return !closed && followCurrentTrack && expectedRevision == playbackRevision;
        }

        /**
         * Revalidates live playback at the moment the user taps "Load current song" so a stale
         * button or ended track can never initiate an obsolete lookup.
         */
        public LoadCurrentDecision revalidateLoadCurrentSong(
                long buttonRevision,
                String buttonTrackUri,
                String liveActiveTrackUri
        ) {
            Runnable toCancel = null;
            LoadCurrentDecision decision;
            synchronized (this) {
                if (closed || !followCurrentTrack) {
                    return new LoadCurrentDecision(false, null, playbackRevision, latestActiveTrackUri, false);
                }
                if (!Objects.equals(latestActiveTrackUri, liveActiveTrackUri)) {
                    latestActiveTrackUri = liveActiveTrackUri;
                    playbackRevision++;
                    generation++;
                    toCancel = cancelInFlight;
                    cancelInFlight = null;
                }
                boolean validLiveTrack = isValidTrackUri(liveActiveTrackUri);
                boolean matchesButton = buttonRevision == playbackRevision
                        && Objects.equals(buttonTrackUri, liveActiveTrackUri);
                if (validLiveTrack && matchesButton) {
                    decision = new LoadCurrentDecision(true, liveActiveTrackUri, playbackRevision, liveActiveTrackUri, false);
                } else {
                    boolean showBanner = !Objects.equals(boundRecordingUri, latestActiveTrackUri)
                            || awaitingContentForBoundTrack;
                    decision = new LoadCurrentDecision(false, null, playbackRevision, latestActiveTrackUri, showBanner);
                }
            }
            runCancelSafely(toCancel);
            return decision;
        }

        public void close() {
            Runnable toCancel;
            synchronized (this) {
                closed = true;
                generation++;
                playbackRevision++;
                toCancel = cancelInFlight;
                cancelInFlight = null;
            }
            runCancelSafely(toCancel);
        }

        private static void runCancelSafely(Runnable action) {
            if (action == null) return;
            try {
                action.run();
            } catch (Throwable ignored) {
                // Cancellation hooks must never crash UI or background callers.
            }
        }
    }

    // ---- Internal protobuf parsing & encoding helpers ----

    private static int priorityForKind(int kind) {
        return switch (kind) {
            case EXT_SONGDNA_CREDITS -> 4;
            case EXT_CREDITS_V2_TRAIT -> 3;
            case EXT_CREDITS_TRAIT -> 2;
            case EXT_TRACK_EXTENDED_CREDITS -> 1;
            default -> -1;
        };
    }

    static String sanitizeTypeUrlForDiagnostic(String typeUrl) {
        if (typeUrl == null || typeUrl.isEmpty()) {
            return "missing";
        }
        if (typeUrl.startsWith(TYPE_URL_PREFIX)) {
            String fullMessageName = typeUrl.substring(TYPE_URL_PREFIX.length());
            if (ALLOWED_DIAGNOSTIC_MESSAGE_NAMES.contains(fullMessageName)) {
                return typeUrl;
            }
        }
        return "redacted";
    }

    private static boolean isTypeUrlCompatible(int kind, String typeUrl) {
        if (typeUrl == null || !typeUrl.startsWith(TYPE_URL_PREFIX)) {
            return false;
        }
        String fullMessageName = typeUrl.substring(TYPE_URL_PREFIX.length());
        if (fullMessageName.isEmpty() || fullMessageName.indexOf('/') >= 0) {
            return false;
        }
        return switch (kind) {
            case EXT_SONGDNA_CREDITS -> SONGDNA_FULL_MESSAGE_NAMES.contains(fullMessageName);
            case EXT_CREDITS_V2_TRAIT, EXT_CREDITS_TRAIT -> CREDITS_TRAIT_FULL_MESSAGE_NAMES.contains(fullMessageName);
            case EXT_TRACK_EXTENDED_CREDITS -> EXTENDED_CREDITS_FULL_MESSAGE_NAMES.contains(fullMessageName);
            default -> false;
        };
    }

    private static final class ParsedExtensionEntry {
        int statusCode;
        String entityUri = "";
        boolean hasAny;
        String typeUrl = "";
        boolean hasValue;
        ProtoReader.Slice valueSlice;
    }

    private static final class ParsedExtensionPayload {
        final CreditsData data;
        final boolean hadIncompleteOrUnknownContent;

        ParsedExtensionPayload(CreditsData data, boolean hadIncompleteOrUnknownContent) {
            this.data = data;
            this.hadIncompleteOrUnknownContent = hadIncompleteOrUnknownContent;
        }
    }

    private static ParsedExtensionEntry parseExtensionEntry(ProtoReader.Slice slice) throws ProtoFormatException {
        ParsedExtensionEntry entry = new ParsedExtensionEntry();
        ProtoReader reader = slice.reader();
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1) {
                if (wire != 2) throw new ProtoFormatException("Invalid entry header wire type");
                ProtoReader header = reader.readSubMessage();
                while (header.hasRemaining()) {
                    int hTag = header.readTag();
                    int hField = hTag >>> 3;
                    int hWire = hTag & 7;
                    if (hField == 1) {
                        if (hWire != 0) throw new ProtoFormatException("Invalid status_code wire type");
                        entry.statusCode = header.readVarint32();
                    } else {
                        header.skipField(hWire);
                    }
                }
            } else if (field == 2) {
                if (wire != 2) throw new ProtoFormatException("Invalid entity_uri wire type");
                entry.entityUri = reader.readString();
            } else if (field == 3) {
                if (wire != 2) throw new ProtoFormatException("Invalid Any wire type");
                entry.hasAny = true;
                ProtoReader any = reader.readSubMessage();
                while (any.hasRemaining()) {
                    int anyTag = any.readTag();
                    int anyField = anyTag >>> 3;
                    int anyWire = anyTag & 7;
                    if (anyField == 1) {
                        if (anyWire != 2) throw new ProtoFormatException("Invalid Any.type_url wire type");
                        entry.typeUrl = any.readString();
                    } else if (anyField == 2) {
                        if (anyWire != 2) throw new ProtoFormatException("Invalid Any.value wire type");
                        entry.hasValue = true;
                        entry.valueSlice = any.readLengthDelimitedSlice();
                    } else {
                        any.skipField(anyWire);
                    }
                }
            } else {
                reader.skipField(wire);
            }
        }
        return entry;
    }

    private static ParsedExtensionPayload parseRecognizedExtension(int kind, ProtoReader.Slice slice, String requestedUri)
            throws ProtoFormatException {
        return switch (kind) {
            case EXT_SONGDNA_CREDITS -> parseSongDnaCredits(slice, requestedUri);
            case EXT_CREDITS_V2_TRAIT -> parseCreditsTrait(slice, requestedUri, PROVIDER_CREDITS_V2_TRAIT);
            case EXT_CREDITS_TRAIT -> parseCreditsTrait(slice, requestedUri, PROVIDER_CREDITS_TRAIT);
            case EXT_TRACK_EXTENDED_CREDITS -> parseExtendedCredits(slice, requestedUri);
            default -> throw new ProtoFormatException("Unexpected extension kind");
        };
    }

    private static ParsedExtensionPayload parseSongDnaCredits(ProtoReader.Slice slice, String requestedUri)
            throws ProtoFormatException {
        ProtoReader reader = slice.reader();
        Map<String, List<Contributor>> groupsByKey = new LinkedHashMap<>();
        Map<String, String> groupTitlesByKey = new LinkedHashMap<>();
        List<String> primarySources = new ArrayList<>();
        List<String> secondarySources = new ArrayList<>();
        boolean hadIncompleteOrUnknown = false;

        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1) {
                if (wire != 2) throw new ProtoFormatException("Invalid SongDNA contributor wire type");
                ProtoReader cReader = reader.readSubMessage();
                String uri = "";
                String name = "";
                String roleName = "";
                List<String> roleGroupNames = new ArrayList<>();
                boolean isSongwriter = false;

                while (cReader.hasRemaining()) {
                    int cTag = cReader.readTag();
                    int cField = cTag >>> 3;
                    int cWire = cTag & 7;
                    if (cField == 1) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid SongDNA uri wire type");
                        uri = cReader.readString();
                    } else if (cField == 2) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid SongDNA name wire type");
                        name = cReader.readString();
                    } else if (cField == 3) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid SongDNA role wire type");
                        ProtoReader rReader = cReader.readSubMessage();
                        while (rReader.hasRemaining()) {
                            int rTag = rReader.readTag();
                            int rField = rTag >>> 3;
                            int rWire = rTag & 7;
                            if (rField == 1) {
                                if (rWire != 2) throw new ProtoFormatException("Invalid SongDNA role.name wire type");
                                roleName = rReader.readString();
                            } else if (rField == 2) {
                                if (rWire != 2) throw new ProtoFormatException("Invalid SongDNA role.groups wire type");
                                ProtoReader gReader = rReader.readSubMessage();
                                while (gReader.hasRemaining()) {
                                    int gTag = gReader.readTag();
                                    int gField = gTag >>> 3;
                                    int gWire = gTag & 7;
                                    if (gField == 1) {
                                        if (gWire != 2) throw new ProtoFormatException("Invalid SongDNA group.name wire type");
                                        String gn = gReader.readString().trim();
                                        if (!gn.isEmpty()) roleGroupNames.add(gn);
                                    } else {
                                        hadIncompleteOrUnknown = true;
                                        gReader.skipField(gWire);
                                    }
                                }
                            } else {
                                hadIncompleteOrUnknown = true;
                                rReader.skipField(rWire);
                            }
                        }
                    } else if (cField == 4) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid SongDNA source wire type");
                        ProtoReader sReader = cReader.readSubMessage();
                        String srcName = "";
                        boolean isPrimary = false;
                        while (sReader.hasRemaining()) {
                            int sTag = sReader.readTag();
                            int sField = sTag >>> 3;
                            int sWire = sTag & 7;
                            if (sField == 1) {
                                if (sWire != 2) throw new ProtoFormatException("Invalid SongDNA source.name wire type");
                                srcName = sReader.readString().trim();
                            } else if (sField == 2) {
                                if (sWire != 0) throw new ProtoFormatException("Invalid SongDNA source.is_primary wire type");
                                isPrimary = sReader.readVarint64() != 0L;
                            } else {
                                hadIncompleteOrUnknown = true;
                                sReader.skipField(sWire);
                            }
                        }
                        if (!srcName.isEmpty()) {
                            if (isPrimary) primarySources.add(srcName);
                            else secondarySources.add(srcName);
                        } else {
                            hadIncompleteOrUnknown = true;
                        }
                    } else if (cField == 5) {
                        if (cWire != 0) throw new ProtoFormatException("Invalid SongDNA is_songwriter wire type");
                        isSongwriter = cReader.readVarint64() != 0L;
                    } else {
                        hadIncompleteOrUnknown = true;
                        cReader.skipField(cWire);
                    }
                }

                String trimmedName = name.trim();
                if (trimmedName.isEmpty()) {
                    hadIncompleteOrUnknown = true;
                    continue;
                }
                String trimmedRole = roleName.trim();
                String normalizedArtistUri = normalizeArtistUri(uri);

                if (!roleGroupNames.isEmpty()) {
                    Set<String> seenGroups = new LinkedHashSet<>();
                    for (String groupName : roleGroupNames) {
                        String key = groupName.toLowerCase(Locale.ROOT);
                        if (!seenGroups.add(key)) continue;
                        List<String> subroles = (!trimmedRole.isEmpty() && !trimmedRole.equalsIgnoreCase(groupName))
                                ? Collections.singletonList(trimmedRole)
                                : Collections.emptyList();
                        Contributor contributor = new Contributor(
                                trimmedName,
                                normalizedArtistUri,
                                normalizedArtistUri != null,
                                subroles,
                                isSongwriter
                        );
                        addGroupedContributor(groupsByKey, groupTitlesByKey, groupName, contributor);
                    }
                } else {
                    String groupName = !trimmedRole.isEmpty()
                            ? trimmedRole
                            : (isSongwriter ? "Written by" : "Contributors");
                    Contributor contributor = new Contributor(
                            trimmedName,
                            normalizedArtistUri,
                            normalizedArtistUri != null,
                            Collections.emptyList(),
                            isSongwriter
                    );
                    addGroupedContributor(groupsByKey, groupTitlesByKey, groupName, contributor);
                }
            } else {
                hadIncompleteOrUnknown = true;
                reader.skipField(wire);
            }
        }

        List<String> allSources = new ArrayList<>(primarySources);
        allSources.addAll(secondarySources);
        return new ParsedExtensionPayload(new CreditsData(
                requestedUri,
                buildRoleGroups(groupsByKey, groupTitlesByKey),
                allSources,
                PROVIDER_SONGDNA_CREDITS
        ), hadIncompleteOrUnknown);
    }

    private static ParsedExtensionPayload parseCreditsTrait(ProtoReader.Slice slice, String requestedUri, String providerKind)
            throws ProtoFormatException {
        ProtoReader reader = slice.reader();
        Map<String, List<Contributor>> groupsByKey = new LinkedHashMap<>();
        Map<String, String> groupTitlesByKey = new LinkedHashMap<>();
        List<String> sources = new ArrayList<>();
        boolean hadIncompleteOrUnknown = false;

        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1) {
                if (wire != 2) throw new ProtoFormatException("Invalid CreditsTrait contributor wire type");
                ProtoReader cReader = reader.readSubMessage();
                String name = "";
                String role = "";
                String uri = "";
                String roleGroupName = "";

                while (cReader.hasRemaining()) {
                    int cTag = cReader.readTag();
                    int cField = cTag >>> 3;
                    int cWire = cTag & 7;
                    if (cField == 1) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid CreditsTrait name wire type");
                        name = cReader.readString();
                    } else if (cField == 2) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid CreditsTrait role wire type");
                        role = cReader.readString();
                    } else if (cField == 3) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid CreditsTrait uri wire type");
                        uri = cReader.readString();
                    } else if (cField == 6) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid CreditsTrait role_group wire type");
                        ProtoReader gReader = cReader.readSubMessage();
                        while (gReader.hasRemaining()) {
                            int gTag = gReader.readTag();
                            int gField = gTag >>> 3;
                            int gWire = gTag & 7;
                            if (gField == 1) {
                                if (gWire != 2) throw new ProtoFormatException("Invalid CreditsTrait role_group.name wire type");
                                roleGroupName = gReader.readString();
                            } else {
                                hadIncompleteOrUnknown = true;
                                gReader.skipField(gWire);
                            }
                        }
                    } else if (cField == 4 || cField == 5 || cField == 7) {
                        // DEX-verified CreditsTrait.Contributor fields: reference (4), url (5), ai_attribution (7).
                        cReader.skipField(cWire);
                    } else {
                        hadIncompleteOrUnknown = true;
                        cReader.skipField(cWire);
                    }
                }

                String trimmedName = name.trim();
                if (trimmedName.isEmpty()) {
                    hadIncompleteOrUnknown = true;
                    continue;
                }
                String trimmedRole = role.trim();
                String trimmedGroup = roleGroupName.trim();
                String groupTitle = !trimmedGroup.isEmpty()
                        ? trimmedGroup
                        : (!trimmedRole.isEmpty() ? trimmedRole : "Contributors");
                List<String> subroles = (!trimmedRole.isEmpty() && !trimmedRole.equalsIgnoreCase(groupTitle))
                        ? Collections.singletonList(trimmedRole)
                        : Collections.emptyList();
                String normalizedArtistUri = normalizeArtistUri(uri);
                Contributor contributor = new Contributor(
                        trimmedName,
                        normalizedArtistUri,
                        normalizedArtistUri != null,
                        subroles
                );
                addGroupedContributor(groupsByKey, groupTitlesByKey, groupTitle, contributor);
            } else if (field == 2) {
                if (wire != 2) throw new ProtoFormatException("Invalid CreditsTrait source wire type");
                ProtoReader sReader = reader.readSubMessage();
                while (sReader.hasRemaining()) {
                    int sTag = sReader.readTag();
                    int sField = sTag >>> 3;
                    int sWire = sTag & 7;
                    if (sField == 1) {
                        if (sWire != 2) throw new ProtoFormatException("Invalid CreditsTrait source.name wire type");
                        String srcName = sReader.readString().trim();
                        if (!srcName.isEmpty()) sources.add(srcName);
                        else hadIncompleteOrUnknown = true;
                    } else {
                        hadIncompleteOrUnknown = true;
                        sReader.skipField(sWire);
                    }
                }
            } else {
                hadIncompleteOrUnknown = true;
                reader.skipField(wire);
            }
        }

        return new ParsedExtensionPayload(new CreditsData(
                requestedUri,
                buildRoleGroups(groupsByKey, groupTitlesByKey),
                sources,
                providerKind
        ), hadIncompleteOrUnknown);
    }

    private static final class RawExtendedCredit {
        final String artistUri;
        final String artistName;
        final String role;
        final int ordinal;
        final boolean hasOrdinal;
        final boolean isArtistUriLinkable;

        RawExtendedCredit(
                String artistUri,
                String artistName,
                String role,
                int ordinal,
                boolean hasOrdinal,
                boolean isArtistUriLinkable
        ) {
            this.artistUri = artistUri;
            this.artistName = artistName;
            this.role = role;
            this.ordinal = ordinal;
            this.hasOrdinal = hasOrdinal;
            this.isArtistUriLinkable = isArtistUriLinkable;
        }
    }

    private static ParsedExtensionPayload parseExtendedCredits(ProtoReader.Slice slice, String requestedUri)
            throws ProtoFormatException {
        ProtoReader reader = slice.reader();
        List<RawExtendedCredit> rawCredits = new ArrayList<>();
        boolean hadIncompleteOrUnknown = false;

        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1) {
                if (wire != 2) throw new ProtoFormatException("Invalid ExtendedCredits credit wire type");
                ProtoReader cReader = reader.readSubMessage();
                String artistUri = "";
                String artistName = "";
                String role = "";
                int ordinal = 0;
                boolean hasOrdinal = false;
                boolean isArtistUriLinkable = false;

                while (cReader.hasRemaining()) {
                    int cTag = cReader.readTag();
                    int cField = cTag >>> 3;
                    int cWire = cTag & 7;
                    if (cField == 1) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid ExtendedCredits artist_uri wire type");
                        artistUri = cReader.readString();
                    } else if (cField == 2) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid ExtendedCredits artist_name wire type");
                        artistName = cReader.readString();
                    } else if (cField == 3) {
                        if (cWire != 2) throw new ProtoFormatException("Invalid ExtendedCredits role wire type");
                        role = cReader.readString();
                    } else if (cField == 4) {
                        if (cWire != 0) throw new ProtoFormatException("Invalid ExtendedCredits ordinal wire type");
                        ordinal = cReader.readVarint32();
                        hasOrdinal = true;
                    } else if (cField == 5) {
                        if (cWire != 0) throw new ProtoFormatException("Invalid ExtendedCredits linkable wire type");
                        isArtistUriLinkable = cReader.readVarint64() != 0L;
                    } else {
                        hadIncompleteOrUnknown = true;
                        cReader.skipField(cWire);
                    }
                }
                if (!artistName.trim().isEmpty()) {
                    rawCredits.add(new RawExtendedCredit(
                            artistUri, artistName.trim(), role.trim(), ordinal, hasOrdinal, isArtistUriLinkable
                    ));
                } else {
                    hadIncompleteOrUnknown = true;
                }
            } else {
                hadIncompleteOrUnknown = true;
                reader.skipField(wire);
            }
        }

        rawCredits.sort(Comparator.comparingInt(c -> c.hasOrdinal ? c.ordinal : Integer.MAX_VALUE));

        Map<String, List<Contributor>> groupsByKey = new LinkedHashMap<>();
        Map<String, String> groupTitlesByKey = new LinkedHashMap<>();
        for (RawExtendedCredit raw : rawCredits) {
            String groupTitle = raw.role.isEmpty() ? "Contributors" : raw.role;
            String normalizedArtistUri = normalizeArtistUri(raw.artistUri);
            boolean linkable = raw.isArtistUriLinkable && normalizedArtistUri != null;
            Contributor contributor = new Contributor(
                    raw.artistName,
                    normalizedArtistUri,
                    linkable,
                    Collections.emptyList()
            );
            addGroupedContributor(groupsByKey, groupTitlesByKey, groupTitle, contributor);
        }

        return new ParsedExtensionPayload(new CreditsData(
                requestedUri,
                buildRoleGroups(groupsByKey, groupTitlesByKey),
                Collections.emptyList(),
                PROVIDER_TRACK_EXTENDED_CREDITS
        ), hadIncompleteOrUnknown);
    }

    private static void addGroupedContributor(
            Map<String, List<Contributor>> groupsByKey,
            Map<String, String> groupTitlesByKey,
            String groupTitle,
            Contributor contributor
    ) {
        String key = groupTitle.trim().toLowerCase(Locale.ROOT);
        groupTitlesByKey.putIfAbsent(key, groupTitle.trim());
        groupsByKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(contributor);
    }

    private static List<RoleGroup> buildRoleGroups(
            Map<String, List<Contributor>> groupsByKey,
            Map<String, String> groupTitlesByKey
    ) {
        List<RoleGroup> groups = new ArrayList<>(groupsByKey.size());
        for (Map.Entry<String, List<Contributor>> entry : groupsByKey.entrySet()) {
            String title = groupTitlesByKey.get(entry.getKey());
            RoleGroup group = new RoleGroup(title, entry.getValue());
            if (!group.contributors.isEmpty()) {
                groups.add(group);
            }
        }
        return groups;
    }

    private static List<String> sanitizeDistinctList(List<String> input) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (String item : input) {
            if (item == null) continue;
            String trimmed = item.trim();
            if (trimmed.isEmpty()) continue;
            String key = trimmed.toLowerCase(Locale.ROOT);
            unique.putIfAbsent(key, trimmed);
        }
        if (unique.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(unique.values()));
    }

    private static String readStrictString(JsonObject obj, String field) {
        if (!obj.has(field)) return null;
        JsonElement el = obj.get(field);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) return null;
        return el.getAsString();
    }

    private static String readOptionalString(JsonObject obj, String field) {
        if (!obj.has(field)) return null;
        JsonElement el = obj.get(field);
        if (el == null || el.isJsonNull()) return null;
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) return null;
        return el.getAsString();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7FL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static void writeVarintField(ByteArrayOutputStream out, int fieldNumber, long value) {
        writeVarint(out, ((long) fieldNumber << 3));
        writeVarint(out, value);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int fieldNumber, byte[] bytes) {
        writeVarint(out, ((long) fieldNumber << 3) | 2L);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeStringField(ByteArrayOutputStream out, int fieldNumber, String value) {
        writeBytesField(out, fieldNumber, value.getBytes(StandardCharsets.UTF_8));
    }

    private static final class ProtoFormatException extends Exception {
        ProtoFormatException(String message) {
            super(message);
        }
    }

    private static final class ProtoReader {
        private final byte[] buf;
        private int pos;
        private final int limit;
        private final int depth;

        static final class Slice {
            static final Slice EMPTY = new Slice(new byte[0], 0, 0, 0);
            final byte[] buf;
            final int start;
            final int end;
            final int depth;

            Slice(byte[] buf, int start, int end, int depth) {
                this.buf = buf;
                this.start = start;
                this.end = end;
                this.depth = depth;
            }

            int length() {
                return Math.max(0, end - start);
            }

            ProtoReader reader() throws ProtoFormatException {
                if (depth > MAX_PROTOBUF_DEPTH) {
                    throw new ProtoFormatException("Maximum protobuf nesting depth exceeded");
                }
                return new ProtoReader(buf, start, end, depth);
            }
        }

        ProtoReader(byte[] buf, int start, int limit, int depth) throws ProtoFormatException {
            if (depth > MAX_PROTOBUF_DEPTH) {
                throw new ProtoFormatException("Maximum protobuf nesting depth exceeded");
            }
            this.buf = buf;
            this.pos = start;
            this.limit = limit;
            this.depth = depth;
        }

        boolean hasRemaining() {
            return pos < limit;
        }

        int readTag() throws ProtoFormatException {
            long raw = readVarint64();
            if (raw <= 0L || raw > 0xFFFFFFFFL) {
                throw new ProtoFormatException("Invalid protobuf tag");
            }
            int tag = (int) raw;
            int fieldNumber = tag >>> 3;
            int wireType = tag & 7;
            if (fieldNumber <= 0 || (wireType != 0 && wireType != 1 && wireType != 2 && wireType != 5)) {
                throw new ProtoFormatException("Invalid field number or wire type");
            }
            return tag;
        }

        long readVarint64() throws ProtoFormatException {
            long result = 0L;
            int shift = 0;
            for (int i = 0; i < 10; i++) {
                if (pos >= limit) {
                    throw new ProtoFormatException("Truncated varint");
                }
                int b = buf[pos++] & 0xFF;
                if (i == 9 && (b & 0xFE) != 0) {
                    throw new ProtoFormatException("Overflowing varint");
                }
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
            throw new ProtoFormatException("Unterminated varint");
        }

        int readVarint32() throws ProtoFormatException {
            return (int) readVarint64();
        }

        private int readLength() throws ProtoFormatException {
            long len = readVarint64();
            if (len < 0L || len > (limit - pos)) {
                throw new ProtoFormatException("Length-delimited field exceeds bounds");
            }
            return (int) len;
        }

        Slice readLengthDelimitedSlice() throws ProtoFormatException {
            int len = readLength();
            int start = pos;
            pos += len;
            return new Slice(buf, start, start + len, depth + 1);
        }

        ProtoReader readSubMessage() throws ProtoFormatException {
            return readLengthDelimitedSlice().reader();
        }

        String readString() throws ProtoFormatException {
            int len = readLength();
            int start = pos;
            pos += len;
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(buf, start, len))
                        .toString();
            } catch (CharacterCodingException e) {
                throw new ProtoFormatException("Malformed UTF-8 string");
            }
        }

        void skipField(int wireType) throws ProtoFormatException {
            switch (wireType) {
                case 0 -> readVarint64();
                case 1 -> skipBytes(8);
                case 2 -> skipBytes(readLength());
                case 5 -> skipBytes(4);
                default -> throw new ProtoFormatException("Unsupported wire type: " + wireType);
            }
        }

        private void skipBytes(int count) throws ProtoFormatException {
            if (count < 0 || count > (limit - pos)) {
                throw new ProtoFormatException("Skip exceeds bounds");
            }
            pos += count;
        }
    }
}
