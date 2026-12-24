import { finite, idFromUri, requireConfirmation } from "./model.mjs";
import {
  beginJournal,
  checkpointJournal,
  recordFailure,
} from "./write-journal.mjs";

export const QUEUE_SNAPSHOT_SCHEMA_VERSION = 1;
export const QUEUE_SNAPSHOTS_KEY = "@suite/queue-snapshots-v1";
export const QUEUE_RESTORE_JOURNAL_KEY = "queue-restore-v1";
export const MAX_QUEUE_SNAPSHOTS = 50;
export const MAX_QUEUE_SNAPSHOT_TRACKS = 2000;
export const MAX_QUEUE_SNAPSHOT_BYTES = 2 * 1024 * 1024;

const DELIMITER_URIS = new Set([
  "spotify:delimiter",
  "spotify:meta:delimiter",
]);
const TRACK_URI_RE = /^spotify:track:[A-Za-z0-9]{22}$/;
const utf8Bytes = (text) => new TextEncoder().encode(String(text ?? "")).length;

function isTrackUri(uri) {
  return typeof uri === "string" && TRACK_URI_RE.test(uri.trim());
}

function isDelimiter(item) {
  const uri = typeof item === "string" ? item : item?.uri;
  return DELIMITER_URIS.has(String(uri || "").trim());
}

function normalizeAccountKey(accountKey) {
  const key = String(accountKey ?? "").trim();
  if (!key) throw new Error("A non-empty accountKey is required.");
  return key.slice(0, 128);
}

function normalizeProvider(item) {
  const raw = String(item?.provider || "").trim().toLowerCase();
  if (raw === "autoplay" || raw === "queue" || raw === "context") return raw;
  if (item?.isQueued === true || item?.metadata?.is_queued === "true") {
    return "queue";
  }
  return "context";
}

function normalizeOccurrenceEntry(raw, occurrenceCounts) {
  if (!raw || typeof raw !== "object") {
    throw new Error("Queue item must be an object with a valid Spotify track URI.");
  }
  const uri = idFromUri(raw.uri, "track").uri;
  const nextCount = occurrenceCounts.get(uri) || 0;
  const occurrence =
    Number.isSafeInteger(raw.occurrence) && raw.occurrence >= nextCount
      ? raw.occurrence
      : nextCount;
  occurrenceCounts.set(uri, Math.max(nextCount + 1, occurrence + 1));

  const provider = normalizeProvider(raw);
  const isQueued =
    typeof raw.isQueued === "boolean"
      ? raw.isQueued
      : provider === "queue";
  const uid = typeof raw.uid === "string" ? raw.uid.trim() : "";
  const title = String(raw.title ?? raw.name ?? raw.metadata?.title ?? "");
  const artist = String(raw.artist ?? raw.metadata?.artist_name ?? "");
  const durationMs = finite(raw.durationMs ?? raw.duration_ms);
  const available =
    typeof raw.available === "boolean"
      ? raw.available
      : typeof raw.is_playable === "boolean"
        ? raw.is_playable
        : null;

  return {
    uri,
    occurrence,
    ...(uid ? { uid } : {}),
    ...(title ? { title } : {}),
    ...(artist ? { artist } : {}),
    ...(durationMs != null ? { durationMs } : {}),
    ...(available !== null ? { available } : {}),
    provider,
    isQueued,
  };
}

export function buildTrackOccurrences(items = []) {
  if (!Array.isArray(items)) {
    throw new Error("Queue items must be an array.");
  }
  const counts = new Map();
  const out = [];
  for (const item of items) {
    if (!item || isDelimiter(item)) continue;
    out.push(normalizeOccurrenceEntry(item, counts));
    if (out.length > MAX_QUEUE_SNAPSHOT_TRACKS) {
      throw new Error(
        `Queue snapshot cannot exceed ${MAX_QUEUE_SNAPSHOT_TRACKS} tracks.`,
      );
    }
  }
  return out;
}

function splitAutoplayTail(occurrences) {
  let splitIdx = occurrences.length;
  while (splitIdx > 0 && occurrences[splitIdx - 1]?.provider === "autoplay") {
    splitIdx--;
  }
  return {
    userUpcoming: occurrences.slice(0, splitIdx),
    autoplayTail: occurrences.slice(splitIdx),
  };
}

function occurrenceKey(item) {
  return `${item.uri}#${item.occurrence}`;
}

