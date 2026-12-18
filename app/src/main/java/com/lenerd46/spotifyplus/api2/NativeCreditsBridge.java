package com.lenerd46.spotifyplus.api2;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lenerd46.spotifyplus.features.TrackCredits;
import com.lenerd46.spotifyplus.features.TrackCreditsClient;
import com.lenerd46.spotifyplus.features.TrackCreditsRepository;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Native read-only API-2 bridge for bounded, cancellable batch song-credits scans.
 * Keeps Spotify session credentials and {@code Client-Token} headers strictly in Java.
 */
public final class NativeCreditsBridge {
    static final int MAX_ACTIVE_SCANS = 32;
    private static final int MAX_RECENT_TOMBSTONES = 64;
    /** Matches SpotifyNativeBridge's 25-second queued API request lifetime. */
    static final long MAX_QUEUE_WAIT_MS = 25_000L;
    /** Covers the pre-enqueue micro-window across the 30-second JS bridge request timeout. */
    static final long EARLY_CANCEL_TTL_MS = 35_000L;
    static final long COMPLETED_SCAN_TTL_MS = 60_000L;

    private static final Pattern SCAN_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Object SCAN_LOCK = new Object();
    private static final Map<String, ActiveScanHandle> ACTIVE_SCANS = new HashMap<>();
    private static final LinkedHashMap<String, Long> EARLY_CANCELS = new LinkedHashMap<>();
    private static final LinkedHashMap<String, Long> COMPLETED_SCANS = new LinkedHashMap<>();
    private static final ThreadLocal<QueuedScanTicket> CURRENT_QUEUED_TICKET = new ThreadLocal<>();

    private static volatile LongSupplier clockMs = System::currentTimeMillis;

    private NativeCreditsBridge() {}

    public static JSONObject execute(String operation, JSONObject args) throws Exception {
        JsonObject gsonArgs = args == null
                ? new JsonObject()
                : parseGsonObjectOrNull(args.toString());
        JsonObject result = executeJson(TrackCreditsRepository.client(), operation, gsonArgs);
        return new JSONObject(result.toString());
    }

    static void setClockForTest(LongSupplier testClock) {
        clockMs = testClock == null ? System::currentTimeMillis : testClock;
    }

    static void resetStateForTest() {
        synchronized (SCAN_LOCK) {
            ACTIVE_SCANS.clear();
            EARLY_CANCELS.clear();
            COMPLETED_SCANS.clear();
        }
        CURRENT_QUEUED_TICKET.remove();
        clockMs = System::currentTimeMillis;
    }

