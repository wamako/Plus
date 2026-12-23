import { MAX_ITEMS, finite, idFromUri, requireConfirmation } from "./model.mjs";
import {
  beginJournal,
  checkpointJournal,
  recordFailure,
} from "./write-journal.mjs";

export const PLAYLIST_MERGE_SCHEMA_VERSION = 1;
export const MERGE_MAX_CHUNK_SIZE = 100;
export const MERGE_JOURNAL_KEY = "playlist-merge-v1";
export const BATCH_LIKE_MAX_CHUNK_SIZE = 50;
export const BATCH_LIKE_CAPABILITY_STATUS = "unsupported";

const TRACK_URI_RE = /^spotify:track:[A-Za-z0-9]{22}$/;

function isValidTrackUri(uri) {
  return typeof uri === "string" && TRACK_URI_RE.test(uri.trim());
}

function makeOccurrence(track, occurrence, sourceIndex) {
  return {
    uri: track.uri.trim(),
    occurrence,
    sourceIndex,
    ...(track.title ? { title: String(track.title) } : {}),
    ...(track.artist ? { artist: String(track.artist) } : {}),
    ...(track.album ? { album: String(track.album) } : {}),
    ...(finite(track.durationMs) != null ? { durationMs: finite(track.durationMs) } : {}),
  };
}

export function planPlaylistMerge(
  source = [],
  target = [],
  options = {},
) {
  if (!Array.isArray(source)) throw new Error("Source tracks must be an array.");
  if (!Array.isArray(target)) throw new Error("Target tracks must be an array.");
  if (source.length > MAX_ITEMS) {
    throw new Error(`Source exceeds maximum of ${MAX_ITEMS} tracks.`);
  }

  const preserveSourceDuplicates = Boolean(options.preserveSourceDuplicates);

  const targetCounts = new Map();
  const targetSnapshotUris = [];
  for (const item of target) {
    const uri = typeof item === "string" ? item.trim() : String(item?.uri || "").trim();
    if (!isValidTrackUri(uri)) continue;
    targetSnapshotUris.push(uri);
    targetCounts.set(uri, (targetCounts.get(uri) || 0) + 1);
  }

  const sourceOccurrences = [];
  const targetDuplicates = [];
  const sourceDuplicates = [];
  const fresh = [];
  const invalidSource = [];
  const seenSourceCounts = new Map();

  for (let i = 0; i < source.length; i++) {
    const raw = source[i];
    const normalized =
      typeof raw === "string" ? { uri: raw } : raw && typeof raw === "object" ? raw : null;
    if (!normalized || !isValidTrackUri(normalized.uri)) {
      invalidSource.push({ sourceIndex: i, raw });
      continue;
    }
    const uri = normalized.uri.trim();
    const occIndex = seenSourceCounts.get(uri) || 0;
    seenSourceCounts.set(uri, occIndex + 1);

    const entry = makeOccurrence(normalized, occIndex, i);
    sourceOccurrences.push(entry);

    const inTarget = targetCounts.has(uri);
    const isSourceDup = occIndex > 0;

    if (isSourceDup) {
      sourceDuplicates.push({ ...entry, inTarget });
      if (preserveSourceDuplicates && !inTarget) {
        fresh.push(entry);
      }
    } else if (inTarget) {
      targetDuplicates.push(entry);
    } else {
      fresh.push(entry);
    }
  }

  const allModeList = preserveSourceDuplicates
    ? [...sourceOccurrences]
    : sourceOccurrences.filter((item) => item.occurrence === 0);

  return {
    schemaVersion: PLAYLIST_MERGE_SCHEMA_VERSION,
    preserveSourceDuplicates,
    source: sourceOccurrences,
    targetDuplicates,
    sourceDuplicates,
    fresh,
    invalidSource,
    targetSnapshotUris,
    plannedFreshOnly: [...fresh],
    plannedAll: [...sourceOccurrences],
    plannedAllDeduplicated: allModeList,
    summary: {
      sourceCount: sourceOccurrences.length,
      targetCount: targetSnapshotUris.length,
      targetDuplicateCount: targetDuplicates.length,
      sourceDuplicateCount: sourceDuplicates.length,
      freshCount: fresh.length,
      invalidSourceCount: invalidSource.length,
    },
  };
}