export function createQueueSnapshot({
  id = "",
  name,
  accountKey,
  capturedAt = Date.now(),
  current = null,
  positionMs = 0,
  upcoming = [],
  autoplay = null,
  revision = null,
} = {}) {
  const cleanAccount = normalizeAccountKey(accountKey);
  const cleanName = String(name ?? "").replace(/\s+/g, " ").trim().slice(0, 100);
  if (!cleanName) throw new Error("Give the queue snapshot a name.");

  const counts = new Map();
  let normalizedCurrent = null;
  if (current && !isDelimiter(current)) {
    normalizedCurrent = normalizeOccurrenceEntry(current, counts);
  }

  const normalizedUpcoming = [];
  if (!Array.isArray(upcoming)) {
    throw new Error("Queue snapshot upcoming items must be an array.");
  }
  for (const item of upcoming) {
    if (!item || isDelimiter(item)) continue;
    normalizedUpcoming.push(normalizeOccurrenceEntry(item, counts));
    if (normalizedUpcoming.length > MAX_QUEUE_SNAPSHOT_TRACKS) {
      throw new Error(
        `Queue snapshot cannot exceed ${MAX_QUEUE_SNAPSHOT_TRACKS} tracks.`,
      );
    }
  }

  const extraAutoplay = [];
  if (Array.isArray(autoplay)) {
    for (const item of autoplay) {
      if (!item || isDelimiter(item)) continue;
      extraAutoplay.push(
        normalizeOccurrenceEntry({ ...item, provider: "autoplay", isQueued: false }, counts),
      );
    }
  }

  const allUpcoming = extraAutoplay.length
    ? [...normalizedUpcoming, ...extraAutoplay]
    : normalizedUpcoming;

  const snapId =
    typeof id === "string" && id.trim()
      ? id.trim().slice(0, 80)
      : `qsnap:${Date.now()}:${Math.random().toString(36).slice(2, 8)}`;

  return {
    schemaVersion: QUEUE_SNAPSHOT_SCHEMA_VERSION,
    id: snapId,
    name: cleanName,
    accountKey: cleanAccount,
    capturedAt:
      Number.isFinite(Number(capturedAt)) && Number(capturedAt) >= 0
        ? Math.floor(Number(capturedAt))
        : Date.now(),
    current: normalizedCurrent,
    positionMs: Math.max(0, Math.floor(Number(positionMs) || 0)),
    upcoming: allUpcoming,
    ...(revision != null ? { revision: String(revision) } : {}),
  };
}

export function validateQueueSnapshot(snapshot) {
  if (!snapshot || typeof snapshot !== "object" || Array.isArray(snapshot)) {
    throw new Error("Queue snapshot must be an object.");
  }
  if (snapshot.schemaVersion !== QUEUE_SNAPSHOT_SCHEMA_VERSION) {
    throw new Error(
      `Unsupported queue snapshot schemaVersion: ${String(snapshot.schemaVersion)}.`,
    );
  }
  if (typeof snapshot.id !== "string" || !snapshot.id.trim()) {
    throw new Error("Queue snapshot is missing a valid id.");
  }
  if (typeof snapshot.name !== "string" || !snapshot.name.trim()) {
    throw new Error("Queue snapshot is missing a valid name.");
  }
  normalizeAccountKey(snapshot.accountKey);
  if (!Array.isArray(snapshot.upcoming)) {
    throw new Error("Queue snapshot upcoming list is missing.");
  }
  if (snapshot.upcoming.length > MAX_QUEUE_SNAPSHOT_TRACKS) {
    throw new Error(
      `Queue snapshot cannot exceed ${MAX_QUEUE_SNAPSHOT_TRACKS} tracks.`,
    );
  }
  if (snapshot.current != null && !isTrackUri(snapshot.current?.uri)) {
    throw new Error("Queue snapshot current track URI is invalid.");
  }
  for (const item of snapshot.upcoming) {
    if (!item || !isTrackUri(item.uri) || !Number.isSafeInteger(item.occurrence) || item.occurrence < 0) {
      throw new Error("Queue snapshot contains an invalid track occurrence.");
    }
  }
  return snapshot;
}