    private static JsonObject parseGsonObjectOrNull(String rawJson) {
        if (rawJson == null) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(rawJson);
            return (parsed != null && parsed.isJsonObject()) ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException invalidJson) {
            return null;
        }
    }

    /**
     * Registers a {@code credits.batch} scan atomically BEFORE it enters {@link NativeApiDispatch}'s
     * executor queue so cancellation state lives on the registered {@link ActiveScanHandle} for the
     * entire queued + executing lifetime and is guaranteed to be disposed on execution, queue
     * expiration, queue rejection, or exception.
     */
    static QueuedScanTicket registerQueuedBatch(String rawArgsJson) {
        JsonObject args = parseGsonObjectOrNull(rawArgsJson);
        return registerQueuedBatch(args);
    }

    static QueuedScanTicket registerQueuedBatch(JsonObject args) {
        long enqueuedAt = clockMs.getAsLong();
        if (args == null) {
            return QueuedScanTicket.failed(new IllegalArgumentException("SP_CREDITS_INPUT"), enqueuedAt);
        }
        final String scanId;
        final List<String> uris;
        final boolean forceRefresh;
        try {
            scanId = validateScanId(args.get("scanId"));
            uris = validateUriList(args.get("uris"));
            forceRefresh = validateForceRefresh(args.get("forceRefresh"));
        } catch (IllegalArgumentException invalid) {
            return QueuedScanTicket.failed(invalid, enqueuedAt);
        }

        ActiveScanHandle handle = new ActiveScanHandle();
        boolean cancelImmediately = false;
        synchronized (SCAN_LOCK) {
            long now = clockMs.getAsLong();
            pruneLocked(EARLY_CANCELS, now, EARLY_CANCEL_TTL_MS);
            pruneLocked(COMPLETED_SCANS, now, COMPLETED_SCAN_TTL_MS);

            if (ACTIVE_SCANS.containsKey(scanId)) {
                return QueuedScanTicket.failed(new IllegalArgumentException("SP_CREDITS_INPUT"), now);
            }
            if (ACTIVE_SCANS.size() >= MAX_ACTIVE_SCANS) {
                return QueuedScanTicket.failed(new IllegalStateException("SP_CREDITS_LIMIT"), now);
            }
            Long earlyCancelAt = EARLY_CANCELS.remove(scanId);
            if (earlyCancelAt != null && now - earlyCancelAt <= EARLY_CANCEL_TTL_MS) {
                cancelImmediately = true;
            }
            COMPLETED_SCANS.remove(scanId);
            ACTIVE_SCANS.put(scanId, handle);
            enqueuedAt = now;
        }
        if (cancelImmediately) {
            handle.cancel();
        }
        return new QueuedScanTicket(scanId, uris, forceRefresh, handle, null, enqueuedAt);
    }

    static JsonObject executeJson(
            TrackCreditsClient client,
            String operation,
            JsonObject args
    ) throws Exception {
        if ("credits.capabilities".equals(operation)) {
            JsonObject caps = new JsonObject();
            caps.addProperty("version", 1);
            caps.addProperty("transport", "native-credits-v1");
            caps.addProperty("maxBatchSize", TrackCredits.MAX_BATCH_TRACKS);
            caps.addProperty("defaultBatchSize", TrackCredits.DEFAULT_BATCH_TRACKS);
            return caps;
        }
        if ("credits.cancel".equals(operation)) {
            if (args == null) {
                throw new IllegalArgumentException("SP_CREDITS_INPUT");
            }
            String scanId = validateScanId(args.get("scanId"));
            boolean cancelled = requestCancel(scanId);
            JsonObject res = new JsonObject();
            res.addProperty("cancelled", cancelled);
            return res;
        }
        if (!"credits.batch".equals(operation)) {
            throw new IllegalArgumentException("SP_CREDITS_OPERATION");
        }

        QueuedScanTicket queuedTicket = CURRENT_QUEUED_TICKET.get();
        if (queuedTicket != null) {
            CURRENT_QUEUED_TICKET.remove();
            try {
                if (client == null) {
                    throw new IllegalArgumentException("SP_CREDITS_INPUT");
                }
                if (queuedTicket.registrationError != null) {
                    throw queuedTicket.registrationError;
                }
                long now = clockMs.getAsLong();
                if (now - queuedTicket.enqueuedAtMs > MAX_QUEUE_WAIT_MS) {
                    throw new IllegalStateException("Spotify API request expired before execution");
                }
                if (queuedTicket.handle.isCancelled()) {
                    return serializeBatchResult(preCancelledBatch(queuedTicket.uris));
                }
                TrackCreditsClient.BatchLookupResult result = client.fetchBatch(
                        queuedTicket.uris, queuedTicket.forceRefresh, queuedTicket.handle::attach
                );
                return serializeBatchResult(result);
            } finally {
                queuedTicket.dispose();
            }
        }

        if (client == null || args == null) {
            throw new IllegalArgumentException("SP_CREDITS_INPUT");
        }

        String scanId = validateScanId(args.get("scanId"));
        List<String> uris = validateUriList(args.get("uris"));
        boolean forceRefresh = validateForceRefresh(args.get("forceRefresh"));

        ActiveScanHandle handle = new ActiveScanHandle();
        boolean preCancelled = false;
        synchronized (SCAN_LOCK) {
            long now = clockMs.getAsLong();
            pruneLocked(EARLY_CANCELS, now, EARLY_CANCEL_TTL_MS);
            pruneLocked(COMPLETED_SCANS, now, COMPLETED_SCAN_TTL_MS);

            if (ACTIVE_SCANS.containsKey(scanId)) {
                throw new IllegalArgumentException("SP_CREDITS_INPUT");
            }
            Long earlyCancelAt = EARLY_CANCELS.remove(scanId);
            if (earlyCancelAt != null && now - earlyCancelAt <= EARLY_CANCEL_TTL_MS) {
                preCancelled = true;
                recordBoundedLocked(COMPLETED_SCANS, scanId, now);
            } else {
                if (ACTIVE_SCANS.size() >= MAX_ACTIVE_SCANS) {
                    throw new IllegalStateException("SP_CREDITS_LIMIT");
                }
                COMPLETED_SCANS.remove(scanId);
                ACTIVE_SCANS.put(scanId, handle);
            }
        }

        if (preCancelled) {
            return serializeBatchResult(preCancelledBatch(uris));
        }

        try {
            TrackCreditsClient.BatchLookupResult result = client.fetchBatch(
                    uris, forceRefresh, handle::attach
            );
            return serializeBatchResult(result);
        } finally {
            disposeHandle(scanId, handle);
        }
    }

    private static void disposeHandle(String scanId, ActiveScanHandle handle) {
        if (scanId == null || handle == null) {
            return;
        }
        synchronized (SCAN_LOCK) {
            boolean removed = ACTIVE_SCANS.remove(scanId, handle);
            if (removed) {
                long now = clockMs.getAsLong();
                pruneLocked(COMPLETED_SCANS, now, COMPLETED_SCAN_TTL_MS);
                recordBoundedLocked(COMPLETED_SCANS, scanId, now);
            }
        }
    }

    private static boolean requestCancel(String scanId) {
        ActiveScanHandle activeHandle;
        synchronized (SCAN_LOCK) {
            long now = clockMs.getAsLong();
            pruneLocked(EARLY_CANCELS, now, EARLY_CANCEL_TTL_MS);
            pruneLocked(COMPLETED_SCANS, now, COMPLETED_SCAN_TTL_MS);

            activeHandle = ACTIVE_SCANS.get(scanId);
            if (activeHandle == null) {
                if (COMPLETED_SCANS.containsKey(scanId)) {
                    return false;
                }
                recordBoundedLocked(EARLY_CANCELS, scanId, now);
                return true;
            }
        }
        return activeHandle.cancel();
    }

    private static void pruneLocked(LinkedHashMap<String, Long> map, long nowMs, long ttlMs) {
        Iterator<Map.Entry<String, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            long age = nowMs - entry.getValue();
            if (age < 0L || age > ttlMs) {
                it.remove();
            }
        }
    }

    private static void recordBoundedLocked(LinkedHashMap<String, Long> map, String key, long nowMs) {
        map.remove(key);
        map.put(key, nowMs);
        while (map.size() > MAX_RECENT_TOMBSTONES) {
            Iterator<String> it = map.keySet().iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
    }

    private static TrackCreditsClient.BatchLookupResult preCancelledBatch(List<String> uris) {
        Map<String, TrackCredits.LookupResult> results = new LinkedHashMap<>();
        for (String uri : uris) {
            results.put(uri, TrackCredits.LookupResult.transientFailure(
                    uri, "cancelled", "Credits request cancelled.", 0L
            ));
        }
        return new TrackCreditsClient.BatchLookupResult(
                results, false, 0L, false, 0, 0, true
        );
    }

    static int activeScanCount() {
        synchronized (SCAN_LOCK) {
            return ACTIVE_SCANS.size();
        }
    }

    static int earlyCancelCountForTest() {
        synchronized (SCAN_LOCK) {
            return EARLY_CANCELS.size();
        }
    }

    private static String validateScanId(JsonElement raw) {
        if (raw == null || raw.isJsonNull() || !raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("SP_CREDITS_INPUT");
        }
        String value = raw.getAsString();
        if (!SCAN_ID_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("SP_CREDITS_INPUT");
        }
        return value;
    }

    private static boolean validateForceRefresh(JsonElement raw) {
        if (raw == null || raw.isJsonNull()) {
            return false;
        }
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("SP_CREDITS_INPUT");
        }
        return raw.getAsBoolean();
    }

    private static List<String> validateUriList(JsonElement raw) {
        if (raw == null || !raw.isJsonArray()) {
            throw new IllegalArgumentException("SP_CREDITS_INPUT");
        }
        JsonArray arr = raw.getAsJsonArray();
        if (arr.size() == 0 || arr.size() > TrackCredits.MAX_BATCH_TRACKS) {
            throw new IllegalArgumentException("SP_CREDITS_INPUT");
        }
        Set<String> uniqueUris = new LinkedHashSet<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("SP_CREDITS_INPUT");
            }
            String uri = item.getAsString();
            if (!TrackCredits.isValidTrackUri(uri)) {
                throw new IllegalArgumentException("SP_CREDITS_INPUT");
            }
            uniqueUris.add(uri);
        }
        return Collections.unmodifiableList(new ArrayList<>(uniqueUris));
    }

    private static JsonObject serializeBatchResult(TrackCreditsClient.BatchLookupResult batch) {
        JsonObject byUri = new JsonObject();
        for (Map.Entry<String, TrackCredits.LookupResult> entry : batch.resultsByUri.entrySet()) {
            byUri.add(entry.getKey(), serializeLookupResult(entry.getValue()));
        }
        JsonObject out = new JsonObject();
        out.add("resultsByUri", byUri);
        out.addProperty("rateLimited", batch.rateLimited);
        out.addProperty("retryAfterMs", batch.retryAfterMs);
        out.addProperty("batchRejected", batch.batchRejected);
        out.addProperty("cacheHits", batch.cacheHits);
        out.addProperty("networkFetched", batch.networkFetched);
        out.addProperty("cancelled", batch.cancelled);
        return out;
    }

    private static JsonObject serializeLookupResult(TrackCredits.LookupResult item) {
        JsonObject obj = new JsonObject();
        obj.addProperty("status", item.status.name());
        obj.addProperty("recordingUri", item.recordingUri == null ? "" : item.recordingUri);
        obj.addProperty("reasonCode", item.reasonCode == null ? "" : item.reasonCode);
        obj.addProperty("userMessage", item.userMessage == null ? "" : item.userMessage);
        obj.addProperty("fromCache", item.fromCache);
        obj.addProperty("retryAfterMs", item.retryAfterMs);
        obj.addProperty("rateLimited", item.rateLimited);

        if (item.data != null) {
            JsonObject dataObj = new JsonObject();
            dataObj.addProperty("providerKind", item.data.providerKind == null ? "" : item.data.providerKind);
            JsonArray sourcesArr = new JsonArray();
            for (String src : item.data.sources) {
                sourcesArr.add(src == null ? "" : src);
            }
            dataObj.add("sources", sourcesArr);

            JsonArray groupsArr = new JsonArray();
            for (TrackCredits.RoleGroup group : item.data.roleGroups) {
                JsonArray contribArr = new JsonArray();
                for (TrackCredits.Contributor contributor : group.contributors) {
                    JsonArray subrolesArr = new JsonArray();
                    for (String subrole : contributor.subroles) {
                        subrolesArr.add(subrole == null ? "" : subrole);
                    }
                    JsonObject contribObj = new JsonObject();
                    contribObj.addProperty("name", contributor.name == null ? "" : contributor.name);
                    contribObj.addProperty("artistUri", contributor.artistUri == null ? "" : contributor.artistUri);
                    contribObj.addProperty("linkable", contributor.linkable);
                    contribObj.addProperty("songwriter", contributor.songwriter);
                    contribObj.add("subroles", subrolesArr);
                    contribArr.add(contribObj);
                }
                JsonObject groupObj = new JsonObject();
                groupObj.addProperty("title", group.title == null ? "" : group.title);
                groupObj.add("contributors", contribArr);
                groupsArr.add(groupObj);
            }
            dataObj.add("roleGroups", groupsArr);
            obj.add("data", dataObj);
        }
        return obj;
    }

    static final class QueuedScanTicket {
        final String scanId;
        final List<String> uris;
        final boolean forceRefresh;
        final ActiveScanHandle handle;
        final RuntimeException registrationError;
        final long enqueuedAtMs;
        private volatile boolean disposed;

        QueuedScanTicket(
                String scanId,
                List<String> uris,
                boolean forceRefresh,
                ActiveScanHandle handle,
                RuntimeException registrationError,
                long enqueuedAtMs
        ) {
            this.scanId = scanId;
            this.uris = uris;
            this.forceRefresh = forceRefresh;
            this.handle = handle;
            this.registrationError = registrationError;
            this.enqueuedAtMs = enqueuedAtMs;
        }

        static QueuedScanTicket failed(RuntimeException error, long enqueuedAtMs) {
            return new QueuedScanTicket(null, null, false, null, error, enqueuedAtMs);
        }

        void runBound(Runnable task) {
            QueuedScanTicket previous = CURRENT_QUEUED_TICKET.get();
            CURRENT_QUEUED_TICKET.set(this);
            try {
                task.run();
            } finally {
                if (previous == null) {
                    CURRENT_QUEUED_TICKET.remove();
                } else {
                    CURRENT_QUEUED_TICKET.set(previous);
                }
                dispose();
            }
        }

        void dispose() {
            if (disposed) {
                return;
            }
            disposed = true;
            if (handle != null && scanId != null) {
                disposeHandle(scanId, handle);
            }
        }
    }

    private static final class ActiveScanHandle {
        private boolean cancelled;
        private Runnable cancelAction;

        boolean isCancelled() {
            synchronized (this) {
                return cancelled;
            }
        }

        void attach(Runnable action) {
            if (action == null) return;
            boolean alreadyCancelled;
            synchronized (this) {
                alreadyCancelled = cancelled;
                if (!cancelled) {
                    this.cancelAction = action;
                }
            }
            if (alreadyCancelled) {
                try {
                    action.run();
                } catch (Throwable ignored) {}
            }
        }

        boolean cancel() {
            Runnable action;
            synchronized (this) {
                if (cancelled) {
                    return false;
                }
                cancelled = true;
                action = this.cancelAction;
                this.cancelAction = null;
            }
            if (action != null) {
                try {
                    action.run();
                } catch (Throwable ignored) {}
            }
            return true;
        }
    }
}