export function needsPlaylistMergeReview(storage, journalKey = MERGE_JOURNAL_KEY) {
  try {
    const prev = storage?.get?.(journalKey);
    return ["pending", "adding", "unknown"].includes(prev?.phase);
  } catch {
    return false;
  }
}

export function acknowledgePlaylistMerge(storage, journalKey = MERGE_JOURNAL_KEY) {
  const prev = storage?.get?.(journalKey);
  if (prev && typeof prev === "object") {
    checkpointJournal(storage, { ...prev, phase: "reviewed" }, journalKey);
  }
}

function sameUriList(a, b) {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false;
  }
  return true;
}

export async function applyPlaylistMerge(
  targetUri,
  plan,
  mode = "fresh-only",
  adapter = null,
  options = {},
) {
  const { uri: validTargetUri } = idFromUri(targetUri, "playlist");
  if (!["fresh-only", "all"].includes(mode)) {
    throw new Error('Merge mode must be "fresh-only" or "all".');
  }
  if (!plan || typeof plan !== "object" || !Array.isArray(plan.source) || !Array.isArray(plan.fresh)) {
    throw new Error("A valid MergePlan from planPlaylistMerge is required.");
  }

  const chunkSize = options.chunkSize ?? MERGE_MAX_CHUNK_SIZE;
  if (!Number.isSafeInteger(chunkSize) || chunkSize < 1 || chunkSize > MERGE_MAX_CHUNK_SIZE) {
    throw new Error(`Chunk size must be an integer between 1 and ${MERGE_MAX_CHUNK_SIZE}.`);
  }

  if (options.confirmationToken !== undefined) {
    requireConfirmation(options.confirmationToken, options.expectedToken);
  }

  const storage = options.storage ?? adapter?.storage ?? null;
  const journalKey = options.journalKey || MERGE_JOURNAL_KEY;

  if (storage && needsPlaylistMergeReview(storage, journalKey)) {
    return {
      status: "unknown",
      code: "PREVIOUS_WRITE_UNKNOWN",
      value: { added: 0, failed: 0 },
      reasons: [
        "The previous playlist merge has an unknown or incomplete outcome. Inspect Spotify and acknowledge it before starting another merge (never auto-retried).",
      ],
    };
  }

  const readTarget =
    typeof adapter?.readTarget === "function"
      ? adapter.readTarget.bind(adapter)
      : typeof adapter?.readPlaylist === "function"
        ? adapter.readPlaylist.bind(adapter)
        : null;
  const addTracks =
    typeof adapter?.addTracks === "function" ? adapter.addTracks.bind(adapter) : null;

  if (!readTarget || !addTracks) {
    return {
      status: "unsupported",
      code: "CAPABILITY_UNAVAILABLE",
      reasons: ["Playlist target read/write capability is not available."],
    };
  }
  if (!storage || typeof storage.get !== "function" || typeof storage.set !== "function") {
    return {
      status: "unsupported",
      code: "STORAGE_UNAVAILABLE",
      reasons: ["Extension storage is required to journal playlist merges safely."],
    };
  }

  // Always re-read target playlist before writing.
  let liveTargetRows;
  try {
    liveTargetRows = await readTarget(validTargetUri);
  } catch (error) {
    return {
      status: "unknown",
      code: "TARGET_REREAD_FAILED",
      value: { added: 0, failed: 0 },
      reasons: [
        `Could not re-read target playlist before writing: ${error?.message || "read failed"}. Nothing was written.`,
      ],
    };
  }
  if (!Array.isArray(liveTargetRows)) {
    return {
      status: "unknown",
      code: "TARGET_REREAD_INVALID",
      value: { added: 0, failed: 0 },
      reasons: ["Target playlist re-read returned an invalid list. Nothing was written."],
    };
  }

  const liveTargetUris = liveTargetRows
    .map((item) => (typeof item === "string" ? item.trim() : String(item?.uri || "").trim()))
    .filter(isValidTrackUri);

  const targetChanged =
    Array.isArray(plan.targetSnapshotUris) &&
    !sameUriList(plan.targetSnapshotUris, liveTargetUris);

  if (options.rejectOnTargetChange && targetChanged) {
    return {
      status: "rejected",
      code: "STALE_TARGET",
      value: { added: 0, failed: 0 },
      reasons: [
        "Target playlist changed externally since preview. Re-plan before merging.",
      ],
    };
  }

  const liveTargetSet = new Set(liveTargetUris);
  let toAdd;
  let skippedOnReread = 0;
  if (mode === "all") {
    toAdd = plan.source.map((item) => idFromUri(item.uri, "track").uri);
  } else {
    toAdd = [];
    for (const item of plan.fresh) {
      const uri = idFromUri(item.uri, "track").uri;
      if (liveTargetSet.has(uri)) {
        skippedOnReread++;
        continue;
      }
      toAdd.push(uri);
    }
  }

  if (toAdd.length === 0) {
    return {
      status: "confirmed",
      value: { added: 0, failed: 0, skippedOnReread, chunks: 0 },
      reasons:
        skippedOnReread > 0
          ? [
              `All ${skippedOnReread} planned track${skippedOnReread === 1 ? " was" : "s were"} already present when re-reading the target playlist. Nothing was written.`,
            ]
          : ["No tracks to add."],
    };
  }

  if (options.signal?.aborted || options.job?.cancelled) {
    return {
      status: "rejected",
      code: "CANCELLED",
      value: { added: 0, failed: toAdd.length },
      reasons: ["Operation cancelled before writing."],
    };
  }

  let journal;
  try {
    journal = beginJournal(
      storage,
      {
        action: "playlist-merge",
        targetUri: validTargetUri,
        mode,
        requested: toAdd.length,
        completed: 0,
        phase: "adding",
        startedAt: Number.isFinite(Number(options.nowMs)) ? Number(options.nowMs) : Date.now(),
      },
      journalKey,
    );
  } catch (error) {
    return {
      status: "unknown",
      code: "JOURNAL_FAILED",
      value: { added: 0, failed: toAdd.length },
      reasons: [error?.message || "Could not verify write journal. Nothing was written."],
    };
  }

  let completed = 0;
  let chunks = 0;
  for (let i = 0; i < toAdd.length; i += chunkSize) {
    if (options.signal?.aborted || options.job?.cancelled) {
      recordFailure(storage, journal, { unknown: false }, journalKey);
      return {
        status: completed > 0 ? "partial" : "rejected",
        code: "CANCELLED",
        value: { added: completed, failed: toAdd.length - completed, skippedOnReread, chunks },
        reasons: ["Operation cancelled between chunks."],
        journal,
      };
    }

    const batch = toAdd.slice(i, i + chunkSize);
    // Execute each chunk ONCE — never auto-retry unknown outcomes.
    try {
      await addTracks(validTargetUri, batch);
    } catch (error) {
      const definitelyRefused = error?.unknown === false;
      const warning = recordFailure(
        storage,
        journal,
        { unknown: !definitelyRefused },
        journalKey,
      );
      const detail = `${error?.message || "Playlist write failed."}${warning}`;
      if (!definitelyRefused) {
        return {
          status: "unknown",
          code: "WRITE_UNKNOWN",
          value: { added: completed, failed: toAdd.length - completed, skippedOnReread, chunks },
          reasons: [
            `${detail} Outcome of chunk ${chunks + 1} is unknown and was not retried; inspect Spotify before repeating.`,
          ],
          journal,
        };
      }
      return {
        status: completed > 0 ? "partial" : "rejected",
        code: "WRITE_REFUSED",
        value: { added: completed, failed: toAdd.length - completed, skippedOnReread, chunks },
        reasons: [detail],
        journal,
      };
    }

    completed += batch.length;
    chunks++;
    journal.completed = completed;
    try {
      checkpointJournal(storage, journal, journalKey);
    } catch {
      return {
        status: "unknown",
        code: "JOURNAL_CHECKPOINT_FAILED",
        value: { added: completed, failed: toAdd.length - completed, skippedOnReread, chunks },
        reasons: [
          "Tracks were added, but the write journal checkpoint could not be verified. Stopping without retrying.",
        ],
        journal,
      };
    }
    options.progress?.({
      completed,
      total: toAdd.length,
      chunks,
    });
  }

  journal.phase = "complete";
  try {
    checkpointJournal(storage, journal, journalKey);
  } catch {
    return {
      status: "unknown",
      code: "JOURNAL_CHECKPOINT_FAILED",
      value: { added: completed, failed: 0, skippedOnReread, chunks },
      reasons: ["All chunks completed, but the final journal checkpoint failed."],
      journal,
    };
  }

  const reasons = [];
  if (skippedOnReread > 0) {
    reasons.push(
      `Skipped ${skippedOnReread} track${skippedOnReread === 1 ? "" : "s"} already added to target before write.`,
    );
  }
  return {
    status: "confirmed",
    value: { added: completed, failed: 0, skippedOnReread, chunks },
    reasons,
    journal,
  };
}