function normalizeLiveQueue(raw, fallbackAccountKey = "") {
  if (!raw || typeof raw !== "object") {
    throw new Error("Live queue state is unavailable.");
  }
  const accountKey =
    typeof raw.accountKey === "string" && raw.accountKey.trim()
      ? raw.accountKey.trim()
      : fallbackAccountKey;
  const counts = new Map();
  let current = null;
  if (raw.current && !isDelimiter(raw.current) && isTrackUri(raw.current.uri)) {
    current = normalizeOccurrenceEntry(raw.current, counts);
  } else if (typeof raw.currentUri === "string" && isTrackUri(raw.currentUri)) {
    current = normalizeOccurrenceEntry(
      {
        uri: raw.currentUri,
        uid: raw.currentUid || "",
        title: raw.currentTitle || "",
        artist: raw.currentArtist || "",
      },
      counts,
    );
  }

  const rawUpcoming = Array.isArray(raw.upcoming)
    ? raw.upcoming
    : Array.isArray(raw.next)
      ? raw.next
      : [];
  const upcoming = [];
  const invalidUpcoming = [];
  for (const item of rawUpcoming) {
    if (!item || isDelimiter(item)) continue;
    if (!isTrackUri(item.uri)) {
      invalidUpcoming.push(item);
      continue;
    }
    upcoming.push(normalizeOccurrenceEntry(item, counts));
  }

  const { userUpcoming, autoplayTail } = splitAutoplayTail(upcoming);
  const revision =
    raw.revision != null && String(raw.revision).trim()
      ? String(raw.revision).trim()
      : "";

  return {
    accountKey,
    revision,
    current,
    positionMs: Math.max(0, Math.floor(Number(raw.positionMs) || 0)),
    upcoming,
    userUpcoming,
    autoplayTail,
    invalidUpcoming,
  };
}

export function queueFingerprint(live) {
  const parts = [
    live.accountKey || "",
    live.revision || "",
    live.current ? `${live.current.uri}#${live.current.uid || live.current.occurrence}` : "NONE",
    ...live.userUpcoming.map(
      (item) => `${item.uri}#${item.uid || item.occurrence}:${item.provider}:${item.isQueued ? 1 : 0}`,
    ),
  ];
  return parts.join("|");
}

function readLiveFromAdapter(adapterOrLive) {
  if (typeof adapterOrLive === "function") {
    return Promise.resolve().then(() => adapterOrLive());
  }
  if (typeof adapterOrLive?.readQueue === "function") {
    return Promise.resolve().then(() => adapterOrLive.readQueue());
  }
  if (adapterOrLive && typeof adapterOrLive === "object") {
    return Promise.resolve(adapterOrLive);
  }
  return Promise.reject(new Error("Live queue reader is unavailable."));
}

export async function captureQueueSnapshot(
  adapter,
  { name, accountKey, nowMs = Date.now(), id = "" } = {},
) {
  const raw = await readLiveFromAdapter(adapter);
  const live = normalizeLiveQueue(raw, accountKey);
  const resolvedAccount = normalizeAccountKey(accountKey || live.accountKey);
  if (live.accountKey && accountKey && live.accountKey !== resolvedAccount) {
    throw new Error("Live queue account does not match the requested accountKey.");
  }
  return createQueueSnapshot({
    id,
    name,
    accountKey: resolvedAccount,
    capturedAt: nowMs,
    current: live.current,
    positionMs: live.positionMs,
    upcoming: live.upcoming,
    revision: live.revision || null,
  });
}

function computeOccurrenceDiff(targetUpcoming, liveUpcoming) {
  const targetKeys = targetUpcoming.map(occurrenceKey);
  const liveKeys = liveUpcoming.map(occurrenceKey);
  const liveKeySet = new Set(liveKeys);
  const targetKeySet = new Set(targetKeys);

  const added = targetUpcoming.filter((item) => !liveKeySet.has(occurrenceKey(item)));
  const removed = liveUpcoming.filter((item) => !targetKeySet.has(occurrenceKey(item)));
  const keptTargetOrder = targetKeys.filter((k) => liveKeySet.has(k));
  const keptLiveOrder = liveKeys.filter((k) => targetKeySet.has(k));
  const reordered =
    keptTargetOrder.length !== keptLiveOrder.length ||
    keptTargetOrder.some((k, idx) => k !== keptLiveOrder[idx]);

  const seenUris = new Set();
  let duplicateOccurrences = 0;
  for (const item of targetUpcoming) {
    if (seenUris.has(item.uri)) duplicateOccurrences++;
    else seenUris.add(item.uri);
  }

  return { added, removed, reordered, duplicateOccurrences };
}

