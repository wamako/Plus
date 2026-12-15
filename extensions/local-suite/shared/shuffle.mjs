import { idFromUri, requireConfirmation } from "./model.mjs";
import { beginJournal, checkpointJournal, recordFailure } from "./write-journal.mjs";
import { HOST } from "./build-info.mjs";
const JOURNAL = "shuffle-write-v1";
const HISTORY_KEY = "shuffle-history-v1";
export const SHUFFLE_LIMIT = 10000;
// Fisher-Yates: equal probability for each permutation under a uniform RNG.
// Source occurrences (including duplicate URIs) are kept; no artist weighting.
export function permutation(length, rng = Math.random) {
  if (!Number.isSafeInteger(length) || length < 0 || length > 100000) throw new Error("Invalid shuffle size.");
  const order = Array.from({ length }, (_, i) => i);
  for (let i = length - 1; i > 0; i--) {
    const value = rng();
    if (!Number.isFinite(value) || value < 0 || value >= 1) throw new Error("Invalid random source.");
    const j = Math.floor(value * (i + 1));
    [order[i], order[j]] = [order[j], order[i]];
  }
  return order;
}
export function inversePermutation(order) {
  if (!Array.isArray(order) || order.length > 100000) throw new Error("Invalid shuffle permutation.");
  const inv = new Array(order.length);
  const seen = new Uint8Array(order.length);
  for (let k = 0; k < order.length; k++) {
    const origIdx = order[k];
    if (!Number.isSafeInteger(origIdx) || origIdx < 0 || origIdx >= order.length || seen[origIdx]) {
      throw new Error("Invalid shuffle permutation.");
    }
    seen[origIdx] = 1;
    inv[origIdx] = k;
  }
  return inv;
}
export function shuffleTracks(tracks, rng) { return permutation(tracks.length, rng).map(i => tracks[i]); }
export function comparePlannedObservedOrder(planned, observed) {
  const mode = planned?.mode === "collection" ? "collection" : planned?.mode === "queue" ? "queue" : "unknown";
  const rawTracks = Array.isArray(planned?.tracks) ? planned.tracks : null;
  const totalPlanned = Number.isSafeInteger(planned?.totalPlannedCount) && planned.totalPlannedCount >= (rawTracks?.length || 0)
    ? planned.totalPlannedCount
    : (rawTracks?.length || 0);
  if (!rawTracks || !observed || !Array.isArray(observed.upcoming)) {
    return {
      status: "unknown",
      verificationBasis: "uri",
      reasons: ["Live queue state is unavailable."],
      mode,
      currentMatches: null,
      plannedCount: totalPlanned,
      expectedUpcomingCount: 0,
      observedWindowCount: 0,
      matchingPrefixCount: 0,
      unverifiedTailCount: 0,
      autoplayTailCount: 0,
      planned: [],
      observed: [],
      skipped: [],
      unexpected: [],
    };
  }
  const plannedRows = rawTracks.map((t, idx) => ({
    position: idx + 1,
    uri: String(t?.uri || ""),
    uid: typeof t?.uid === "string" ? t.uid : "",
    isQueued: typeof t?.isQueued === "boolean" ? t.isQueued : null,
    title: String(t?.title || t?.uri || ""),
    artist: String(t?.artist || ""),
    occurrence: Number.isSafeInteger(t?.occurrence) ? t.occurrence : idx,
  }));
  const isCollection = mode === "collection";
  const expectedCurrent = isCollection ? (plannedRows[0] || null) : null;
  const expectedUpcoming = isCollection ? plannedRows.slice(1) : plannedRows;
  const totalExpectedUpcoming = isCollection
    ? Math.max(0, totalPlanned - (expectedCurrent ? 1 : 0))
    : totalPlanned;

  const hasExplicitCurrentField =
    Object.prototype.hasOwnProperty.call(observed, "currentUri") ||
    Object.prototype.hasOwnProperty.call(observed, "currentPresent");
  const observedCurrentUri =
    observed.currentPresent === false
      ? ""
      : typeof observed.currentUri === "string"
        ? observed.currentUri
        : "";
  const observedCurrentUid =
    observed.currentPresent === false || !observedCurrentUri
      ? ""
      : typeof observed.currentUid === "string"
        ? observed.currentUid
        : "";
  const playbackStopped =
    observed.currentPresent === false ||
    (hasExplicitCurrentField && !observedCurrentUri);

  let currentMatches = null;
  let currentMismatchReason = "";
  if (isCollection) {
    if (expectedCurrent) {
      if (!observedCurrentUri) {
        currentMatches = false;
        currentMismatchReason = "Playback is stopped (no active current track in readback).";
      } else if (observedCurrentUri !== expectedCurrent.uri) {
        currentMatches = false;
        currentMismatchReason = "Current track differs from the planned track.";
      } else {
        currentMatches = true;
      }
    } else if (playbackStopped) {
      currentMatches = false;
      currentMismatchReason = "Playback is stopped (no active current track in readback).";
    }
  } else if (playbackStopped) {
    currentMatches = false;
    currentMismatchReason = "Playback is stopped (no active current track in readback).";
  } else if (planned?.currentUri) {
    if (!observedCurrentUri) {
      currentMatches = false;
      currentMismatchReason = "Playback is stopped (no active current track in readback).";
    } else if (observedCurrentUri !== planned.currentUri) {
      currentMatches = false;
      currentMismatchReason = "Current track differs from the planned track.";
    } else if (planned.currentUid && observedCurrentUid && observedCurrentUid !== planned.currentUid) {
      currentMatches = false;
      currentMismatchReason = "Current track occurrence changed since the shuffle was applied.";
    } else {
      currentMatches = true;
    }
  }

  const cleanObserved = observed.upcoming
    .filter((item) => item && item.uri !== "spotify:delimiter" && item.uri !== "spotify:meta:delimiter")
    .map((item, idx) => {
      const isQueued = Boolean(item.isQueued || item.metadata?.is_queued === "true" || item.provider === "queue");
      const provider = String(item.provider || (isQueued ? "queue" : "context"));
      return {
        position: idx + 1,
        uri: String(item.uri || ""),
        uid: String(item.uid || ""),
        title: String(item.title || item.metadata?.title || item.uri || ""),
        artist: String(item.artist || item.metadata?.artist_name || ""),
        provider,
        isQueued,
      };
    });

  const windowSize = Math.min(expectedUpcoming.length, cleanObserved.length);
  const windowItems = cleanObserved.slice(0, windowSize);
  const tailStart = Math.max(expectedUpcoming.length, totalExpectedUpcoming);
  const tailItems = cleanObserved.slice(tailStart);
  const autoplayTailCount = tailItems.filter((item) => item.provider === "autoplay").length;
  const extraNonAutoplayTailCount = tailItems.length - autoplayTailCount;

  const upcomingWindowHasUids =
    !isCollection &&
    expectedUpcoming.slice(0, windowSize).every((item) => Boolean(item.uid)) &&
    windowItems.every((item) => Boolean(item.uid));
  const itemsMatch = (planItem, obsItem) => {
    if (!planItem || !obsItem || planItem.uri !== obsItem.uri) return false;
    if (upcomingWindowHasUids && planItem.uid && obsItem.uid) {
      return planItem.uid === obsItem.uid;
    }
    return true;
  };
  const itemIdentityKey = (item) =>
    upcomingWindowHasUids && item?.uid ? `${item.uri}#${item.uid}` : item?.uri || "";

  let matchingPrefixCount = 0;
  while (
    matchingPrefixCount < windowSize &&
    itemsMatch(expectedUpcoming[matchingPrefixCount], windowItems[matchingPrefixCount])
  ) {
    matchingPrefixCount++;
  }

  const skipped = [];
  const unexpected = [];
  let planCursor = 0;
  const LOOKAHEAD = 32;

  for (let obsIdx = 0; obsIdx < windowItems.length; obsIdx++) {
    const obsItem = windowItems[obsIdx];
    if (planCursor < expectedUpcoming.length && itemsMatch(expectedUpcoming[planCursor], obsItem)) {
      planCursor++;
      continue;
    }
    let matchIdx = -1;
    const maxSearch = Math.min(expectedUpcoming.length, planCursor + LOOKAHEAD);
    for (let k = planCursor + 1; k < maxSearch; k++) {
      if (itemsMatch(expectedUpcoming[k], obsItem)) {
        matchIdx = k;
        break;
      }
    }
    if (matchIdx > planCursor) {
      const remainingObsCounts = new Map();
      for (let r = obsIdx + 1; r < windowItems.length; r++) {
        const key = itemIdentityKey(windowItems[r]);
        remainingObsCounts.set(key, (remainingObsCounts.get(key) || 0) + 1);
      }
      let allMissingFromRemaining = true;
      for (let s = planCursor; s < matchIdx; s++) {
        const candKey = itemIdentityKey(expectedUpcoming[s]);
        if ((remainingObsCounts.get(candKey) || 0) > 0) {
          allMissingFromRemaining = false;
          break;
        }
      }
      if (allMissingFromRemaining) {
        for (let s = planCursor; s < matchIdx; s++) {
          skipped.push(expectedUpcoming[s]);
        }
        planCursor = matchIdx + 1;
        continue;
      }
    }
    unexpected.push(obsItem);
  }

  if (!isCollection && planCursor < expectedUpcoming.length && cleanObserved.length < expectedUpcoming.length && unexpected.length === 0) {
    for (let s = planCursor; s < expectedUpcoming.length; s++) {
      skipped.push(expectedUpcoming[s]);
    }
    planCursor = expectedUpcoming.length;
  }

  const unverifiedTailCount = Math.max(0, totalExpectedUpcoming - Math.max(windowSize, planCursor));
  const currentHasOccurrenceUid = Boolean(
    !isCollection &&
      (!planned?.currentUri || (planned.currentUid && observedCurrentUid && planned.currentUid === observedCurrentUid)),
  );
  const verificationBasis =
    !isCollection &&
    upcomingWindowHasUids &&
    currentHasOccurrenceUid &&
    unverifiedTailCount === 0
      ? "occurrence"
      : "uri";

  const reasons = [];
  if (currentMatches === false) {
    reasons.push(currentMismatchReason || "Current track differs from the planned track.");
  }
  if (skipped.length > 0) reasons.push(`${skipped.length} planned song${skipped.length === 1 ? "" : "s"} skipped in observed window.`);
  if (unexpected.length > 0) reasons.push(`${unexpected.length} unexpected or reordered song${unexpected.length === 1 ? "" : "s"} observed.`);
  if (totalExpectedUpcoming > 0 && windowSize === 0) reasons.push("Spotify exposed zero upcoming songs for verification.");
  if (extraNonAutoplayTailCount > 0) reasons.push(`${extraNonAutoplayTailCount} non-Autoplay extra song${extraNonAutoplayTailCount === 1 ? "" : "s"} follow the selection.`);
  if (unverifiedTailCount > 0) reasons.push(`${unverifiedTailCount} planned song${unverifiedTailCount === 1 ? " lies" : "s lie"} beyond Spotify's exposed queue window.`);

  const queueSizeMatches = isCollection || cleanObserved.length >= expectedUpcoming.length;
  const confirmed =
    currentMatches !== false &&
    (totalExpectedUpcoming === 0 || windowSize > 0) &&
    queueSizeMatches &&
    matchingPrefixCount === windowSize &&
    skipped.length === 0 &&
    unexpected.length === 0 &&
    extraNonAutoplayTailCount === 0;

  return {
    status: confirmed ? "confirmed" : "partial",
    verificationBasis,
    reasons,
    mode,
    currentMatches,
    plannedCount: totalPlanned,
    expectedUpcomingCount: totalExpectedUpcoming,
    observedWindowCount: windowSize,
    matchingPrefixCount,
    unverifiedTailCount,
    autoplayTailCount,
    planned: plannedRows,
    observed: cleanObserved,
    skipped,
    unexpected,
  };
}
// A range is always explicit; changing it must invalidate any prepared ticket.
export function playbackRange(total, size, part = 0) {
  if (!Number.isSafeInteger(total) || total < 0 || total > 100000 ||
      ![20, SHUFFLE_LIMIT].includes(size) || !Number.isSafeInteger(part) || part < 0)
    throw new Error("Invalid playback range.");
  const count = Math.ceil(total / size), selected = Math.min(part, Math.max(0, count - 1));
  return { count, part: selected, from: selected * size, to: Math.min(total, (selected + 1) * size) };
}
export function mismatchSummary(value) {
  const position = value?.firstMismatchUpcomingPosition;
  if (value?.mode !== "collection" || value?.errorCode !== "SP_SHUFFLE_UNCONFIRMED_ORDER" ||
      !Number.isSafeInteger(position) || position < 1 || position > SHUFFLE_LIMIT) return "";
  return `First mismatch: upcoming position ${position} (song ${position + 1} in this preview). ` +
    "This does not establish whether Spotify skipped, substituted or reordered the song. Check this position in Spotify and copy the diagnostics.";
}

