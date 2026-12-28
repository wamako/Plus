import { clean } from "./model.mjs";
import { MAX_LISTENING_SESSIONS } from "./stats.mjs";

export const LISTENBRAINZ_QUEUE_KEY = "@suite/listenbrainz-queue-v1";
export const LISTENBRAINZ_STATUS_KEY = "@listenbrainz/status";
export const LISTENBRAINZ_TOKEN_KEY = "@listenbrainz/token";
export const LISTENBRAINZ_SUBMIT_KEY = "@listenbrainz/submit";
export const LISTENBRAINZ_SUBMIT_RESULT_KEY = "@listenbrainz/submit-result";
export const LISTENBRAINZ_IMPORT_SOURCE = "listenbrainz-import";

export const MAX_PENDING_LISTENS = 500;
export const MAX_BATCH_SIZE = 50;
export const MAX_SEEN_EVENT_IDS = 2000;
export const MAX_RETAINED_TERMINAL_ITEMS = 200;
export const MAX_IMPORT_BYTES = 2 * 1024 * 1024;
export const IMPORT_DEDUP_WINDOW_MS = 120_000;
export const QUALIFY_FOUR_MINUTES_MS = 240_000;
export const MIN_RETRY_AFTER_MS = 1_000;
export const MAX_RETRY_AFTER_MS = 300_000;
export const DEFAULT_BASE_BACKOFF_MS = 5_000;
export const DEFAULT_POLL_INTERVAL_MS = 50;
export const DEFAULT_POLL_TIMEOUT_MS = 20_000;