export async function previewQueueRestore(
  snapshot,
  adapterOrLive,
  options = {},
) {
  const valid = validateQueueSnapshot(snapshot);
  const rawLive = await readLiveFromAdapter(adapterOrLive);
  const expectedAccount =
    typeof options.accountKey === "string" && options.accountKey.trim()
      ? options.accountKey.trim()
      : rawLive?.accountKey || valid.accountKey;
  const live = normalizeLiveQueue(rawLive, expectedAccount);
  const nowMs = Number.isFinite(Number(options.nowMs)) ? Number(options.nowMs) : Date.now();

  const warnings = [];
  const accountMatches = !live.accountKey || live.accountKey === valid.accountKey;
  if (!accountMatches) {
    warnings.push(
      "Snapshot belongs to a different Spotify account than the active session.",
    );
  }

  const targetParts = splitAutoplayTail(valid.upcoming);
  const { added, removed, reordered, duplicateOccurrences } = computeOccurrenceDiff(
    targetParts.userUpcoming,
    live.userUpcoming,
  );

  const currentChanged =
    (valid.current?.uri || "") !== (live.current?.uri || "");
  const positionDiffMs =
    !currentChanged && valid.current && live.current
      ? valid.positionMs - live.positionMs
      : null;

  const unavailableTracks = [
    ...(valid.current?.available === false ? [valid.current] : []),
    ...targetParts.userUpcoming.filter((item) => item.available === false),
  ];
  if (unavailableTracks.length > 0) {
    warnings.push(
      `${unavailableTracks.length} track${unavailableTracks.length === 1 ? "" : "s"} in the snapshot may be unavailable and could be skipped by Spotify.`,
    );
  }

  const preservedAutoplay =
    live.autoplayTail.length > 0 ? live.autoplayTail : targetParts.autoplayTail;
  if (preservedAutoplay.length > 0) {
    warnings.push(
      `Preserving ${preservedAutoplay.length} Autoplay track${preservedAutoplay.length === 1 ? "" : "s"} in the queue tail.`,
    );
  }
  if (duplicateOccurrences > 0) {
    warnings.push(
      `Preserving ${duplicateOccurrences} duplicate track occurrence${duplicateOccurrences === 1 ? "" : "s"}.`,
    );
  }

  const confirmationToken = `qdiff:${valid.id}:${nowMs}:${Math.random().toString(36).slice(2, 8)}`;
  const liveSnapshot = createQueueSnapshot({
    id: `live:${nowMs}`,
    name: `Before restoring ${valid.name}`,
    accountKey: live.accountKey || valid.accountKey,
    capturedAt: nowMs,
    current: live.current,
    positionMs: live.positionMs,
    upcoming: live.upcoming,
    revision: live.revision || null,
  });

  return {
    schemaVersion: QUEUE_SNAPSHOT_SCHEMA_VERSION,
    snapshot: structuredClone(valid),
    accountKey: valid.accountKey,
    previewedAt: nowMs,
    liveFingerprint: queueFingerprint(live),
    liveSnapshot,
    currentChanged,
    positionDiffMs,
    added,
    removed,
    reordered,
    targetUpcoming: targetParts.userUpcoming,
    preservedAutoplay,
    duplicateOccurrences,
    unavailableTracks,
    canApply: accountMatches,
    confirmationToken,
    used: false,
    warnings,
  };
}

export function needsQueueRestoreReview(storage, journalKey = QUEUE_RESTORE_JOURNAL_KEY) {
  try {
    const prev = storage?.get?.(journalKey);
    return ["pending", "unknown"].includes(prev?.phase);
  } catch {
    return false;
  }
}

export function acknowledgeQueueRestore(storage, journalKey = QUEUE_RESTORE_JOURNAL_KEY) {
  const prev = storage?.get?.(journalKey);
  if (prev && typeof prev === "object") {
    checkpointJournal(storage, { ...prev, phase: "reviewed" }, journalKey);
  }
}