/**
 * Strictly gated, read-only batch-like planner.
 * Computes a preview without invoking any host mutation API.
 */
export function planBatchLikes(tracks = [], options = {}) {
  if (!Array.isArray(tracks)) {
    throw new Error("Tracks must be an array.");
  }
  const action = options.action === "unlike" ? "unlike" : "like";
  const chunkSize =
    Number.isSafeInteger(options.chunkSize) &&
    options.chunkSize >= 1 &&
    options.chunkSize <= MERGE_MAX_CHUNK_SIZE
      ? options.chunkSize
      : BATCH_LIKE_MAX_CHUNK_SIZE;

  const knownLikedSet = new Set();
  const hasKnownLikedSet = options.likedUris != null;
  if (hasKnownLikedSet) {
    for (const uri of options.likedUris) {
      if (isValidTrackUri(uri)) knownLikedSet.add(uri.trim());
    }
  }

  const seenUris = new Set();
  const candidates = [];
  const alreadyInTargetState = [];
  const duplicateInputs = [];
  const unknownLikeState = [];
  const invalid = [];

  for (let i = 0; i < tracks.length; i++) {
    const raw = tracks[i];
    const obj = typeof raw === "string" ? { uri: raw } : raw && typeof raw === "object" ? raw : null;
    if (!obj || !isValidTrackUri(obj.uri)) {
      invalid.push({ index: i, raw });
      continue;
    }
    const uri = obj.uri.trim();
    if (seenUris.has(uri)) {
      duplicateInputs.push({ index: i, uri, title: String(obj.title || ""), artist: String(obj.artist || "") });
      continue;
    }
    seenUris.add(uri);

    const likedState =
      typeof obj.liked === "boolean"
        ? obj.liked
        : hasKnownLikedSet
          ? knownLikedSet.has(uri)
          : null;

    const item = {
      index: i,
      uri,
      title: String(obj.title || ""),
      artist: String(obj.artist || ""),
      liked: likedState,
    };

    if (likedState === null) {
      unknownLikeState.push(item);
      candidates.push(item);
    } else if ((action === "like" && likedState === true) || (action === "unlike" && likedState === false)) {
      alreadyInTargetState.push(item);
    } else {
      candidates.push(item);
    }
  }

  const plannedChunks = [];
  for (let i = 0; i < candidates.length; i += chunkSize) {
    plannedChunks.push(candidates.slice(i, i + chunkSize).map((c) => c.uri));
  }

  return {
    schemaVersion: PLAYLIST_MERGE_SCHEMA_VERSION,
    readOnly: true,
    canApply: false,
    capabilityStatus: BATCH_LIKE_CAPABILITY_STATUS,
    capabilityGate: {
      status: BATCH_LIKE_CAPABILITY_STATUS,
      mutationSupported: false,
      readbackVerified: false,
      reason:
        "Batch like mutations are gated read-only until host like mutation and readback capabilities are independently verified.",
    },
    action,
    chunkSize,
    candidates,
    alreadyLiked: action === "like" ? alreadyInTargetState : [],
    alreadyUnliked: action === "unlike" ? alreadyInTargetState : [],
    duplicateInputs,
    unknownLikeState,
    invalid,
    plannedChunks,
    summary: {
      totalInput: tracks.length,
      candidateCount: candidates.length,
      alreadyInTargetStateCount: alreadyInTargetState.length,
      duplicateInputCount: duplicateInputs.length,
      unknownLikeStateCount: unknownLikeState.length,
      invalidCount: invalid.length,
      chunkCount: plannedChunks.length,
    },
  };
}