const check = job => { if (job?.cancelled) throw new Error("Operation cancelled."); };
const known = {
  MANUAL_QUEUE: "There are manually queued songs. Clear or play them in Spotify before starting a collection shuffle. Nothing was started.",
  OBSERVER_READY: "Spotify’s queue listener could not start. No command was sent. Load a new preview.",
  QUEUE_LAYOUT: "Spotify’s queue sections could not be read safely. Open its queue, then load a new preview.",
  PLAYER_READY: "Start a song from an album or playlist in Spotify, then prepare a new Shuffle+ preview.",
  PLAY_REFUSED: "Spotify’s native player refused this playback command. Check playback permissions and prepare a new preview.",
  READY: "Start Spotify playback once, then reopen Shuffle+ and load a new preview.",
  PREPARE: `The native playback protocol could not be prepared. Check that R${HOST} is active.`,
  SHUFFLE_ON: "Turn off Spotify's shuffle in the player before reshuffling the upcoming queue.",
  STALE: "Playback or the queue changed. Load a new preview before applying it.",
  STALE_ORDER: "The current song, history, or upcoming song order changed. Load a new preview before applying it.",
  STALE_OWNER: "Spotify replaced its queue service. Load a new preview before applying it.",
  STALE_OPTIONS: "Spotify’s shuffle setting changed. Load a new preview before applying it.",
  STALE_PLAYER: "Spotify replaced its playback service. Load a new preview before applying it.",
  EXPIRED: "This preview expired. Prepare a new one; previews last two minutes.",
  INPUT: "The shuffle preview was invalid. Prepare a new preview.",
  LIMIT: "Shuffle+ applies 1–10,000 songs at a time. Choose a playback range for a larger collection.",
  UNSUPPORTED_ITEM: "This queue contains non-song items. Use a music-only queue or load a collection.",
  FORBIDDEN: "Spotify refused this playback order. Check this account's playback permissions.",
  NOT_FOUND: "Spotify could not play this collection.",
  CONFLICT: "Spotify rejected the queue update. Refresh the queue and prepare a new preview.",
};
export function shuffleError(error, mutation = false) {
  const code = /\bSP_SHUFFLE_([A-Z_]+)\b/.exec(String(error?.message || ""))?.[1];
  const unconfirmed = {
    SEQUENCE_CHANGED: "Playback or the queue changed after the first song started. The remaining selection was not confirmed. Inspect Spotify before trying again.",
    SEQUENCE_REFUSED: "The first song started, but Spotify refused the remaining queue. Inspect playback before trying again.",
    UNCONFIRMED_INITIAL_STATE: "Spotify’s queue listener did not supply its initial state in time. The pending command was not sent. Inspect playback before trying again.",
    UNCONFIRMED_DEADLINE: "The shuffle reached its time limit without full confirmation. Inspect playback before trying again.",
    UNCONFIRMED_NO_CHANGE: "Spotify acknowledged the queue edit, but the observed queue stayed unchanged. Inspect playback before trying again.",
    UNCONFIRMED_ORDER: "Spotify acknowledged the edit, but its observed song order did not match the preview. Inspect playback before trying again.",
    UNCONFIRMED_READBACK: "The queue listener could not confirm the result. Inspect playback before trying again.",
  };
  const result = new Error(unconfirmed[code] || (code === "UNCONFIRMED" ? "Spotify acknowledged the command, but its player and queue did not confirm the previewed order. Inspect playback before trying again." : known[code]) || (mutation
    ? "The native shuffle did not return a confirmed result. Inspect playback before trying again."
    : `Shuffle+ needs the R${HOST} playback adapter. Repatch Spotify with the R${HOST} module, then restart it.`));
  if (code) result.message += ` [SP_SHUFFLE_${code}]`;
  result.unknown = mutation && !known[code];
  return result;
}
export function safeDiagnostics(value) {
  if (!value || value.host !== HOST) throw new Error(`No R${HOST} shuffle diagnostics are available yet.`);
  const out = {host:HOST};
  const enums = {mismatchItemKind:["none","track","delimiter","other"],mismatchProvider:["none","empty","queue","context","autoplay","other"],mode:["queue","collection"],outcome:["not_sent","unknown","confirmed","refused"],requestFormat:["first-track-explicit-queue"],reply:["success","refused"],readbackError:["schema","stream"],stage:["first-track","selected-queue","complete"],readbackStep:["first-initial","first-confirm","selected-initial","selected-confirm","queue-initial","queue-confirm","complete"],playReply:["success","refused"],queueReply:["success","refused"]};
  for (const [key, allowed] of Object.entries(enums)) if (allowed.includes(value[key])) out[key] = value[key];
  for (const key of ["expectedAtMismatchSeenLater","observedIsOrderedSubsequence","mismatchIsQueued","firstInitialStateReceived","queueInitialStateReceived","initialStateTimedOut","playSent","firstTrackConfirmed","queueSent","sent","nativeEditorOptions","queueUnchanged","revisionChanged","currentMatches","historyMatches","uriOrderMatches","uidOrderMatches","visibleOrderMatches","observerStartedBeforeDispatch","observerDisposed","currentPresent","currentUriMatches","currentUidAssigned","selectionPrefixMatches","selectionCompleteInWindow","autoplayTailOnly"])
    if (typeof value[key] === "boolean") out[key] = value[key];
  for (const key of ["firstMismatchUpcomingPosition","observedAtMismatchSelectionPosition","skippedSelectionPositions","unexpectedObservedCount","firstObserverEvents","queueObserverEvents","queuedRequestCount","eventsObserved","postDispatchEvents","expectedTrackCount","expectedNextCount","queuedSlots","observedNextCount","expectedUpcomingCount","matchingUpcomingPrefixCount","autoplayInSelectionCount","autoplayTailCount","contextTailCount","queuedTailCount","otherTailCount","delimiterTailCount"])
    if (Number.isSafeInteger(value[key]) && value[key] >= 0 && value[key] <= 100000) out[key] = value[key];
  if (typeof value.errorCode === "string" && /^SP_SHUFFLE_[A-Z_]+$/.test(value.errorCode)) out.errorCode = value.errorCode;
  return out;
}
export class ShuffleClient {
  constructor(api) { this.api = api; }
  async capabilities(job) {
    check(job);
    let value;
    try {
      value = await this.api.ShufflePlus.capabilities();
      if (value?.version !== 1 || !Number.isSafeInteger(value?.host) || value.host < HOST || value?.queueRevision !== "observer-initial-cas" || value?.queueEntryProvider !== "native-factory-default" || value?.observerReadiness !== "await-initial-state" || value?.collectionVerification !== "provider-aware-autoplay" || value?.collectionMode !== "first-track-explicit-queue" || value?.route !== "native-play-and-setqueue" || value?.queueMode !== "native-editor-options" || value?.limit !== SHUFFLE_LIMIT) throw new Error();
    } catch (error) { throw shuffleError(error); }
    check(job);
    return value;
  }
  async diagnostics(job) {
    check(job);
    const value = await this.api.ShufflePlus.diagnostics();
    return safeDiagnostics(value);
  }
  async copyDiagnostics(job) {
    check(job);
    if (!await this.api.ShufflePlus.copyDiagnostics()) throw new Error("Run a shuffle first, then copy its diagnostics before restarting Spotify.");
    return true;
  }
  validate(value, count, mode) {
    if (typeof value?.ticket !== "string" || !/^[a-f0-9-]{36}$/.test(value.ticket) ||
        value.mode !== mode || value.count !== count || count < 1 || count > SHUFFLE_LIMIT)
      throw new Error("The native shuffle preview was incomplete. Nothing was applied.");
  }
  async queue(job, rng) {
    await this.capabilities(job);
    let value;
    try { value = await this.api.ShufflePlus.previewQueue(); } catch (error) { throw shuffleError(error); }
    check(job);
    if (!Array.isArray(value?.tracks)) throw new Error("The queue preview was incomplete.");
    this.validate(value, value.tracks.length, "queue");
    value.tracks.forEach(t => idFromUri(t.uri, "track"));
    const hasSectionFlags = value.tracks.every((t) => typeof t?.isQueued === "boolean");
    const queuedSlots = hasSectionFlags ? value.tracks.filter((t) => t.isQueued === true).length : null;
    const originalTracks = value.tracks.map((t, i) => ({
      ...t,
      uid: typeof t?.uid === "string" ? t.uid : "",
      ...(typeof t?.isQueued === "boolean" ? { isQueued: t.isQueued } : {}),
      occurrence: Number.isSafeInteger(t?.occurrence) ? t.occurrence : i,
    }));
    const order = permutation(value.tracks.length, rng);
    const shuffledTracks = order.map((srcIdx, outIdx) => {
      const src = originalTracks[srcIdx];
      return {
        ...src,
        ...(queuedSlots !== null ? { isQueued: outIdx < queuedSlots } : {}),
      };
    });
    return {
      ...value,
      snapshotCurrentPresent:
        typeof value.currentPresent === "boolean"
          ? value.currentPresent
          : Boolean(typeof value.currentUri === "string" && value.currentUri),
      snapshotCurrentUri: typeof value.currentUri === "string" && value.currentUri ? value.currentUri : null,
      snapshotCurrentUid: typeof value.currentUid === "string" ? value.currentUid : "",
      originalTracks,
      order,
      tracks: shuffledTracks,
      used: false,
    };
  }
  async collection(tracks, context, job) {
    await this.capabilities(job);
    if (!tracks.length || tracks.length > SHUFFLE_LIMIT) throw new Error(known.LIMIT);
    const uris = tracks.map(t => idFromUri(t.uri, "track").uri);
    let value;
    try { value = await this.api.ShufflePlus.prepare(context, uris); } catch (error) { throw shuffleError(error); }
    check(job); this.validate(value, tracks.length, "collection");
    return { ...value, tracks: [...tracks], order: tracks.map((_, i) => i), used: false };
  }
  previous() { return this.api.Platform.Storage.get(JOURNAL); }
  lastOrderRecord() {
    try {
      const raw = this.api.Platform.Storage.get(HISTORY_KEY);
      return raw && typeof raw === "object" ? raw : null;
    } catch {
      return null;
    }
  }
  async readbackOrder(job) {
    check(job);
    const record = this.lastOrderRecord();
    if (!record || !Array.isArray(record.plannedTracks)) {
      throw new Error("Apply a shuffle first to inspect planned and observed order.");
    }
    let observedSnapshot = null;
    if (typeof this.api.ShufflePlus?.readback === "function") {
      try {
        const snap = await this.api.ShufflePlus.readback();
        check(job);
        if (snap && Array.isArray(snap.upcoming)) {
          const currentPresent =
            snap.currentPresent === false
              ? false
              : Boolean(typeof snap.currentUri === "string" && snap.currentUri);
          observedSnapshot = {
            currentPresent,
            currentUri: currentPresent && typeof snap.currentUri === "string" ? snap.currentUri : "",
            currentUid: currentPresent && typeof snap.currentUid === "string" ? snap.currentUid : "",
            upcoming: snap.upcoming,
          };
        }
      } catch {
        observedSnapshot = null;
      }
      return comparePlannedObservedOrder(
        {
          mode: record.mode,
          currentUri: record.capturedCurrentUri,
          currentUid: record.capturedCurrentUid,
          tracks: record.plannedTracks,
          totalPlannedCount: record.totalPlannedCount,
        },
        observedSnapshot,
      );
    }

    const hasQueueGet = typeof this.api.Queue?.get === "function";
    const hasUpNextGet = typeof this.api.UpNext?.get === "function";
    if (hasQueueGet || hasUpNextGet) {
      try {
        const qSnap = hasQueueGet ? this.api.Queue.get() : null;
        const uSnap = hasUpNextGet ? this.api.UpNext.get() : null;
        if (qSnap || uSnap) {
          const fallbackCurrent = uSnap?.current || qSnap?.current || null;
          const fallbackCurrentUri = typeof fallbackCurrent?.uri === "string" ? fallbackCurrent.uri : "";
          const fallbackCurrentUid = typeof fallbackCurrent?.uid === "string" ? fallbackCurrent.uid : "";
          const combined = [];
          const seenUids = new Set();
          for (const item of qSnap?.next || []) {
            if (!item?.uri) continue;
            if (item.uid) seenUids.add(item.uid);
            combined.push({ ...item, isQueued: true, provider: item.provider || "queue" });
          }
          for (const item of uSnap?.next || []) {
            if (!item?.uri) continue;
            if (item.uid && seenUids.has(item.uid)) continue;
            combined.push({
              ...item,
              isQueued: Boolean(item.metadata?.is_queued === "true"),
              provider: item.provider || "context",
            });
          }
          observedSnapshot = {
            currentPresent: Boolean(fallbackCurrentUri),
            currentUri: fallbackCurrentUri,
            currentUid: fallbackCurrentUid,
            upcoming: combined,
          };
        }
      } catch {
        observedSnapshot = null;
      }
    } else if (record.mode === "queue" && typeof this.api.ShufflePlus?.previewQueue === "function") {
      try {
        const snap = await this.api.ShufflePlus.previewQueue();
        check(job);
        if (Array.isArray(snap?.tracks)) {
          const currentPresent =
            snap.currentPresent === false
              ? false
              : Boolean(typeof snap.currentUri === "string" && snap.currentUri);
          observedSnapshot = {
            currentPresent,
            currentUri: currentPresent && typeof snap.currentUri === "string" ? snap.currentUri : "",
            currentUid: currentPresent && typeof snap.currentUid === "string" ? snap.currentUid : "",
            upcoming: snap.tracks,
          };
        }
      } catch {
        observedSnapshot = null;
      }
    }
    return comparePlannedObservedOrder(
      {
        mode: record.mode,
        currentUri: record.capturedCurrentUri,
        currentUid: record.capturedCurrentUid,
        tracks: record.plannedTracks,
        totalPlannedCount: record.totalPlannedCount,
      },
      observedSnapshot,
    );
  }
  async previewUndo(job) {
    check(job);
    if (this.needsReview()) {
      throw new Error("Inspect the previous shuffle's playback and acknowledge it before starting another.");
    }
    const record = this.lastOrderRecord();
    if (!record || !Array.isArray(record.plannedTracks)) {
      throw new Error("No completed shuffle is available to undo.");
    }
    if (record.undone) {
      throw new Error("The last queue shuffle was already undone.");
    }
    if (record.mode !== "queue" || !Array.isArray(record.inverseOrder)) {
      throw new Error("Only upcoming-queue shuffles can be undone in place. Collection shuffles start new playback and do not overwrite active sessions.");
    }
    const hasRecordedCurrentIdentity =
      record.capturedCurrentPresent !== false &&
      typeof record.capturedCurrentUri === "string" &&
      record.capturedCurrentUri.length > 0 &&
      typeof record.capturedCurrentUid === "string" &&
      record.capturedCurrentUid.length > 0;
    const hasRecordedTrackOccurrences =
      record.plannedTracks.length > 0 &&
      record.plannedTracks.every(
        (t) =>
          typeof t?.uri === "string" &&
          t.uri.length > 0 &&
          typeof t?.uid === "string" &&
          t.uid.length > 0 &&
          typeof t?.isQueued === "boolean",
      );
    if (!hasRecordedCurrentIdentity || !hasRecordedTrackOccurrences) {
      throw new Error("The saved shuffle record lacks occurrence identities needed to undo safely. Load a new queue preview instead.");
    }

    await this.capabilities(job);

    if (this.api.Player !== undefined) {
      if (typeof this.api.Player?.getState !== "function") {
        throw new Error("Playback state is unavailable. Undo was blocked.");
      }
      let pState;
      try {
        pState = this.api.Player.getState();
      } catch {
        throw new Error("Playback state could not be read. Undo was blocked.");
      }
      if (!pState || typeof pState !== "object") {
        throw new Error("Playback state could not be read. Undo was blocked.");
      }
      if (typeof pState.trackUri !== "string" || !pState.trackUri) {
        throw new Error("Playback is stopped. Undo was blocked so external changes are not overwritten.");
      }
      if (
        pState.trackUri !== record.capturedCurrentUri ||
        (typeof pState.uid === "string" && pState.uid.length > 0 && pState.uid !== record.capturedCurrentUid)
      ) {
        throw new Error("Playback advanced or changed externally since the last queue shuffle. Undo was blocked so external changes are not overwritten.");
      }
    }

    let live;
    try {
      live = await this.api.ShufflePlus.previewQueue();
    } catch (error) {
      throw shuffleError(error);
    }
    check(job);
    if (!Array.isArray(live?.tracks)) throw new Error("The queue preview was incomplete.");
    this.validate(live, live.tracks.length, "queue");

    if (
      live.currentPresent !== true ||
      typeof live.currentUri !== "string" ||
      !live.currentUri ||
      typeof live.currentUid !== "string" ||
      !live.currentUid
    ) {
      throw new Error("Playback is stopped or playback state is missing from the native queue snapshot. Undo was blocked.");
    }
    if (live.currentUri !== record.capturedCurrentUri || live.currentUid !== record.capturedCurrentUid) {
      throw new Error("Playback advanced or changed externally since the last queue shuffle. Undo was blocked so external changes are not overwritten.");
    }
    if (
      live.tracks.length !== record.plannedTracks.length ||
      live.tracks.some((t, idx) => {
        const expected = record.plannedTracks[idx];
        return (
          !t ||
          typeof t.uid !== "string" ||
          !t.uid ||
          typeof t.isQueued !== "boolean" ||
          t.uri !== expected.uri ||
          t.uid !== expected.uid ||
          t.isQueued !== expected.isQueued
        );
      })
    ) {
      throw new Error("The upcoming queue changed externally since the last shuffle. Undo was blocked so external changes are not overwritten.");
    }
    live.tracks.forEach((t) => idFromUri(t.uri, "track"));
    const order = [...record.inverseOrder];
    const queuedSlots = live.tracks.filter((t) => t.isQueued === true).length;
    const originalTracks = live.tracks.map((t, i) => ({
      ...t,
      uid: t.uid,
      isQueued: t.isQueued,
      occurrence: i,
    }));
    return {
      ...live,
      snapshotCurrentPresent: true,
      snapshotCurrentUri: live.currentUri,
      snapshotCurrentUid: live.currentUid,
      originalTracks,
      order,
      tracks: order.map((srcIdx, outIdx) => ({
        ...originalTracks[srcIdx],
        isQueued: outIdx < queuedSlots,
      })),
      isUndo: true,
      undoOperationId: record.operationId,
      used: false,
    };
  }
  needsReview() { return ["pending", "unknown"].includes(this.previous()?.phase); }
  acknowledge() {
    const previous = this.previous();
    if (previous) checkpointJournal(this.api.Platform.Storage, { ...previous, phase: "reviewed" }, JOURNAL);
  }
  async apply(plan, token, expected, job) {
    requireConfirmation(token, expected); check(job);
    if (this.needsReview()) throw new Error("Inspect the previous shuffle's playback and acknowledge it before starting another.");
    if (plan.used) throw new Error("This confirmation was already used. Load a new preview.");
    plan.used = true;
    const hasPlanSnapshotCurrent =
      plan.mode === "queue" &&
      (typeof plan.snapshotCurrentPresent === "boolean" || typeof plan.snapshotCurrentUri === "string");
    let capturedCurrentPresent = false;
    let capturedCurrentUri = null;
    let capturedCurrentUid = "";
    if (hasPlanSnapshotCurrent) {
      capturedCurrentPresent = Boolean(plan.snapshotCurrentPresent && plan.snapshotCurrentUri);
      capturedCurrentUri = capturedCurrentPresent ? plan.snapshotCurrentUri : null;
      capturedCurrentUid =
        capturedCurrentPresent && typeof plan.snapshotCurrentUid === "string" ? plan.snapshotCurrentUid : "";
    } else if (plan.mode === "collection") {
      capturedCurrentUri = plan.tracks?.[0]?.uri || null;
      capturedCurrentPresent = Boolean(capturedCurrentUri);
    }
    const journal = beginJournal(this.api.Platform.Storage,
      { ticket: plan.ticket, mode: plan.mode, requested: plan.count, phase: "pending", startedAt: Date.now() }, JOURNAL);
    try {
      const result = await this.api.ShufflePlus.apply(plan.ticket, plan.order);
      if (result?.applied !== plan.count || result?.verification !== "visible-order") throw new Error("Invalid native acknowledgment");
      if (plan.mode === "collection" && (!Number.isSafeInteger(result.autoplayTailCount) || result.autoplayTailCount < 0 || typeof result.selectionCompleteInWindow !== "boolean" || (result.autoplayTailCount > 0 && !result.selectionCompleteInWindow))) throw new Error("Invalid native selection verification");
      journal.phase = "complete";
      checkpointJournal(this.api.Platform.Storage, journal, JOURNAL);
      try {
        const compact = (t, i, keepLabels = true) => ({
          uri: String(t?.uri || ""),
          ...(typeof t?.uid === "string" && t.uid ? { uid: t.uid } : {}),
          ...(typeof t?.isQueued === "boolean" ? { isQueued: t.isQueued } : {}),
          ...(keepLabels ? {
            title: String(t?.title || t?.uri || "").slice(0, 180),
            artist: String(t?.artist || "").slice(0, 140),
          } : {}),
          occurrence: Number.isSafeInteger(t?.occurrence) ? t.occurrence : i,
        });
        const keepLabels = (plan.tracks?.length || 0) <= 1000;
        if (plan.isUndo) {
          this.api.Platform.Storage.set(HISTORY_KEY, {
            version: 2,
            operationId: journal.operationId,
            undoneOperationId: plan.undoOperationId || "",
            mode: "queue",
            recordedAt: journal.startedAt,
            capturedCurrentPresent,
            capturedCurrentUri,
            capturedCurrentUid,
            totalPlannedCount: plan.count,
            plannedTracks: (plan.tracks || []).map((t, i) => compact(t, i, keepLabels)),
            originalTracks: null,
            appliedOrder: null,
            inverseOrder: null,
            undone: true,
          });
        } else {
          const sourceOriginal = plan.mode === "queue" && Array.isArray(plan.originalTracks)
            ? plan.originalTracks
            : null;
          const plannedSlice = plan.mode === "collection"
            ? (plan.tracks || []).slice(0, SHUFFLE_LIMIT)
            : (plan.tracks || []).map((t, idx) => ({
                ...t,
                occurrence: sourceOriginal && Number.isSafeInteger(plan.order?.[idx])
                  ? (sourceOriginal[plan.order[idx]]?.occurrence ?? plan.order[idx])
                  : idx,
              }));
          this.api.Platform.Storage.set(HISTORY_KEY, {
            version: 2,
            operationId: journal.operationId,
            mode: plan.mode,
            recordedAt: journal.startedAt,
            capturedCurrentPresent,
            capturedCurrentUri,
            capturedCurrentUid,
            totalPlannedCount: plan.count,
            plannedTracks: plannedSlice.map((t, i) => compact(t, i, keepLabels)),
            originalTracks: sourceOriginal ? sourceOriginal.map((t, i) => compact(t, i, keepLabels)) : null,
            appliedOrder: plan.mode === "queue" && Array.isArray(plan.order) ? [...plan.order] : null,
            inverseOrder: plan.mode === "queue" && Array.isArray(plan.order) ? inversePermutation(plan.order) : null,
            undone: false,
          });
        }
      } catch {
        // Best-effort history persistence must never invalidate a confirmed native write.
      }
      return result;
    } catch (error) {
      const failure = shuffleError(error, true);
      try { journal.diagnostics = await this.diagnostics(); } catch {}
      const detail = mismatchSummary(journal.diagnostics);
      if (detail) failure.message += ` ${detail}`;
      failure.message += recordFailure(this.api.Platform.Storage, journal, failure, JOURNAL);
      throw failure;
    }
  }
}