function compareRestoredQueue(targetCurrent, targetUpcoming, observedLive) {
  const reasons = [];
  const currentExpected = targetCurrent?.uri || "";
  const currentObserved = observedLive.current?.uri || "";
  const currentMatches = !currentExpected || currentExpected === currentObserved;
  if (!currentMatches) {
    reasons.push(
      currentObserved
        ? "Observed current track differs from the snapshot."
        : "Playback is stopped; observed current track is empty.",
    );
  }

  const observedUser = observedLive.userUpcoming;
  const autoplayTailCount = observedLive.autoplayTail.length;
  let matchedPrefix = 0;
  const minLen = Math.min(targetUpcoming.length, observedUser.length);
  while (
    matchedPrefix < minLen &&
    targetUpcoming[matchedPrefix].uri === observedUser[matchedPrefix].uri
  ) {
    matchedPrefix++;
  }

  const targetCounts = new Map();
  for (const item of targetUpcoming) {
    targetCounts.set(item.uri, (targetCounts.get(item.uri) || 0) + 1);
  }
  const observedCounts = new Map();
  for (const item of observedUser) {
    observedCounts.set(item.uri, (observedCounts.get(item.uri) || 0) + 1);
  }

  const missing = [];
  for (const item of targetUpcoming) {
    const obsCount = observedCounts.get(item.uri) || 0;
    if (obsCount <= item.occurrence) {
      missing.push(item);
    }
  }
  const unexpected = [];
  for (const item of observedUser) {
    const expCount = targetCounts.get(item.uri) || 0;
    if (expCount <= item.occurrence) {
      unexpected.push(item);
    }
  }

  if (missing.length > 0) {
    reasons.push(
      `${missing.length} planned track occurrence${missing.length === 1 ? "" : "s"} missing in readback.`,
    );
  }
  if (unexpected.length > 0) {
    reasons.push(
      `${unexpected.length} unexpected track occurrence${unexpected.length === 1 ? "" : "s"} observed in readback.`,
    );
  }
  const exactOrder =
    targetUpcoming.length === observedUser.length &&
    matchedPrefix === targetUpcoming.length;
  if (!exactOrder && missing.length === 0 && unexpected.length === 0) {
    reasons.push("Observed queue track order differs from the snapshot.");
  }

  return {
    confirmed: currentMatches && exactOrder,
    currentMatches,
    exactOrder,
    expectedCount: targetUpcoming.length,
    observedCount: observedUser.length,
    matchedPrefix,
    autoplayTailCount,
    missing,
    unexpected,
    reasons,
  };
}