const SPOTIFY_TRACK_URI_RE = /^spotify:track:([A-Za-z0-9]+)$/;
const SPOTIFY_TRACK_URL_RE = /^https?:\/\/open\.spotify\.com\/track\/([A-Za-z0-9]+)(?:[/?#].*)?$/i;
const VALID_TOKEN_RE = /^[A-Za-z0-9._~+/-]+=*$/;

function parseMaybeJson(value) {
  if (value == null) return null;
  if (typeof value === "object") return value;
  if (typeof value === "string") {
    const trimmed = value.trim();
    if (!trimmed) return null;
    try {
      return JSON.parse(trimmed);
    } catch {
      return null;
    }
  }
  return null;
}

function utf8ByteLength(text) {
  const s = String(text ?? "");
  if (typeof TextEncoder !== "undefined") {
    return new TextEncoder().encode(s).length;
  }
  if (typeof Buffer !== "undefined") {
    return Buffer.byteLength(s, "utf8");
  }
  return s.length * 2;
}

function clampRetryMs(ms) {
  const n = Number(ms);
  if (!Number.isFinite(n) || n <= 0) return DEFAULT_BASE_BACKOFF_MS;
  return Math.max(MIN_RETRY_AFTER_MS, Math.min(MAX_RETRY_AFTER_MS, Math.round(n)));
}

export function extractSpotifyTrackId(uriOrUrl) {
  const raw = String(uriOrUrl || "").trim();
  const uriMatch = SPOTIFY_TRACK_URI_RE.exec(raw);
  if (uriMatch) return uriMatch[1];
  const urlMatch = SPOTIFY_TRACK_URL_RE.exec(raw);
  if (urlMatch) return urlMatch[1];
  return "";
}

export function isValidListenBrainzTokenInput(rawToken) {
  if (typeof rawToken !== "string") return false;
  if (/[\r\n\0]/.test(rawToken)) return false;
  const trimmed = rawToken.trim();
  if (trimmed.length < 8 || trimmed.length > 256) return false;
  return VALID_TOKEN_RE.test(trimmed);
}

/**
 * ListenBrainz scrobble qualification:
 * - Must be a completed/qualified spotify:track:<id> play (ignores ads, episodes, delimiters, local files)
 * - Must NOT be tagged source === "listenbrainz-import" (prevents re-scrobble echo)
 * - Must NOT be marked skipped or explicitly unqualified (play === false)
 * - Must have >= 50% duration listened or >= 4 minutes listened
 */
export function isQualifiedScrobbleEvent(event) {
  if (!event || typeof event !== "object") return false;
  if (event.source === LISTENBRAINZ_IMPORT_SOURCE) return false;
  if (event.skipped === true || event.play === false) return false;
  if (event.isAd === true || event.provider === "ad") return false;
  const trackId = extractSpotifyTrackId(event.uri);
  if (!trackId) return false;
  const title = String(event.title || "").trim();
  const artist = String(event.artist || "").trim();
  if (!title || !artist) return false;
  const startedAt = Number(event.startedAt);
  if (!Number.isFinite(startedAt) || startedAt <= 0) return false;
  const listenedMs = Number(event.listenedMs) || 0;
  const durationMs = Number(event.durationMs) || 0;
  if (listenedMs >= QUALIFY_FOUR_MINUTES_MS) return true;
  if (durationMs > 0 && listenedMs > 0 && listenedMs >= durationMs * 0.5) return true;
  return false;
}

export function buildListenPayloadItem(event) {
  const trackId = extractSpotifyTrackId(event.uri);
  const startedAtMs = Number(event.startedAt);
  const durationMs = Number(event.durationMs) || 0;
  const album = String(event.album || "").trim();
  const additionalInfo = {
    submission_client: "SpotifyPlus",
    spotify_id: `https://open.spotify.com/track/${trackId}`,
  };
  if (durationMs > 0) {
    additionalInfo.duration_ms = Math.round(durationMs);
  }
  const trackMetadata = {
    artist_name: String(event.artist || "").trim(),
    track_name: String(event.title || "").trim(),
    ...(album ? { release_name: album } : {}),
    additional_info: additionalInfo,
  };
  return {
    listened_at: Math.floor(startedAtMs / 1000),
    track_metadata: trackMetadata,
  };
}

export function buildSubmissionPayload(listenItems) {
  if (!Array.isArray(listenItems) || listenItems.length === 0) {
    throw new Error("Cannot build ListenBrainz payload from an empty list.");
  }
  if (listenItems.length > MAX_BATCH_SIZE) {
    throw new Error(`ListenBrainz batch size exceeds ${MAX_BATCH_SIZE}.`);
  }
  return {
    listen_type: listenItems.length === 1 ? "single" : "import",
    payload: listenItems,
  };
}

export function chunkArray(items, maxSize = MAX_BATCH_SIZE) {
  const size = Math.max(1, Number(maxSize) || MAX_BATCH_SIZE);
  const chunks = [];
  for (let i = 0; i < items.length; i += size) {
    chunks.push(items.slice(i, i + size));
  }
  return chunks;
}

export function createStorageBridge(storage) {
  return {
    getStatus() {
      try {
        const parsed = parseMaybeJson(storage?.get?.(LISTENBRAINZ_STATUS_KEY));
        if (parsed && typeof parsed === "object") {
          return {
            available: Boolean(parsed.available),
            hasToken: Boolean(parsed.hasToken),
            accountKey:
              typeof parsed.accountKey === "string" && parsed.accountKey.trim()
                ? parsed.accountKey.trim()
                : "default",
          };
        }
      } catch {
        // Native bridge unavailable.
      }
      return { available: false, hasToken: false, accountKey: "default" };
    },
    saveToken(rawToken) {
      storage?.set?.(LISTENBRAINZ_TOKEN_KEY, String(rawToken));
      return this.getStatus();
    },
    clearToken() {
      if (typeof storage?.remove === "function") {
        storage.remove(LISTENBRAINZ_TOKEN_KEY);
      } else {
        storage?.set?.(LISTENBRAINZ_TOKEN_KEY, "");
      }
      return this.getStatus();
    },
    submit(requestId, payload) {
      storage?.set?.(LISTENBRAINZ_SUBMIT_KEY, JSON.stringify({ requestId, payload }));
    },
    getSubmitResult() {
      try {
        const parsed = parseMaybeJson(storage?.get?.(LISTENBRAINZ_SUBMIT_RESULT_KEY));
        if (parsed && typeof parsed === "object") {
          return {
            requestId: String(parsed.requestId || ""),
            status: String(parsed.status || "unknown"),
            httpStatus: Number(parsed.httpStatus) || 0,
            retryAfterMs: Number(parsed.retryAfterMs) || 0,
          };
        }
      } catch {
        // Ignore transient bridge read error.
      }
      return null;
    },
  };
}

function emptyAccountState() {
  return {
    enabled: false,
    autoFlush: false,
    authHalted: false,
    authHaltedReason: "",
    nextRetryAt: 0,
    consecutiveFailures: 0,
    droppedCount: 0,
    prunedSentCount: 0,
    prunedFailedCount: 0,
    prunedUnknownCount: 0,
    lastFlushAt: 0,
    lastStatus: "",
    seenEventIds: [],
    sentEventIds: [],
    items: [],
  };
}

function normalizeAccountState(raw) {
  const base = emptyAccountState();
  if (!raw || typeof raw !== "object") return base;
  return {
    enabled: raw.enabled === true,
    autoFlush: raw.autoFlush === true,
    authHalted: raw.authHalted === true,
    authHaltedReason: typeof raw.authHaltedReason === "string" ? raw.authHaltedReason : "",
    nextRetryAt: Number.isFinite(Number(raw.nextRetryAt)) ? Number(raw.nextRetryAt) : 0,
    consecutiveFailures: Number.isFinite(Number(raw.consecutiveFailures))
      ? Math.max(0, Math.floor(Number(raw.consecutiveFailures)))
      : 0,
    droppedCount: Number.isFinite(Number(raw.droppedCount)) ? Math.max(0, Math.floor(Number(raw.droppedCount))) : 0,
    prunedSentCount: Number.isFinite(Number(raw.prunedSentCount))
      ? Math.max(0, Math.floor(Number(raw.prunedSentCount)))
      : 0,
    prunedFailedCount: Number.isFinite(Number(raw.prunedFailedCount))
      ? Math.max(0, Math.floor(Number(raw.prunedFailedCount)))
      : 0,
    prunedUnknownCount: Number.isFinite(Number(raw.prunedUnknownCount))
      ? Math.max(0, Math.floor(Number(raw.prunedUnknownCount)))
      : 0,
    lastFlushAt: Number.isFinite(Number(raw.lastFlushAt)) ? Number(raw.lastFlushAt) : 0,
    lastStatus: typeof raw.lastStatus === "string" ? raw.lastStatus : "",
    seenEventIds: Array.isArray(raw.seenEventIds) ? raw.seenEventIds.map(String).slice(-MAX_SEEN_EVENT_IDS) : [],
    sentEventIds: Array.isArray(raw.sentEventIds) ? raw.sentEventIds.map(String).slice(-MAX_SEEN_EVENT_IDS) : [],
    items: Array.isArray(raw.items) ? raw.items.filter((x) => x && typeof x === "object").map((x) => ({ ...x })) : [],
  };
}

function computeQueueCounts(account) {
  let pending = 0;
  let sent = account.prunedSentCount || 0;
  let failed = account.prunedFailedCount || 0;
  let unknown = account.prunedUnknownCount || 0;
  for (const item of account.items) {
    if (item.status === "pending") pending++;
    else if (item.status === "sent") sent++;
    else if (item.status === "failed") failed++;
    else if (item.status === "unknown") unknown++;
  }
  return {
    pending,
    sent,
    failed,
    unknown,
    dropped: account.droppedCount || 0,
  };
}

function pruneTerminalItems(account) {
  const byStatus = { sent: [], failed: [], unknown: [] };
  const pending = [];
  for (const item of account.items) {
    if (item.status === "pending") pending.push(item);
    else if (byStatus[item.status]) byStatus[item.status].push(item);
  }
  const keepTerminal = (list, pruneField) => {
    if (list.length <= MAX_RETAINED_TERMINAL_ITEMS) return list;
    const excess = list.length - MAX_RETAINED_TERMINAL_ITEMS;
    account[pruneField] = (account[pruneField] || 0) + excess;
    return list.slice(excess);
  };
  const keptSent = keepTerminal(byStatus.sent, "prunedSentCount");
  const keptFailed = keepTerminal(byStatus.failed, "prunedFailedCount");
  const keptUnknown = keepTerminal(byStatus.unknown, "prunedUnknownCount");
  account.items = [...pending, ...keptFailed, ...keptUnknown, ...keptSent];
}

function isCancelled(job) {
  return Boolean(job?.cancelled || job?.signal?.aborted);
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export class ListenBrainzSync {
  /**
   * @param {{
   *   storage?: any,
   *   bridge?: any,
   *   submitter?: any,
   *   clock?: () => number,
   *   pollIntervalMs?: number,
   *   pollTimeoutMs?: number,
   *   baseBackoffMs?: number,
   *   maxBackoffMs?: number,
   *   accountKey?: string | null,
   * }} [options]
   */
  constructor({
    storage = null,
    bridge = null,
    submitter = null,
    clock = () => Date.now(),
    pollIntervalMs = DEFAULT_POLL_INTERVAL_MS,
    pollTimeoutMs = DEFAULT_POLL_TIMEOUT_MS,
    baseBackoffMs = DEFAULT_BASE_BACKOFF_MS,
    maxBackoffMs = MAX_RETRY_AFTER_MS,
    accountKey = null,
  } = {}) {
    this.storage = storage;
    this.bridge = bridge || createStorageBridge(storage);
    this.submitter = typeof submitter === "function" ? submitter : null;
    this.clock = typeof clock === "function" ? clock : () => Date.now();
    this.pollIntervalMs = Math.max(1, Number(pollIntervalMs) || DEFAULT_POLL_INTERVAL_MS);
    this.pollTimeoutMs = Math.max(50, Number(pollTimeoutMs) || DEFAULT_POLL_TIMEOUT_MS);
    this.baseBackoffMs = Math.max(100, Number(baseBackoffMs) || DEFAULT_BASE_BACKOFF_MS);
    this.maxBackoffMs = Math.max(this.baseBackoffMs, Number(maxBackoffMs) || MAX_RETRY_AFTER_MS);
    this.accountKeyOverride =
      typeof accountKey === "string" && accountKey.trim() ? accountKey.trim() : null;
    this.requestSeq = 0;
    this._activeFlush = null;
  }

  getBridgeStatus() {
    const status = this.bridge?.getStatus?.() || {
      available: false,
      hasToken: false,
      accountKey: "default",
    };
    return {
      available: Boolean(status.available),
      hasToken: Boolean(status.hasToken),
      accountKey: this.accountKeyOverride || status.accountKey || "default",
    };
  }

  getAccountKey() {
    return this.getBridgeStatus().accountKey;
  }

  _readEnvelope() {
    const parsed = parseMaybeJson(this.storage?.get?.(LISTENBRAINZ_QUEUE_KEY));
    if (!parsed || typeof parsed !== "object" || typeof parsed.accounts !== "object") {
      return { version: 1, accounts: {} };
    }
    return { version: 1, accounts: { ...parsed.accounts } };
  }

  _writeEnvelope(envelope) {
    if (!this.storage) return;
    if (Object.keys(envelope.accounts).length === 0) {
      if (typeof this.storage.remove === "function") {
        this.storage.remove(LISTENBRAINZ_QUEUE_KEY);
      } else {
        this.storage.set(LISTENBRAINZ_QUEUE_KEY, { version: 1, accounts: {} });
      }
      return;
    }
    this.storage.set(LISTENBRAINZ_QUEUE_KEY, envelope);
  }

  _loadAccount(accountKey = this.getAccountKey()) {
    const envelope = this._readEnvelope();
    return {
      envelope,
      accountKey,
      account: normalizeAccountState(envelope.accounts[accountKey]),
    };
  }

  _saveAccount(envelope, accountKey, account) {
    pruneTerminalItems(account);
    envelope.accounts[accountKey] = account;
    this._writeEnvelope(envelope);
  }

  isEnabled() {
    return this._loadAccount().account.enabled === true;
  }

  isAutoFlushEnabled() {
    return this._loadAccount().account.autoFlush === true;
  }

  setAutoFlush(value) {
    const { envelope, accountKey, account } = this._loadAccount();
    account.autoFlush = value === true;
    this._saveAccount(envelope, accountKey, account);
    return account.autoFlush;
  }

  /**
   * @param {boolean} value
   * @param {{ existingEvents?: any[] | null }} [options]
   */
  setEnabled(value, { existingEvents = null } = {}) {
    const { envelope, accountKey, account } = this._loadAccount();
    const wasEnabled = account.enabled;
    account.enabled = value === true;
    if (!wasEnabled && account.enabled && Array.isArray(existingEvents) && existingEvents.length > 0) {
      const seenSet = new Set(account.seenEventIds);
      for (const event of existingEvents) {
        if (!isQualifiedScrobbleEvent(event)) continue;
        const eventId =
          typeof event.id === "string" && event.id.trim()
            ? event.id.trim()
            : `${event.uri}:${Math.floor(Number(event.startedAt))}`;
        if (!seenSet.has(eventId)) {
          seenSet.add(eventId);
          account.seenEventIds.push(eventId);
        }
      }
      if (account.seenEventIds.length > MAX_SEEN_EVENT_IDS) {
        account.seenEventIds.splice(0, account.seenEventIds.length - MAX_SEEN_EVENT_IDS);
      }
    }
    this._saveAccount(envelope, accountKey, account);
    return account.enabled;
  }

  saveToken(rawToken) {
    if (!isValidListenBrainzTokenInput(rawToken)) {
      return {
        ok: false,
        hasToken: this.getBridgeStatus().hasToken,
        accountKey: this.getAccountKey(),
        error: "Invalid ListenBrainz token format. Paste your user token without spaces or line breaks.",
      };
    }
    const cleaned = rawToken.trim();
    const status = this.bridge.saveToken(cleaned);
    const hasToken = Boolean(status?.hasToken);
    if (!hasToken) {
      return {
        ok: false,
        hasToken: false,
        accountKey: this.getAccountKey(),
        error: "Could not store token securely in Android Keystore.",
      };
    }
    const { envelope, accountKey, account } = this._loadAccount();
    account.authHalted = false;
    account.authHaltedReason = "";
    account.consecutiveFailures = 0;
    account.nextRetryAt = 0;
    this._saveAccount(envelope, accountKey, account);
    return {
      ok: true,
      hasToken: true,
      accountKey,
    };
  }

  clearToken() {
    const status = this.bridge.clearToken();
    return {
      available: Boolean(status?.available),
      hasToken: Boolean(status?.hasToken),
      accountKey: this.accountKeyOverride || status?.accountKey || "default",
    };
  }

  enqueueQualifiedEvents(events) {
    const { envelope, accountKey, account } = this._loadAccount();
    if (!account.enabled) {
      return {
        enqueued: 0,
        dropped: 0,
        skippedDisabled: true,
        counts: computeQueueCounts(account),
      };
    }
    if (!Array.isArray(events) || events.length === 0) {
      return {
        enqueued: 0,
        dropped: 0,
        skippedDisabled: false,
        counts: computeQueueCounts(account),
      };
    }

    const seenSet = new Set(account.seenEventIds);
    const nowMs = this.clock();
    let enqueued = 0;
    let droppedThisCall = 0;

    for (const event of events) {
      if (!isQualifiedScrobbleEvent(event)) continue;
      const eventId =
        typeof event.id === "string" && event.id.trim()
          ? event.id.trim()
          : `${event.uri}:${Math.floor(Number(event.startedAt))}`;
      if (seenSet.has(eventId)) continue;

      seenSet.add(eventId);
      account.seenEventIds.push(eventId);
      if (account.seenEventIds.length > MAX_SEEN_EVENT_IDS) {
        const evicted = account.seenEventIds.splice(
          0,
          account.seenEventIds.length - MAX_SEEN_EVENT_IDS,
        );
        for (const id of evicted) seenSet.delete(id);
      }

      const listen = buildListenPayloadItem(event);
      account.items.push({
        eventId,
        uri: String(event.uri),
        title: String(event.title || "").trim(),
        artist: String(event.artist || "").trim(),
        listenedAt: listen.listened_at,
        listen,
        status: "pending",
        enqueuedAt: nowMs,
        updatedAt: nowMs,
        httpStatus: 0,
        error: "",
      });
      enqueued++;

      let pendingCount = 0;
      for (const item of account.items) {
        if (item.status === "pending") pendingCount++;
      }
      while (pendingCount > MAX_PENDING_LISTENS) {
        const oldestIdx = account.items.findIndex((item) => item.status === "pending");
        if (oldestIdx < 0) break;
        account.items.splice(oldestIdx, 1);
        pendingCount--;
        droppedThisCall++;
        account.droppedCount++;
      }
    }

    if (enqueued > 0 || droppedThisCall > 0) {
      this._saveAccount(envelope, accountKey, account);
    }
    return {
      enqueued,
      dropped: droppedThisCall,
      skippedDisabled: false,
      counts: computeQueueCounts(account),
    };
  }

  /**
   * Explicitly queues retained local listening history (including pre-opt-in plays)
   * while skipping imported rows, unqualified plays, and any play already queued or sent.
   */
  queueExistingLocalHistory(events) {
    const { envelope, accountKey, account } = this._loadAccount();
    if (!account.enabled) {
      return {
        enqueued: 0,
        dropped: 0,
        skippedDisabled: true,
        counts: computeQueueCounts(account),
      };
    }
    if (!Array.isArray(events) || events.length === 0) {
      return {
        enqueued: 0,
        dropped: 0,
        skippedDisabled: false,
        counts: computeQueueCounts(account),
      };
    }

    const activeOrSentIds = new Set(account.sentEventIds);
    for (const item of account.items) {
      if (item?.eventId) activeOrSentIds.add(String(item.eventId));
    }
    const seenSet = new Set(account.seenEventIds);
    const nowMs = this.clock();
    let enqueued = 0;
    let droppedThisCall = 0;

    // Sort chronologically so if >500 plays exist, the newest 500 are retained.
    const sorted = [...events].sort((a, b) => (Number(a?.startedAt) || 0) - (Number(b?.startedAt) || 0));

    for (const event of sorted) {
      if (!isQualifiedScrobbleEvent(event)) continue;
      const eventId =
        typeof event.id === "string" && event.id.trim()
          ? event.id.trim()
          : `${event.uri}:${Math.floor(Number(event.startedAt))}`;
      if (activeOrSentIds.has(eventId)) continue;

      activeOrSentIds.add(eventId);
      if (!seenSet.has(eventId)) {
        seenSet.add(eventId);
        account.seenEventIds.push(eventId);
        if (account.seenEventIds.length > MAX_SEEN_EVENT_IDS) {
          const evicted = account.seenEventIds.splice(
            0,
            account.seenEventIds.length - MAX_SEEN_EVENT_IDS,
          );
          for (const id of evicted) seenSet.delete(id);
        }
      }

      const listen = buildListenPayloadItem(event);
      account.items.push({
        eventId,
        uri: String(event.uri),
        title: String(event.title || "").trim(),
        artist: String(event.artist || "").trim(),
        listenedAt: listen.listened_at,
        listen,
        status: "pending",
        enqueuedAt: nowMs,
        updatedAt: nowMs,
        httpStatus: 0,
        error: "",
      });
      enqueued++;

      let pendingCount = 0;
      for (const item of account.items) {
        if (item.status === "pending") pendingCount++;
      }
      while (pendingCount > MAX_PENDING_LISTENS) {
        const oldestIdx = account.items.findIndex((item) => item.status === "pending");
        if (oldestIdx < 0) break;
        account.items.splice(oldestIdx, 1);
        pendingCount--;
        droppedThisCall++;
        account.droppedCount++;
      }
    }

    if (enqueued > 0 || droppedThisCall > 0) {
      this._saveAccount(envelope, accountKey, account);
    }
    return {
      enqueued,
      dropped: droppedThisCall,
      skippedDisabled: false,
      counts: computeQueueCounts(account),
    };
  }

  /**
   * Opt-in background flush helper invoked after local save() ticks.
   * Performs zero network calls unless enabled, autoFlush is enabled, token is configured,
   * pending listens exist, auth is not halted, cooldown has expired, and no flush is in flight.
   */
  async maybeAutoFlush(job = null) {
    if (this._activeFlush) {
      return { ok: false, skipped: true, reason: "in_flight", sent: 0, counts: this.getQueueCounts() };
    }
    const bridgeStatus = this.getBridgeStatus();
    const { account } = this._loadAccount(bridgeStatus.accountKey);
    const counts = computeQueueCounts(account);
    if (!account.enabled || !account.autoFlush) {
      return { ok: false, skipped: true, reason: "auto_flush_disabled", sent: 0, counts };
    }
    if (!this.submitter && (!bridgeStatus.available || !bridgeStatus.hasToken)) {
      return { ok: false, skipped: true, reason: "unconfigured", sent: 0, counts };
    }
    if (this.submitter && bridgeStatus.available && !bridgeStatus.hasToken) {
      return { ok: false, skipped: true, reason: "unconfigured", sent: 0, counts };
    }
    if (account.authHalted) {
      return { ok: false, halted: true, reason: "unauthorized", sent: 0, counts };
    }
    if (account.nextRetryAt > this.clock()) {
      return {
        ok: false,
        rateLimited: true,
        reason: "cooldown",
        retryAfterMs: account.nextRetryAt - this.clock(),
        sent: 0,
        counts,
      };
    }
    if (counts.pending === 0) {
      return { ok: true, skipped: true, reason: "empty", sent: 0, counts };
    }
    return this.flushListens(job);
  }

  getQueueCounts() {
    return computeQueueCounts(this._loadAccount().account);
  }

  getQueueState() {
    const bridgeStatus = this.getBridgeStatus();
    const { accountKey, account } = this._loadAccount(bridgeStatus.accountKey);
    return {
      accountKey,
      available: bridgeStatus.available,
      hasToken: bridgeStatus.hasToken,
      enabled: account.enabled,
      autoFlush: account.autoFlush,
      authHalted: account.authHalted,
      authHaltedReason: account.authHaltedReason,
      nextRetryAt: account.nextRetryAt,
      consecutiveFailures: account.consecutiveFailures,
      lastFlushAt: account.lastFlushAt,
      lastStatus: account.lastStatus,
      counts: computeQueueCounts(account),
      items: account.items.map((item) => ({
        eventId: item.eventId,
        uri: item.uri,
        title: item.title,
        artist: item.artist,
        listenedAt: item.listenedAt,
        status: item.status,
        httpStatus: item.httpStatus || 0,
        error: item.error || "",
      })),
    };
  }

  clearQueue() {
    const { envelope, accountKey, account } = this._loadAccount();
    account.items = [];
    account.droppedCount = 0;
    account.prunedSentCount = 0;
    account.prunedFailedCount = 0;
    account.prunedUnknownCount = 0;
    account.consecutiveFailures = 0;
    account.nextRetryAt = 0;
    account.lastStatus = "cleared";
    this._saveAccount(envelope, accountKey, account);
    return computeQueueCounts(account);
  }

  exportQueueJson() {
    const state = this.getQueueState();
    return JSON.stringify(
      {
        schema: "spotifyplus-listenbrainz-queue-v1",
        exportedAt: this.clock(),
        enabled: state.enabled,
        hasToken: state.hasToken,
        authHalted: state.authHalted,
        counts: state.counts,
        items: state.items,
      },
      null,
      2,
    );
  }

  optOutAndDelete() {
    const accountKey = this.getAccountKey();
    try {
      this.bridge.clearToken();
    } catch {
      // Best-effort clear.
    }
    const envelope = this._readEnvelope();
    delete envelope.accounts[accountKey];
    this._writeEnvelope(envelope);
    return {
      optedOut: true,
      accountKey,
      hasToken: false,
      counts: { pending: 0, sent: 0, failed: 0, unknown: 0, dropped: 0 },
    };
  }

  async _dispatchBatch(payload, accountKey, job) {
    const requestId = `lb-${this.clock()}-${++this.requestSeq}`;
    if (this.submitter) {
      const res = await this.submitter(payload, { requestId, accountKey, job });
      return {
        requestId,
        status: String(res?.status || "unknown"),
        httpStatus: Number(res?.httpStatus) || 0,
        retryAfterMs: Number(res?.retryAfterMs) || 0,
      };
    }

    this.bridge.submit(requestId, payload);
    const deadline = this.clock() + this.pollTimeoutMs;
    while (true) {
      if (isCancelled(job)) {
        return { requestId, status: "cancelled", httpStatus: 0, retryAfterMs: 0 };
      }
      const res = this.bridge.getSubmitResult();
      if (res && res.requestId === requestId && res.status && res.status !== "pending") {
        return res;
      }
      if (this.clock() >= deadline) {
        return { requestId, status: "unknown", httpStatus: 0, retryAfterMs: 0 };
      }
      await delay(this.pollIntervalMs);
    }
  }

  /**
   * @param {any} [job]
   * @param {((text: string) => void) | null} [onProgress]
   * @param {{ ignoreCooldown?: boolean }} [options]
   */
  async flushListens(job = null, onProgress = null, { ignoreCooldown = false } = {}) {
    if (this._activeFlush) {
      return this._activeFlush;
    }
    this._activeFlush = this._runFlushListens(job, onProgress, { ignoreCooldown });
    try {
      return await this._activeFlush;
    } finally {
      this._activeFlush = null;
    }
  }

  async _runFlushListens(job = null, onProgress = null, { ignoreCooldown = false } = {}) {
    const bridgeStatus = this.getBridgeStatus();
    const { envelope, accountKey, account } = this._loadAccount(bridgeStatus.accountKey);
    const nowMs = this.clock();

    if (!account.enabled) {
      return {
        ok: false,
        skipped: true,
        reason: "disabled",
        sent: 0,
        counts: computeQueueCounts(account),
      };
    }
    if (!this.submitter && (!bridgeStatus.available || !bridgeStatus.hasToken)) {
      return {
        ok: false,
        skipped: true,
        reason: "unconfigured",
        sent: 0,
        counts: computeQueueCounts(account),
      };
    }
    if (this.submitter && bridgeStatus.available && !bridgeStatus.hasToken) {
      return {
        ok: false,
        skipped: true,
        reason: "unconfigured",
        sent: 0,
        counts: computeQueueCounts(account),
      };
    }
    if (account.authHalted) {
      return {
        ok: false,
        halted: true,
        reason: "unauthorized",
        sent: 0,
        counts: computeQueueCounts(account),
      };
    }
    if (!ignoreCooldown && account.nextRetryAt > nowMs) {
      return {
        ok: false,
        rateLimited: true,
        reason: "cooldown",
        retryAfterMs: account.nextRetryAt - nowMs,
        sent: 0,
        counts: computeQueueCounts(account),
      };
    }

    const pendingItems = account.items
      .filter((item) => item.status === "pending")
      .sort((a, b) => (a.listenedAt || 0) - (b.listenedAt || 0));

    if (pendingItems.length === 0) {
      return {
        ok: true,
        sent: 0,
        reason: "empty",
        counts: computeQueueCounts(account),
      };
    }

    const batches = chunkArray(pendingItems, MAX_BATCH_SIZE);
    let sentTotal = 0;
    let failedTotal = 0;
    let unknownTotal = 0;
    let finalReason = "ok";

    for (let i = 0; i < batches.length; i++) {
      if (isCancelled(job)) {
        finalReason = "cancelled";
        break;
      }
      const batch = batches[i];
      if (typeof onProgress === "function") {
        onProgress(`Submitting ListenBrainz batch ${i + 1}/${batches.length} (${batch.length} listens)…`);
      }
      const payload = buildSubmissionPayload(batch.map((item) => item.listen));
      const result = await this._dispatchBatch(payload, accountKey, job);
      const tickMs = this.clock();
      account.lastFlushAt = tickMs;
      account.lastStatus = result.status;

      if (result.status === "cancelled") {
        finalReason = "cancelled";
        this._saveAccount(envelope, accountKey, account);
        break;
      }
      if (result.status === "ok") {
        const sentSet = new Set(account.sentEventIds);
        for (const item of batch) {
          item.status = "sent";
          item.httpStatus = result.httpStatus || 200;
          item.error = "";
          item.updatedAt = tickMs;
          if (item.eventId && !sentSet.has(item.eventId)) {
            sentSet.add(item.eventId);
            account.sentEventIds.push(item.eventId);
          }
        }
        if (account.sentEventIds.length > MAX_SEEN_EVENT_IDS) {
          account.sentEventIds.splice(0, account.sentEventIds.length - MAX_SEEN_EVENT_IDS);
        }
        account.consecutiveFailures = 0;
        account.nextRetryAt = 0;
        account.authHalted = false;
        account.authHaltedReason = "";
        sentTotal += batch.length;
        this._saveAccount(envelope, accountKey, account);
        continue;
      }
      if (result.status === "unauthorized") {
        account.authHalted = true;
        account.authHaltedReason = "Token rejected by ListenBrainz (HTTP 401/403). Update your token to resume.";
        finalReason = "unauthorized";
        this._saveAccount(envelope, accountKey, account);
        break;
      }
      if (result.status === "bad_request") {
        for (const item of batch) {
          item.status = "failed";
          item.httpStatus = result.httpStatus || 400;
          item.error = "bad_request";
          item.updatedAt = tickMs;
        }
        failedTotal += batch.length;
        finalReason = "bad_request";
        this._saveAccount(envelope, accountKey, account);
        continue;
      }
      if (result.status === "rate_limited") {
        account.consecutiveFailures++;
        const expBackoff = Math.min(
          this.maxBackoffMs,
          this.baseBackoffMs * Math.pow(2, Math.max(0, account.consecutiveFailures - 1)),
        );
        const cooldownMs = clampRetryMs(result.retryAfterMs > 0 ? result.retryAfterMs : expBackoff);
        account.nextRetryAt = tickMs + cooldownMs;
        finalReason = "rate_limited";
        this._saveAccount(envelope, accountKey, account);
        break;
      }
      if (result.status === "retryable_error") {
        account.consecutiveFailures++;
        const backoffMs = Math.min(
          this.maxBackoffMs,
          this.baseBackoffMs * Math.pow(2, Math.max(0, account.consecutiveFailures - 1)),
        );
        account.nextRetryAt = tickMs + backoffMs;
        finalReason = "retryable_error";
        this._saveAccount(envelope, accountKey, account);
        break;
      }
      // "unknown" (timeout / IO failure): never auto-retry ambiguous POSTs.
      for (const item of batch) {
        item.status = "unknown";
        item.httpStatus = result.httpStatus || 0;
        item.error = "unknown";
        item.updatedAt = tickMs;
      }
      unknownTotal += batch.length;
      finalReason = "unknown";
      this._saveAccount(envelope, accountKey, account);
      break;
    }

    return {
      ok: finalReason === "ok",
      reason: finalReason,
      sent: sentTotal,
      failed: failedTotal,
      unknown: unknownTotal,
      halted: account.authHalted,
      retryAfterMs: account.nextRetryAt > this.clock() ? account.nextRetryAt - this.clock() : 0,
      counts: computeQueueCounts(account),
    };
  }
}

function normalizeImportedListen(entry, index) {
  if (!entry || typeof entry !== "object") return null;
  const listenedAtSec = Number(entry.listened_at);
  if (!Number.isFinite(listenedAtSec) || listenedAtSec <= 0) return null;
  const startedAt = Math.floor(listenedAtSec) * 1000;
  const meta = entry.track_metadata && typeof entry.track_metadata === "object" ? entry.track_metadata : entry;
  const title = String(meta.track_name || meta.title || "").trim();
  const artist = String(meta.artist_name || meta.artist || "").trim();
  if (!title || !artist) return null;
  const album = String(meta.release_name || meta.album || "").trim();
  const info = meta.additional_info && typeof meta.additional_info === "object" ? meta.additional_info : {};
  const rawDuration = Number(info.duration_ms || (Number(info.duration) > 0 ? Number(info.duration) * 1000 : 0));
  const durationMs = Number.isFinite(rawDuration) && rawDuration > 0 ? Math.round(rawDuration) : 0;
  const trackId = extractSpotifyTrackId(info.spotify_id || info.spotify_uri || entry.uri || "");
  const uri = trackId
    ? `spotify:track:${trackId}`
    : `listenbrainz:import:${clean(artist)}:${clean(title)}`.slice(0, 120);
  const id = `lb-import:${startedAt}:${index}`;
  return {
    id,
    occurrenceId: id,
    uri,
    title,
    artist,
    album,
    image: "",
    startedAt,
    lastSampleAt: startedAt + durationMs,
    startPositionMs: 0,
    endPositionMs: durationMs,
    ...(durationMs > 0 ? { durationMs } : {}),
    listenedMs: durationMs > 0 ? durationMs : 180_000,
    play: true,
    source: LISTENBRAINZ_IMPORT_SOURCE,
  };
}

function buildDedupIndex(events) {
  const index = new Map();
  if (!Array.isArray(events)) return index;
  for (const e of events) {
    if (!e || typeof e !== "object") continue;
    const key = `${clean(e.artist)}|${clean(e.title)}`;
    const ts = Number(e.startedAt);
    if (!key || key === "|" || !Number.isFinite(ts) || ts <= 0) continue;
    let list = index.get(key);
    if (!list) {
      list = [];
      index.set(key, list);
    }
    list.push(ts);
  }
  return index;
}

function hasNearTimestamp(index, artist, title, startedAt) {
  const key = `${clean(artist)}|${clean(title)}`;
  const list = index.get(key);
  if (!list) return false;
  for (const ts of list) {
    if (Math.abs(ts - startedAt) <= IMPORT_DEDUP_WINDOW_MS) return true;
  }
  return false;
}

function addTimestampToIndex(index, artist, title, startedAt) {
  const key = `${clean(artist)}|${clean(title)}`;
  let list = index.get(key);
  if (!list) {
    list = [];
    index.set(key, list);
  }
  list.push(startedAt);
}

/**
 * Parses a ListenBrainz JSON export (<= 2 MB, raw array or { payload: { listens } })
 * and previews deduplicated rows against local history (±120s + normalized title/artist).
 */
export function previewListenBrainzImport(rawJson, existingEvents = []) {
  if (typeof rawJson !== "string") {
    throw new Error("Paste a ListenBrainz JSON export first.");
  }
  if (utf8ByteLength(rawJson) > MAX_IMPORT_BYTES) {
    throw new Error("ListenBrainz import exceeds the 2 MB safety limit.");
  }
  if (!rawJson.trim()) {
    throw new Error("Paste a ListenBrainz JSON export first.");
  }
  let parsed;
  try {
    parsed = JSON.parse(rawJson);
  } catch {
    throw new Error("Import text is not valid JSON.");
  }

  let rawListens = null;
  if (Array.isArray(parsed)) {
    rawListens = parsed;
  } else if (Array.isArray(parsed?.payload?.listens)) {
    rawListens = parsed.payload.listens;
  } else if (Array.isArray(parsed?.listens)) {
    rawListens = parsed.listens;
  }
  if (!rawListens) {
    throw new Error("Expected a ListenBrainz JSON array or { payload: { listens: [...] } } export.");
  }

  const index = buildDedupIndex(existingEvents);
  const rowsToImport = [];
  let validCount = 0;
  let invalidCount = 0;
  let duplicateCount = 0;

  for (let i = 0; i < rawListens.length; i++) {
    const normalized = normalizeImportedListen(rawListens[i], i);
    if (!normalized) {
      invalidCount++;
      continue;
    }
    validCount++;
    if (hasNearTimestamp(index, normalized.artist, normalized.title, normalized.startedAt)) {
      duplicateCount++;
      continue;
    }
    addTimestampToIndex(index, normalized.artist, normalized.title, normalized.startedAt);
    rowsToImport.push(normalized);
  }

  return {
    totalParsed: rawListens.length,
    validCount,
    invalidCount,
    duplicateCount,
    toImportCount: rowsToImport.length,
    rowsToImport,
    sample: rowsToImport.slice(0, 10),
  };
}

export function mergeImportedListens(existingEvents, rowsToImport, maxEvents = MAX_LISTENING_SESSIONS) {
  // Keep live event references so playback updates still reach history after import.
  const base = Array.isArray(existingEvents) ? existingEvents.slice() : [];
  if (!Array.isArray(rowsToImport) || rowsToImport.length === 0) {
    return { events: base, added: 0 };
  }
  const index = buildDedupIndex(base);
  const imported = new Set();
  for (const row of rowsToImport) {
    if (!row || typeof row !== "object") continue;
    const tagged = { ...row, source: LISTENBRAINZ_IMPORT_SOURCE };
    if (hasNearTimestamp(index, tagged.artist, tagged.title, Number(tagged.startedAt))) continue;
    addTimestampToIndex(index, tagged.artist, tagged.title, Number(tagged.startedAt));
    base.push(tagged);
    imported.add(tagged);
  }
  base.sort((a, b) => (Number(a.startedAt) || 0) - (Number(b.startedAt) || 0));
  if (base.length > maxEvents) {
    for (const event of base.splice(0, base.length - maxEvents)) imported.delete(event);
  }
  return { events: base, added: imported.size };
}