export async function applyQueueRestore(diff, adapter, options = {}) {
  const storage = options.storage ?? adapter?.storage ?? null;
  const journalKey = options.journalKey || QUEUE_RESTORE_JOURNAL_KEY;

  if (!diff || typeof diff !== "object" || diff.schemaVersion !== QUEUE_SNAPSHOT_SCHEMA_VERSION) {
    return {
      status: "rejected",
      code: "INVALID_DIFF",
      reasons: ["A valid previewQueueRestore diff is required before applying."],
    };
  }
  if (diff.used) {
    return {
      status: "rejected",
      code: "ALREADY_USED",
      reasons: ["This restore preview was already used. Generate a new preview."],
    };
  }
  if (options.confirmationToken !== undefined) {
    requireConfirmation(options.confirmationToken, diff.confirmationToken);
  }
  if (!diff.canApply) {
    return {
      status: "rejected",
      code: "ACCOUNT_MISMATCH",
      reasons: diff.warnings?.length
        ? [...diff.warnings]
        : ["Snapshot cannot be applied to this session."],
    };
  }
  if (storage && needsQueueRestoreReview(storage, journalKey)) {
    return {
      status: "unknown",
      code: "PREVIOUS_WRITE_UNKNOWN",
      reasons: [
        "The previous queue restore has an unknown or pending outcome. Inspect Spotify and acknowledge it before starting another restore (never auto-retried).",
      ],
    };
  }

  const readQueue = typeof adapter?.readQueue === "function" ? adapter.readQueue.bind(adapter) : null;
  const writeQueue =
    typeof adapter?.writeQueue === "function"
      ? adapter.writeQueue.bind(adapter)
      : typeof adapter?.restoreQueue === "function"
        ? adapter.restoreQueue.bind(adapter)
        : null;

  if (!readQueue || !writeQueue) {
    return {
      status: "unsupported",
      code: "CAPABILITY_UNAVAILABLE",
      reasons: ["Queue read/write host capability is not available."],
    };
  }
  if (!storage || typeof storage.get !== "function" || typeof storage.set !== "function") {
    return {
      status: "unsupported",
      code: "STORAGE_UNAVAILABLE",
      reasons: ["Extension storage is required to journal queue writes safely."],
    };
  }

  // Re-read live queue immediately before writing to reject stale or external edits.
  let freshLive;
  try {
    const rawFresh = await readQueue();
    freshLive = normalizeLiveQueue(rawFresh, diff.accountKey);
  } catch (error) {
    return {
      status: "unknown",
      code: "PREREAD_FAILED",
      reasons: [
        `Could not re-read live queue before writing: ${error?.message || "read failed"}. Nothing was written.`,
      ],
    };
  }

  if (freshLive.accountKey && freshLive.accountKey !== diff.accountKey) {
    return {
      status: "rejected",
      code: "ACCOUNT_MISMATCH",
      reasons: [
        "Active Spotify account changed since the preview. Restore was rejected without writing.",
      ],
    };
  }

  const freshFingerprint = queueFingerprint(freshLive);
  if (freshFingerprint !== diff.liveFingerprint) {
    return {
      status: "rejected",
      code: "STALE_QUEUE",
      reasons: [
        "Live queue changed externally since preview. Re-preview before restoring so external changes are not overwritten.",
      ],
    };
  }

  if (options.signal?.aborted || options.job?.cancelled) {
    return {
      status: "rejected",
      code: "CANCELLED",
      reasons: ["Operation cancelled before writing."],
    };
  }

  const targetUpcoming = Array.isArray(diff.targetUpcoming)
    ? diff.targetUpcoming
    : splitAutoplayTail(diff.snapshot.upcoming).userUpcoming;
  const preservedAutoplay =
    freshLive.autoplayTail.length > 0
      ? freshLive.autoplayTail
      : diff.preservedAutoplay || [];

  diff.used = true;
  let journal;
  try {
    journal = beginJournal(
      storage,
      {
        action: "queue-restore",
        snapshotId: diff.snapshot.id,
        accountKey: diff.accountKey,
        requested: targetUpcoming.length,
        phase: "pending",
        startedAt: Number.isFinite(Number(options.nowMs)) ? Number(options.nowMs) : Date.now(),
      },
      journalKey,
    );
  } catch (error) {
    return {
      status: "unknown",
      code: "JOURNAL_FAILED",
      reasons: [error?.message || "Could not verify write journal. Nothing was written."],
    };
  }

  // Execute write ONCE — never auto-retry on error or timeout.
  try {
    await writeQueue({
      accountKey: diff.accountKey,
      current: diff.snapshot.current,
      positionMs: diff.snapshot.positionMs,
      upcoming: targetUpcoming,
      autoplay: preservedAutoplay,
      preserveAutoplay: true,
    });
  } catch (error) {
    const isDefinitelyRefused = error?.unknown === false;
    const errRecord = { unknown: !isDefinitelyRefused };
    const warning = recordFailure(storage, journal, errRecord, journalKey);
    const msg = `${error?.message || "Queue restore write did not complete cleanly."}${warning}`;
    return {
      status: isDefinitelyRefused ? "rejected" : "unknown",
      code: isDefinitelyRefused ? "WRITE_REFUSED" : "WRITE_UNKNOWN",
      reasons: [
        isDefinitelyRefused
          ? msg
          : `${msg} Outcome is unknown and was not retried; inspect Spotify before retrying.`,
      ],
      journal,
    };
  }

  // Post-write readback to verify confirmed vs partial vs unknown.
  let postLive;
  try {
    const rawPost = await readQueue();
    postLive = normalizeLiveQueue(rawPost, diff.accountKey);
  } catch (error) {
    const warning = recordFailure(storage, journal, { unknown: true }, journalKey);
    return {
      status: "unknown",
      code: "READBACK_FAILED",
      reasons: [
        `Write finished, but post-write queue readback failed (${error?.message || "read error"}).${warning} Outcome is unknown and was not retried.`,
      ],
      journal,
    };
  }

  const readback = compareRestoredQueue(
    diff.snapshot.current,
    targetUpcoming,
    postLive,
  );
  const observedSnapshot = createQueueSnapshot({
    id: `observed:${Date.now()}`,
    name: diff.snapshot.name,
    accountKey: diff.accountKey,
    capturedAt: Date.now(),
    current: postLive.current,
    positionMs: postLive.positionMs,
    upcoming: postLive.upcoming,
    revision: postLive.revision || null,
  });

  if (readback.confirmed) {
    journal.phase = "complete";
    try {
      checkpointJournal(storage, journal, journalKey);
    } catch {
      return {
        status: "unknown",
        code: "JOURNAL_CHECKPOINT_FAILED",
        reasons: ["Queue restore confirmed in readback, but the final journal checkpoint failed."],
        value: observedSnapshot,
        readback,
        journal,
      };
    }
    return {
      status: "confirmed",
      value: observedSnapshot,
      readback,
      reasons: [],
      journal,
    };
  }

  journal.phase = "partial";
  try {
    checkpointJournal(storage, journal, journalKey);
  } catch {
    return {
      status: "unknown",
      code: "JOURNAL_CHECKPOINT_FAILED",
      reasons: [...readback.reasons, "The final journal checkpoint failed."],
      value: observedSnapshot,
      readback,
      journal,
    };
  }
  return {
    status: "partial",
    value: observedSnapshot,
    readback,
    reasons: readback.reasons,
    journal,
  };
}

export async function previewQueueUndo(previousDiff, adapter, options = {}) {
  if (!previousDiff?.liveSnapshot) {
    throw new Error("No prior live queue snapshot is available to undo.");
  }
  return previewQueueRestore(previousDiff.liveSnapshot, adapter, options);
}

export class QueueSnapshotStore {
  constructor(storage, key = QUEUE_SNAPSHOTS_KEY) {
    this.storage = storage;
    this.key = key;
  }

  _readAll() {
    try {
      const raw = this.storage?.get?.(this.key);
      const list = Array.isArray(raw)
        ? raw
        : raw && typeof raw === "object" && Array.isArray(raw.snapshots)
          ? raw.snapshots
          : [];
      const valid = [];
      for (const item of list) {
        try {
          valid.push(validateQueueSnapshot(item));
        } catch {
          // Drop corrupt entries safely without crashing reads.
        }
      }
      return valid;
    } catch {
      return [];
    }
  }

  _writeAll(snapshots) {
    const payload = {
      schemaVersion: QUEUE_SNAPSHOT_SCHEMA_VERSION,
      snapshots,
    };
    const bytes = utf8Bytes(JSON.stringify(payload));
    if (bytes > MAX_QUEUE_SNAPSHOT_BYTES) {
      throw new Error("Queue snapshots exceed the maximum storage size budget.");
    }
    this.storage.set(this.key, payload);
    return snapshots;
  }

  list(accountKey) {
    const cleanAccount = normalizeAccountKey(accountKey);
    return this._readAll()
      .filter((s) => s.accountKey === cleanAccount)
      .sort((a, b) => b.capturedAt - a.capturedAt);
  }

  get(id, accountKey) {
    const cleanAccount = normalizeAccountKey(accountKey);
    return (
      this._readAll().find(
        (s) => s.id === id && s.accountKey === cleanAccount,
      ) || null
    );
  }

  save(snapshot) {
    const valid = validateQueueSnapshot(snapshot);
    const others = this._readAll().filter(
      (s) => !(s.id === valid.id && s.accountKey === valid.accountKey),
    );
    const forAccount = [
      valid,
      ...others.filter((s) => s.accountKey === valid.accountKey),
    ].slice(0, MAX_QUEUE_SNAPSHOTS);
    const differentAccount = others.filter(
      (s) => s.accountKey !== valid.accountKey,
    );
    this._writeAll([...forAccount, ...differentAccount]);
    return valid;
  }

  rename(id, accountKey, newName) {
    const cleanAccount = normalizeAccountKey(accountKey);
    const cleanName = String(newName ?? "").replace(/\s+/g, " ").trim().slice(0, 100);
    if (!cleanName) throw new Error("Give the queue snapshot a name.");
    const all = this._readAll();
    const idx = all.findIndex(
      (s) => s.id === id && s.accountKey === cleanAccount,
    );
    if (idx < 0) throw new Error("Queue snapshot not found.");
    const updated = { ...all[idx], name: cleanName };
    all[idx] = updated;
    this._writeAll(all);
    return updated;
  }

  remove(id, accountKey) {
    const cleanAccount = normalizeAccountKey(accountKey);
    const all = this._readAll();
    const next = all.filter(
      (s) => !(s.id === id && s.accountKey === cleanAccount),
    );
    this._writeAll(next);
    return next.filter((s) => s.accountKey === cleanAccount);
  }

  clearAccount(accountKey) {
    const cleanAccount = normalizeAccountKey(accountKey);
    const next = this._readAll().filter((s) => s.accountKey !== cleanAccount);
    this._writeAll(next);
  }
}
