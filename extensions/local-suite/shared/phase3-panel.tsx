import React, { useEffect, useRef, useState } from "react";
import { Image, View } from "spotifyplus/react";
import { SpotifyPlus as S } from "spotifyplus";
import { clean } from "./model.mjs";
import {
  Button,
  Choices,
  Collapsible,
  Field,
  Label,
  PillGrid,
  Status,
  palette,
  useTask,
} from "./ui";
import {
  UpNextPeekStore,
  clampLeadSeconds,
} from "./up-next-peek.mjs";
import {
  KEYWORD_PRESETS,
  SmartSkipStore,
  clampAutoTrashThreshold,
  extractTrackArtists,
} from "./smart-skip.mjs";
import {
  fetchUniversalLinks,
  sanitizeExternalUrl,
  spotifyTrackUrl,
  youtubeVideoSearchUrl,
} from "./links-media.mjs";
import {
  OVERRIDE_PLATFORMS,
  RecordingOverrideStore,
  buildIsrcReferenceLinks,
  classifyRecordingVariant,
  discoverRecordingVariants,
  isValidTrackUri,
  lookupMusicBrainzByIsrc,
  resolveEffectiveExternalLinks,
} from "./recording-variants.mjs";
import { NowPlayingBadgeStore } from "./nowplaying-badges.mjs";
import { DiscoveryPrefsStore, subscribeDiscoveryPrefs } from "./local-discovery.mjs";
import { spotifyCodePreviewBars, spotifyCodeUrl } from "./spotify-code.mjs";
import {
  COMMUNITY_ANNOTATIONS_LABEL,
  GENIUS_ATTRIBUTION,
  buildGeniusSearchUrl,
  getMeaning,
  parseManualGeniusInput,
  redactGeniusErrorText,
} from "./genius-meaning.mjs";
import {
  OpenKnowledgeClient,
  WIKIPEDIA_ATTRIBUTION,
} from "./open-knowledge.mjs";
import { extractSpotifyArtistId } from "./musicbrainz.mjs";
import { WatchlistStore } from "./release-watchlist.mjs";
import {
  AudioFeaturesCache,
  RECCOBEATS_DISCLOSURE,
  extractSpotifyTrackId,
  fetchAudioFeaturesBatch,
  formatAudioFeatureSummary,
  matchHarmonicTracks,
} from "./audio-features.mjs";
import { makeHttp } from "./net.mjs";
import {
  notifyPhase3Subscribers,
  subscribePhase3Updates,
  syncPhase3RuntimeTimers,
} from "./phase3-overlay";

const peekStore = new UpNextPeekStore(S.Platform.Storage);
const smartSkipStore = new SmartSkipStore(S.Platform.Storage);
const npBadgeStore = new NowPlayingBadgeStore(S.Platform.Storage);
const discoveryPrefsStore = new DiscoveryPrefsStore(S.Platform.Storage);
const overrideStore = new RecordingOverrideStore(S.Platform.Storage);
const watchlistStore = new WatchlistStore(S.Platform.Storage);
const openKnowledgeClients = new WeakMap<any, OpenKnowledgeClient>();
function getOpenKnowledgeClient(reqFn: any): OpenKnowledgeClient {
  if (typeof reqFn === "function") {
    const existing = openKnowledgeClients.get(reqFn);
    if (existing) return existing;
    const created = new OpenKnowledgeClient({
      request: reqFn,
      storage: S.Platform.Storage,
    });
    openKnowledgeClients.set(reqFn, created);
    return created;
  }
  return new OpenKnowledgeClient({
    request: reqFn,
    storage: S.Platform.Storage,
  });
}

function copyText(text: string, label: string) {
  if (!text) return;
  try {
    S.Platform.Clipboard.writeText(text);
    S.toast(`${label} copied`);
  } catch {
    S.toast("Clipboard unavailable");
  }
}

function openExternalSafe(url: string) {
  const safeUrl = sanitizeExternalUrl(url);
  if (!safeUrl) return;
  try {
    S.Navigation.openExternal(safeUrl);
  } catch {
    S.toast("Could not open external link");
  }
}

export function Phase3Panel({
  client,
  targetTrack,
  onExternalStateChange,
  onResolveCurrentTrack,
  section = "all",
  hidePeekHeading = false,
}: {
  client: any;
  targetTrack: {
    uri: string;
    title?: string;
    artist?: string;
    artists?: any[];
    album?: string;
    durationMs?: number;
    isrc?: string;
    canonicalUri?: string;
    alternatives?: string[];
    explicit?: boolean | null;
    originalTitle?: string;
    versionTitle?: string;
    releaseDate?: string;
    releaseType?: string;
    identitySource?: string;
  } | null;
  onExternalStateChange?: () => void;
  onResolveCurrentTrack?: () => void;
  section?: "all" | "peek" | "filters";
  hidePeekHeading?: boolean;
}) {
  const [tick, setTick] = useState(0);
  const [kwInput, setKwInput] = useState(() =>
    (smartSkipStore.readState().customKeywords || []).join(", "),
  );
  const [variantResult, setVariantResult] = useState<any>(null);
  const [fullIdentity, setFullIdentity] = useState<any>(null);
  const [universalLinks, setUniversalLinks] = useState<{
    trackUri: string;
    pageUrl: string;
    platforms: Array<{
      id: string;
      label: string;
      url: string;
      matchStatus?: string;
      warnings?: string[];
    }>;
    fromCache?: boolean;
    publicPageOnly?: boolean;
  } | null>(null);
  const [mbIsrcResult, setMbIsrcResult] = useState<any>(null);
  const [showOverrides, setShowOverrides] = useState(false);
  const [overridePlatform, setOverridePlatform] = useState("appleMusic");
  const [overrideUrlInput, setOverrideUrlInput] = useState("");
  const [overrideNoteInput, setOverrideNoteInput] = useState("");
  const [overrideMessage, setOverrideMessage] = useState("");
  const [geniusResult, setGeniusResult] = useState<any>(null);
  const [geniusManualInput, setGeniusManualInput] = useState("");
  const [knowledgeResult, setKnowledgeResult] = useState<any>(null);
  const [audioFeaturesResult, setAudioFeaturesResult] = useState<any>(null);
  const [harmonicMatches, setHarmonicMatches] = useState<any[]>([]);
  const [harmonicMessage, setHarmonicMessage] = useState("");

  const variantTask = useTask();
  const linksTask = useTask();
  const mbTask = useTask();
  const geniusTask = useTask();
  const knowledgeTask = useTask();
  const harmonicTask = useTask();

  useEffect(
    () =>
      subscribePhase3Updates(
        () => {
          setTick((n) => n + 1);
          onExternalStateChange?.();
        },
        { ignorePeek: true },
      ),
    [],
  );
  useEffect(
    () =>
      subscribeDiscoveryPrefs(S.Platform.Storage, () => {
        setTick((n) => n + 1);
        onExternalStateChange?.();
      }),
    [],
  );

  const targetUri = targetTrack?.uri || "";
  const isTrackTarget = /^spotify:track:[A-Za-z0-9]+$/.test(targetUri);
  const targetUriRef = useRef(targetUri);
  targetUriRef.current = targetUri;
  const targetRevRef = useRef(0);

  useEffect(() => {
    targetRevRef.current += 1;
    variantTask.cancel();
    linksTask.cancel();
    mbTask.cancel();
    geniusTask.cancel();
    knowledgeTask.cancel();
    harmonicTask.cancel();
    setVariantResult(null);
    setFullIdentity(null);
    setMbIsrcResult(null);
    setOverrideMessage("");
    setOverrideUrlInput("");
    setOverrideNoteInput("");
    setGeniusResult(null);
    setGeniusManualInput("");
    setKnowledgeResult(null);
    let cachedFeat: any = null;
    try {
      const id = extractSpotifyTrackId(targetUri);
      if (id) {
        cachedFeat = new AudioFeaturesCache(S.Platform.Storage).get(id);
      }
    } catch {
      cachedFeat = null;
    }
    setAudioFeaturesResult(
      cachedFeat
        ? {
            trackUri: targetUri,
            features: cachedFeat,
            message: "Saved locally (@suite/audio-features-v1).",
          }
        : null,
    );
    setHarmonicMatches([]);
    setHarmonicMessage("");
    setUniversalLinks((prev) => (prev && prev.trackUri === targetUri ? prev : null));
  }, [targetUri]);

  const peekSettings = peekStore.getSettings();
  const skipState = smartSkipStore.readState();
  const badgeSettings = npBadgeStore.getSettings();
  const discoveryPrefs = discoveryPrefsStore.readState();
  void tick;

  const updatePeek = (patch: Record<string, any>) => {
    peekStore.saveSettings(patch);
    syncPhase3RuntimeTimers(client);
    notifyPhase3Subscribers("state");
    setTick((n) => n + 1);
  };

  const applySkipMutation = (fn: () => any) => {
    const next = fn();
    setKwInput((next?.customKeywords || []).join(", "));
    notifyPhase3Subscribers("state");
    setTick((n) => n + 1);
  };

  const updateBadges = (patch: Record<string, any>) => {
    npBadgeStore.saveSettings(patch);
    notifyPhase3Subscribers("state");
    setTick((n) => n + 1);
  };

  const effectiveTrack =
    fullIdentity?.uri === targetUri ? fullIdentity : targetTrack;
  const sourceVariant = effectiveTrack ? classifyRecordingVariant(effectiveTrack) : null;
  const isrcRefLinks = effectiveTrack ? buildIsrcReferenceLinks(effectiveTrack) : [];
  const effectiveLinks = resolveEffectiveExternalLinks(targetUri, universalLinks, overrideStore);
  const trashedList = Object.values(skipState.trashedTracks || {}).sort(
    (a: any, b: any) => (b?.trashedAt || 0) - (a?.trashedAt || 0),
  );
  const bannedList = Object.entries(skipState.bannedArtists || {});
  const targetArtists = effectiveTrack ? extractTrackArtists(effectiveTrack) : [];
  const primaryArtistObj = Array.isArray(effectiveTrack?.artists)
    ? effectiveTrack.artists.find((a: any) => a?.name?.trim())
    : null;
  const primaryArtistName = String(primaryArtistObj?.name || targetArtists[0] || "").trim();
  const primarySpotifyArtistId = extractSpotifyArtistId(primaryArtistObj?.uri || "");
  const isArtistWatched = Boolean(
    (primarySpotifyArtistId || primaryArtistName) &&
      watchlistStore.has({
        spotifyArtistId: primarySpotifyArtistId,
        artistName: primaryArtistName,
      }),
  );
  const cleanTrackUrl = isTrackTarget ? spotifyTrackUrl(targetUri) : "";
  const geniusFallbackUrl =
    (geniusResult && geniusResult.trackUri === targetUri && (geniusResult.song?.url || geniusResult.fallbackUrl)) ||
    (isTrackTarget && targetTrack ? buildGeniusSearchUrl(effectiveTrack || targetTrack) : "https://genius.com/");
  const codeUrl = isTrackTarget
    ? spotifyCodeUrl(targetUri, { bgHex: "181818", barColor: "white", size: 640 })
    : "";
  const codeBars = isTrackTarget ? spotifyCodePreviewBars(targetUri) : [];

  const showPeek = section === "all" || section === "peek";
  const showFilters = section === "all" || section === "filters";

  return (
    <View style={{ marginTop: section === "peek" ? 0 : 14 }}>
      {showPeek ? (
        <View>
          {!hidePeekHeading ? <Label large>Up-Next Peek</Label> : null}
          <Label muted>
            Shows a NowPlaying pill and toast before the current track finishes.
          </Label>
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
            <Button
              title={`Up-Next Peek: ${peekSettings.enabled ? "ON" : "OFF"}`}
              active={peekSettings.enabled}
              onPress={() => updatePeek({ enabled: !peekSettings.enabled })}
            />
            <Button
              title={`Entry Toast: ${peekSettings.toastOnEnter ? "ON" : "OFF"}`}
              active={peekSettings.toastOnEnter}
              onPress={() => updatePeek({ toastOnEnter: !peekSettings.toastOnEnter })}
            />
          </View>
          <Label>Lead window: {peekSettings.leadSeconds}s (range 5–30s)</Label>
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
            <Button
              title="-5s"
              onPress={() =>
                updatePeek({ leadSeconds: clampLeadSeconds(peekSettings.leadSeconds - 5) })
              }
            />
            <Button
              title="-1s"
              onPress={() =>
                updatePeek({ leadSeconds: clampLeadSeconds(peekSettings.leadSeconds - 1) })
              }
            />
            <Button
              title="+1s"
              onPress={() =>
                updatePeek({ leadSeconds: clampLeadSeconds(peekSettings.leadSeconds + 1) })
              }
            />
            <Button
              title="+5s"
              onPress={() =>
                updatePeek({ leadSeconds: clampLeadSeconds(peekSettings.leadSeconds + 5) })
              }
            />
          </View>
        </View>
      ) : null}

      {showFilters ? (
        <View>
      <Label large>Smart Auto-Skip &amp; Trashbin</Label>
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
        <Button
          title={`Smart Auto-Skip: ${skipState.enabled ? "ON" : "OFF"}`}
          active={skipState.enabled}
          onPress={() => applySkipMutation(() => smartSkipStore.setEnabled(!skipState.enabled))}
        />
        <Button
          title={`Auto-Trash Skipped: ${skipState.autoTrashEnabled ? "ON" : "OFF"}`}
          active={skipState.autoTrashEnabled}
          onPress={() =>
            applySkipMutation(() =>
              smartSkipStore.setAutoTrash(!skipState.autoTrashEnabled),
            )
          }
        />
      </View>
      {skipState.autoTrashEnabled ? (
        <View style={{ flexDirection: "row", flexWrap: "wrap", alignItems: "center", gap: 6, marginBottom: 6 }}>
          <Label muted>
            Auto-trash after {skipState.autoTrashThreshold} manual skips:
          </Label>
          <Button
            title="-1"
            onPress={() =>
              applySkipMutation(() =>
                smartSkipStore.setAutoTrash(
                  true,
                  clampAutoTrashThreshold(skipState.autoTrashThreshold - 1),
                ),
              )
            }
          />
          <Button
            title="+1"
            onPress={() =>
              applySkipMutation(() =>
                smartSkipStore.setAutoTrash(
                  true,
                  clampAutoTrashThreshold(skipState.autoTrashThreshold + 1),
                ),
              )
            }
          />
        </View>
      ) : null}

      <Label muted>Skip matching track or album versions:</Label>
      <PillGrid columns={2}>
        {KEYWORD_PRESETS.map((preset) => {
          const active = Boolean(skipState.activePresets?.[preset.id]);
          return (
            <Button
              key={preset.id}
              title={`${preset.label}${active ? " ✓" : ""}`}
              active={active}
              onPress={() =>
                applySkipMutation(() => smartSkipStore.togglePreset(preset.id, !active))
              }
            />
          );
        })}
      </PillGrid>

      <Field
        label="Custom blocked keywords (comma-separated)"
        value={kwInput}
        onChange={setKwInput}
      />
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
        <Button
          title="Save custom keywords"
          onPress={() => {
            applySkipMutation(() => smartSkipStore.setCustomKeywords(kwInput));
            S.toast("Custom skip keywords saved");
          }}
        />
        <Button
          title="Clear custom"
          onPress={() => {
            applySkipMutation(() => smartSkipStore.setCustomKeywords(""));
            S.toast("Custom skip keywords cleared");
          }}
        />
      </View>

      {isTrackTarget && targetTrack ? (
        <View
          style={{
            padding: 10,
            backgroundColor: palette.card,
            borderRadius: 10,
            marginBottom: 8,
          }}
        >
          <Label muted>Track Actions: {effectiveTrack?.title || targetUri}</Label>
          {sourceVariant ? (
            <View style={{ marginBottom: 6 }}>
              <Label muted>
                Variant: {sourceVariant.badges.join(" · ")}
                {sourceVariant.releaseYear ? ` · ${sourceVariant.releaseYear}` : ""}
              </Label>
              <Label muted>
                ISRC:{" "}
                {sourceVariant.formattedIsrc
                  ? `${sourceVariant.formattedIsrc} (${sourceVariant.isrc})`
                  : "Unavailable from current metadata"}
              </Label>
              {sourceVariant.relinked ? (
                <Label muted>
                  Relinked by Spotify → {sourceVariant.canonicalUri} (selected URI preserved)
                </Label>
              ) : null}
              {effectiveLinks.preferredVariant ? (
                <Label muted>
                  Saved preferred variant note: {effectiveLinks.preferredVariant.label} (
                  {effectiveLinks.preferredVariant.uri})
                </Label>
              ) : null}
            </View>
          ) : null}
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginTop: 4 }}>
            <Button
              title={
                skipState.trashedTracks?.[targetUri]
                  ? "Restore from Trashbin"
                  : "Trash & Skip Track"
              }
              active={Boolean(skipState.trashedTracks?.[targetUri])}
              onPress={() => {
                if (skipState.trashedTracks?.[targetUri]) {
                  applySkipMutation(() => smartSkipStore.restoreTrack(targetUri));
                  S.toast("Restored from Trashbin");
                  return;
                }
                applySkipMutation(() => smartSkipStore.trashTrack(effectiveTrack || targetTrack, "manual"));
                S.toast(`Trashed "${effectiveTrack?.title || targetUri}"`);
                try {
                  if (S.Player.getState()?.trackUri === targetUri) {
                    S.Player.skipNext();
                  }
                } catch {
                  // Ignore if not active track.
                }
              }}
            />
            {sourceVariant?.isrc ? (
              <Button
                title="Copy ISRC"
                onPress={() => copyText(sourceVariant.isrc, "ISRC")}
              />
            ) : null}
            {sourceVariant?.relinked ? (
              <Button
                title="Copy Relinked Track URL"
                onPress={() => copyText(spotifyTrackUrl(sourceVariant.canonicalUri), "Relinked track URL")}
              />
            ) : null}
            {targetArtists.slice(0, 2).map((artistName) => {
              const key = clean(artistName);
              const banned = Boolean(key && skipState.bannedArtists?.[key]);
              const excluded = Boolean(key && discoveryPrefs.excludedArtists?.[key]);
              return (
                <React.Fragment key={artistName}>
                  <Button
                    title={banned ? `Unban ${artistName}` : `Ban ${artistName}`}
                    active={banned}
                    onPress={() =>
                      applySkipMutation(() =>
                        banned
                          ? smartSkipStore.unbanArtist(artistName)
                          : smartSkipStore.banArtist(artistName),
                      )
                    }
                  />
                  <Button
                    title={
                      excluded
                        ? `Include ${artistName} in Discovery`
                        : `Exclude ${artistName} from Discovery`
                    }
                    active={excluded}
                    onPress={() => {
                      if (excluded) discoveryPrefsStore.includeArtist(artistName);
                      else discoveryPrefsStore.excludeArtist(artistName);
                      notifyPhase3Subscribers("state");
                      setTick((n) => n + 1);
                    }}
                  />
                </React.Fragment>
              );
            })}
            <Button
              title="Discover Recording Variants"
              disabled={variantTask.busy || !isValidTrackUri(targetUri)}
              onPress={() => {
                const reqUri = targetUri;
                const reqRev = targetRevRef.current;
                variantTask.run(
                  async (job, progress) => {
                    const res = await discoverRecordingVariants(client, effectiveTrack || targetTrack, {
                      job,
                      progress,
                    });
                    return res;
                  },
                  (res) => {
                    if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                    if (res?.source?.uri === reqUri) {
                      setFullIdentity(res.source);
                    }
                    setVariantResult(res);
                  },
                  { deliverCancelled: true },
                );
              }}
            />
          </View>
          <Status task={variantTask} />

          {variantResult && variantResult.source?.uri === targetUri ? (
            <View style={{ marginTop: 6 }}>
              {variantResult.partialFailures?.length ? (
                <Label muted>{variantResult.partialFailures.join(" · ")}</Label>
              ) : null}
              {variantResult.variants?.length ? (
                <View>
                  <Label muted>
                    Recording Variants ({variantResult.variants.length}
                    {variantResult.filteredUnrelatedCount
                      ? `; ${variantResult.filteredUnrelatedCount} unrelated skipped`
                      : ""}
                    ):
                  </Label>
                  {variantResult.variants.slice(0, 6).map((item: any) => {
                    const isPinned = effectiveLinks.preferredVariant?.uri === item.uri;
                    return (
                      <View
                        key={item.uri}
                        style={{
                          padding: 8,
                          backgroundColor: "#242834",
                          borderRadius: 8,
                          marginBottom: 4,
                        }}
                      >
                        <Label>{item.track.title || item.uri}</Label>
                        <Label muted>
                          {item.variant.badges.join(" · ")}
                          {item.track.album ? ` · ${item.track.album}` : ""}
                          {item.variant.releaseYear ? ` (${item.variant.releaseYear})` : ""}
                        </Label>
                        <Label muted>
                          ISRC: {item.variant.formattedIsrc || "Unavailable"} · Match:{" "}
                          {item.outcome === "safe_match" ? "Verified" : "Choose manually"}
                          {item.warnings?.length ? ` · ${item.warnings.join("; ")}` : ""}
                        </Label>
                        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
                          <Button
                            title="Queue Variant"
                            onPress={() => {
                              try {
                                S.Queue.add(item.uri);
                                S.toast("Added recording variant to queue");
                              } catch {
                                S.toast("Could not add to queue");
                              }
                            }}
                          />
                          <Button
                            title="Copy Variant URL"
                            onPress={() => copyText(spotifyTrackUrl(item.uri), "Recording variant URL")}
                          />
                          <Button
                            title={isPinned ? "Clear Pinned Note" : "Pin Variant Note"}
                            active={isPinned}
                            onPress={() => {
                              if (isPinned) overrideStore.clearPreferredVariant(targetUri);
                              else overrideStore.setPreferredVariant(targetUri, item.uri, item.track.title || item.uri);
                              setTick((n) => n + 1);
                            }}
                          />
                        </View>
                      </View>
                    );
                  })}
                </View>
              ) : (
                <Label muted>
                  No compatible variants or alternate releases found
                  {variantResult.filteredUnrelatedCount
                    ? ` (${variantResult.filteredUnrelatedCount} unrelated collisions excluded)`
                    : ""}
                  .
                </Label>
              )}
            </View>
          ) : null}
        </View>
      ) : null}

      <Label>
        Trashed Tracks ({trashedList.length}){bannedList.length ? ` · Banned Artists (${bannedList.length})` : ""}
      </Label>
      {trashedList.length ? (
        <View style={{ marginBottom: 8 }}>
          {trashedList.slice(0, 15).map((item: any) => (
            <View
              key={item.uri}
              style={{
                padding: 8,
                backgroundColor: palette.card,
                borderRadius: 8,
                marginBottom: 4,
              }}
            >
              <Label>{item.title || item.uri}</Label>
              <Label muted>
                {item.artist ? `${item.artist} · ` : ""}
                {item.reason || "manual"}
              </Label>
              <Button
                title="Restore"
                onPress={() => applySkipMutation(() => smartSkipStore.restoreTrack(item.uri))}
              />
            </View>
          ))}
          {trashedList.length > 15 ? (
            <Label muted>Showing latest 15 of {trashedList.length} trashed tracks.</Label>
          ) : null}
          <Button
            title="Clear Trashbin"
            onPress={() => {
              applySkipMutation(() => smartSkipStore.clearTrash());
              S.toast("Trashbin cleared");
            }}
          />
        </View>
      ) : (
        <Label muted>No trashed tracks.</Label>
      )}

      {bannedList.length ? (
        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
          {bannedList.map(([key, info]: [string, any]) => (
            <Button
              key={key}
              title={`Unban ${info?.name || key}`}
              onPress={() => applySkipMutation(() => smartSkipStore.unbanArtist(key))}
            />
          ))}
        </View>
      ) : null}

      {Object.keys(discoveryPrefs.excludedArtists || {}).length ? (
        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
          {Object.values(discoveryPrefs.excludedArtists).map((entry: any) => (
            <Button
              key={entry.key}
              title={`Include ${entry.name} in Discovery`}
              onPress={() => {
                discoveryPrefsStore.includeArtist(entry.key);
                notifyPhase3Subscribers("state");
                setTick((n) => n + 1);
              }}
            />
          ))}
        </View>
      ) : null}

      <Label large>ISRC, External Services &amp; Overrides</Label>
      {isTrackTarget && targetTrack ? (
        <View
          style={{
            padding: 10,
            backgroundColor: palette.card,
            borderRadius: 10,
            marginBottom: 8,
          }}
        >
          <Label muted>{cleanTrackUrl}</Label>
          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginTop: 4 }}>
            <Button
              title="Copy Clean Link (no ?si=)"
              onPress={() => copyText(cleanTrackUrl, "Clean track link")}
            />
            <Button
              title="Watch Music Video (YouTube)"
              onPress={() => openExternalSafe(youtubeVideoSearchUrl(effectiveTrack || targetTrack))}
            />
            <Button
              title="Find on Other Services (Odesli)"
              disabled={linksTask.busy}
              onPress={() => {
                const reqUri = targetUri;
                const reqRev = targetRevRef.current;
                linksTask.run(
                  async (job, progress) => {
                    progress("Preparing Odesli's public track page…");
                    const res = await fetchUniversalLinks(reqUri, S.Platform.Storage, null, {
                      sourceTrack: effectiveTrack || targetTrack,
                      job,
                    });
                    return {
                      trackUri: reqUri,
                      pageUrl: res.pageUrl || "",
                      platforms: res.platforms || [],
                      fromCache: Boolean(res.fromCache),
                      publicPageOnly: Boolean(res.publicPageOnly),
                    };
                  },
                  (res) => {
                    if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                    setUniversalLinks(res);
                  },
                );
              }}
            />
            <Button
              title="Lookup ISRC on MusicBrainz"
              disabled={mbTask.busy || !isValidTrackUri(targetUri)}
              onPress={() => {
                const reqUri = targetUri;
                const reqRev = targetRevRef.current;
                mbTask.run(
                  async (job, progress) => {
                    progress("Reading verified ISRC & querying MusicBrainz…");
                    const resolved =
                      !sourceVariant?.isrc && typeof client?.recordingIdentity === "function"
                        ? await client.recordingIdentity(reqUri, job, { remoteFallback: true })
                        : effectiveTrack || targetTrack;
                    if (
                      !job.cancelled &&
                      targetRevRef.current === reqRev &&
                      targetUriRef.current === reqUri &&
                      resolved?.uri === reqUri &&
                      resolved !== effectiveTrack
                    ) {
                      setFullIdentity(resolved);
                    }
                    const mbRes = await lookupMusicBrainzByIsrc(resolved, client.musicbrainz, job);
                    return { trackUri: reqUri, ...mbRes };
                  },
                  (res) => {
                    if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                    setMbIsrcResult(res);
                  },
                );
              }}
            />
            {isrcRefLinks.map((refLink) => (
              <Button
                key={refLink.id}
                title={refLink.label}
                onPress={() => openExternalSafe(refLink.url)}
              />
            ))}
          </View>
          <Status task={linksTask} />
          <Status task={mbTask} />

          {effectiveLinks.musicbrainzOverride ? (
            <View style={{ marginTop: 6 }}>
              <Label muted>
                Pinned MusicBrainz override: {effectiveLinks.musicbrainzOverride.title || effectiveLinks.musicbrainzOverride.mbid}
              </Label>
              <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
                <Button
                  title="Open Pinned MusicBrainz"
                  onPress={() => openExternalSafe(effectiveLinks.musicbrainzOverride!.url)}
                />
                <Button
                  title="Clear MusicBrainz Override"
                  onPress={() => {
                    overrideStore.clearMusicBrainzOverride(targetUri);
                    setTick((n) => n + 1);
                  }}
                />
              </View>
            </View>
          ) : null}

          {mbIsrcResult && mbIsrcResult.trackUri === targetUri ? (
            <View style={{ marginTop: 6 }}>
              <Label muted>
                MusicBrainz ISRC ({mbIsrcResult.formattedIsrc || "Missing ISRC"}):{" "}
                {mbIsrcResult.outcome === "safe_match"
                  ? "Safe single recording match"
                  : mbIsrcResult.outcome === "choices_shown"
                    ? "Multiple choices — confirm manually"
                    : `No match (${mbIsrcResult.reason})`}
              </Label>
              {mbIsrcResult.choices?.map((choice: any) => (
                <View
                  key={choice.mbid}
                  style={{
                    padding: 8,
                    backgroundColor: "#242834",
                    borderRadius: 8,
                    marginBottom: 4,
                  }}
                >
                  <Label>
                    {choice.title}
                    {choice.disambiguation ? ` (${choice.disambiguation})` : ""}
                  </Label>
                  <Label muted>
                    {choice.artist || "Unknown artist"}
                    {choice.firstReleaseDate ? ` · ${choice.firstReleaseDate}` : ""}
                    {choice.warnings?.length ? ` · ${choice.warnings.join("; ")}` : ""}
                  </Label>
                  <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
                    <Button
                      title="Open in MusicBrainz"
                      onPress={() => openExternalSafe(choice.url)}
                    />
                    <Button
                      title="Pin Match"
                      onPress={() => {
                        overrideStore.setMusicBrainzOverride(targetUri, choice.mbid, choice.title);
                        setTick((n) => n + 1);
                        S.toast("Saved MusicBrainz match override");
                      }}
                    />
                  </View>
                </View>
              ))}
            </View>
          ) : null}

          {(universalLinks && universalLinks.trackUri === targetUri) || effectiveLinks.platforms.length || effectiveLinks.pageUrl ? (
            <View style={{ marginTop: 6 }}>
              <Label muted>
                {universalLinks?.trackUri === targetUri
                  ? universalLinks.publicPageOnly
                    ? universalLinks.fromCache
                      ? "Odesli public page, cached platform links (up to 7 days) & manual links:"
                      : "Odesli public page & manual links. Select a service on the public page."
                    : `${universalLinks.fromCache ? "Cached 7d" : "Live"} Song.link & manual links:`
                  : "Saved external link overrides:"}
              </Label>
              <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginTop: 4 }}>
                {effectiveLinks.pageUrl ? (
                  <Button
                    title={
                      effectiveLinks.pageSource === "manual_override"
                        ? "Open Song.link Page (Override)"
                        : "Open Song.link Page"
                    }
                    active={effectiveLinks.pageSource === "manual_override"}
                    onPress={() => openExternalSafe(effectiveLinks.pageUrl)}
                  />
                ) : null}
                {effectiveLinks.pageUrl ? (
                  <Button
                    title="Copy Song.link URL"
                    onPress={() => copyText(effectiveLinks.pageUrl, "Song.link URL")}
                  />
                ) : null}
                {effectiveLinks.platforms.map((plat: any) => (
                  <Button
                    key={plat.id}
                    title={
                      plat.source === "manual_override"
                        ? `${plat.label} (Override)`
                        : plat.matchStatus === "ambiguous"
                          ? `${plat.label} ⚠`
                          : plat.matchStatus === "metadata_match"
                            ? `${plat.label} (metadata match)`
                            : `${plat.label} (unverified)`
                    }
                    active={plat.source === "manual_override"}
                    onPress={() => openExternalSafe(plat.url)}
                  />
                ))}
              </View>
              {effectiveLinks.platforms
                .filter((p: any) => p.source !== "manual_override" && p.matchStatus === "ambiguous" && p.warnings?.length)
                .map((p: any) => (
                  <Label key={`warn-${p.id}`} muted>
                    ⚠ {p.label}: {p.warnings.join("; ")}
                  </Label>
                ))}
            </View>
          ) : null}

          {isValidTrackUri(targetUri) ? (
            <View style={{ marginTop: 8 }}>
              <Button
                title={
                  showOverrides
                    ? "Hide manual per-track link overrides"
                    : "Manual link overrides for this recording"
                }
                active={showOverrides || effectiveLinks.hasOverrides}
                onPress={() => setShowOverrides((v) => !v)}
              />
              {showOverrides ? (
                <View style={{ padding: 8, backgroundColor: "#242834", borderRadius: 8 }}>
                  <Label muted>
                    Overrides apply strictly to this exact Spotify recording URI ({targetUri}) and never modify Spotify playback.
                  </Label>
                  <Choices
                    value={overridePlatform}
                    onChange={setOverridePlatform}
                    items={OVERRIDE_PLATFORMS.map(([pid, label]): [string, string] => [pid, label])}
                  />
                  <Field
                    label="HTTPS external link URL"
                    value={overrideUrlInput}
                    onChange={setOverrideUrlInput}
                  />
                  <Field
                    label="Note (optional, e.g. 2011 Remaster)"
                    value={overrideNoteInput}
                    onChange={setOverrideNoteInput}
                  />
                  <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
                    <Button
                      title="Save Override"
                      onPress={() => {
                        try {
                          overrideStore.setPlatformOverride(
                            targetUri,
                            overridePlatform,
                            overrideUrlInput,
                            overrideNoteInput,
                          );
                          setOverrideUrlInput("");
                          setOverrideNoteInput("");
                          setOverrideMessage(`Saved ${overridePlatform} override.`);
                          setTick((n) => n + 1);
                        } catch (error: any) {
                          setOverrideMessage(error?.message || "Invalid override URL.");
                        }
                      }}
                    />
                    <Button
                      title="Clear Selected Platform"
                      onPress={() => {
                        overrideStore.clearPlatformOverride(targetUri, overridePlatform);
                        setOverrideMessage(`Cleared ${overridePlatform} override.`);
                        setTick((n) => n + 1);
                      }}
                    />
                    <Button
                      title="Reset Track Overrides"
                      onPress={() => {
                        overrideStore.clearTrack(targetUri);
                        setOverrideMessage("Cleared all overrides for this recording.");
                        setTick((n) => n + 1);
                      }}
                    />
                  </View>
                  {overrideMessage ? <Label muted>{overrideMessage}</Label> : null}
                </View>
              ) : null}
            </View>
          ) : null}
        </View>
      ) : (
        <Label muted>Select or play a track to copy clean links, inspect ISRC variants, or manage overrides.</Label>
      )}

      <Collapsible
        title="DJ / Harmonic Info (Opt-in)"
        summary="ReccoBeats · BPM & Camelot"
        defaultOpen={false}
      >
        <Label muted>{RECCOBEATS_DISCLOSURE}</Label>
        {isTrackTarget && targetTrack ? (
          <View>
            <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
              <Button
                title="Fetch BPM & Key"
                disabled={harmonicTask.busy || !isTrackTarget}
                onPress={() => {
                  const reqUri = targetUri;
                  const reqRev = targetRevRef.current;
                  setHarmonicMatches([]);
                  setHarmonicMessage("");
                  harmonicTask.run(
                    async (job, progress) => {
                      const trackObj = effectiveTrack || targetTrack;
                      const trackId = extractSpotifyTrackId(trackObj);
                      if (!trackId) {
                        return { trackUri: reqUri, features: null, message: "No valid 22-character Spotify track ID." };
                      }
                      const reqFn = client?.request || client?.musicbrainz?.request || makeHttp();
                      const res = await fetchAudioFeaturesBatch([trackObj], {
                        request: reqFn,
                        storage: S.Platform.Storage,
                        job,
                        progress,
                      });
                      const features = res.features[trackId] || null;
                      let message = "";
                      if (res.cancelled) {
                        message = "Audio features lookup cancelled.";
                      } else if (res.rateLimited) {
                        const waitSec = Math.max(1, Math.ceil((res.retryAfterMs || 30000) / 1000));
                        message = `ReccoBeats rate limit reached. Retry in ${waitSec}s.`;
                      } else if (!features) {
                        message = "No audio features returned by ReccoBeats for this track.";
                      } else if (res.cachedCount > 0) {
                        message = "Loaded from local cache (@suite/audio-features-v1).";
                      }
                      return { trackUri: reqUri, features, message };
                    },
                    (res) => {
                      if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                      setAudioFeaturesResult(res);
                    },
                    { deliverCancelled: true },
                  );
                }}
              />
              <Button
                title="Batch Enrich Library (Next 200)"
                disabled={harmonicTask.busy}
                onPress={() => {
                  const reqUri = targetUri;
                  const reqRev = targetRevRef.current;
                  setHarmonicMessage("");
                  harmonicTask.run(
                    async (job, progress) => {
                      progress("Collecting cached library tracks for batch enrichment…");
                      const seen = new Set<string>();
                      const pool: any[] = [];
                      const addTrack = (t: any) => {
                        const id = extractSpotifyTrackId(t);
                        if (!id || seen.has(id)) return;
                        seen.add(id);
                        pool.push(t);
                      };
                      addTrack(effectiveTrack || targetTrack);
                      try {
                        if (typeof client?.likedSnapshots?.readSlots === "function") {
                          const slots = await client.likedSnapshots.readSlots();
                          if (job.cancelled) return { trackUri: reqUri, cancelled: true, message: "Cancelled." };
                          if (Array.isArray(slots)) {
                            for (const slot of slots) {
                              for (const t of Array.isArray(slot?.tracks) ? slot.tracks : []) {
                                addTrack(t);
                              }
                            }
                          }
                        }
                      } catch {
                        // Ignore unreadable snapshot slots.
                      }
                      try {
                        const rawPl = S.Platform.Storage?.get?.("@suite/playlist-index-v1");
                        if (Array.isArray(rawPl?.playlists)) {
                          for (const pl of rawPl.playlists) {
                            for (const t of Array.isArray(pl?.tracks) ? pl.tracks : []) {
                              addTrack(t);
                            }
                          }
                        }
                      } catch {
                        // Ignore missing playlist index cache.
                      }
                      const reqFn = client?.request || client?.musicbrainz?.request || makeHttp();
                      const res = await fetchAudioFeaturesBatch(pool, {
                        request: reqFn,
                        storage: S.Platform.Storage,
                        job,
                        progress,
                        maxUncached: 200,
                      });
                      const trackId = extractSpotifyTrackId(effectiveTrack || targetTrack);
                      const targetFeatures = trackId ? res.features[trackId] || new AudioFeaturesCache(S.Platform.Storage).get(trackId) : null;
                      const remNote = res.remainingUncached > 0 ? ` · ${res.remainingUncached} uncached remaining` : "";
                      let message = "";
                      if (res.cancelled) {
                        message = `Cancelled. Saved ${res.fetchedCount} newly enriched track(s) permanently${remNote}.`;
                      } else if (res.rateLimited) {
                        const waitSec = Math.max(1, Math.ceil((res.retryAfterMs || 30000) / 1000));
                        message = `ReccoBeats rate limit (retry in ${waitSec}s). Saved ${res.fetchedCount} new, ${res.cachedCount} already saved${remNote}.`;
                      } else {
                        message = `Batch saved: ${res.fetchedCount} new, ${res.cachedCount} already cached, ${res.missingCount + res.cachedMissCount} unavailable (${res.chunksRequested} request(s))${remNote}.`;
                      }
                      return { trackUri: reqUri, features: targetFeatures, message };
                    },
                    (res) => {
                      if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                      if (res.features) {
                        setAudioFeaturesResult({
                          trackUri: reqUri,
                          features: res.features,
                          message: "",
                        });
                      }
                      setHarmonicMessage(res.message || "");
                    },
                    { deliverCancelled: true },
                  );
                }}
              />
              <Button
                title="Queue Compatible Tracks"
                disabled={
                  harmonicTask.busy ||
                  !(
                    audioFeaturesResult &&
                    audioFeaturesResult.trackUri === targetUri &&
                    audioFeaturesResult.features &&
                    (audioFeaturesResult.features.camelot || audioFeaturesResult.features.tempo != null)
                  )
                }
                onPress={() => {
                  const reqUri = targetUri;
                  const reqRev = targetRevRef.current;
                  const seedFeatures = audioFeaturesResult?.features;
                  if (!seedFeatures) return;
                  harmonicTask.run(
                    async (job, progress) => {
                      progress("Matching cached library tracks…");
                      const featureCache = new AudioFeaturesCache(S.Platform.Storage);
                      const seenUris = new Set<string>();
                      const cachedCandidates: Array<{ track: any; features: any }> = [];
                      let libraryCount = 0;

                      const addCandidate = (t: any) => {
                        if (!t?.uri || seenUris.has(t.uri)) return;
                        seenUris.add(t.uri);
                        libraryCount += 1;
                        const id = extractSpotifyTrackId(t);
                        if (!id) return;
                        const feat = featureCache.get(id);
                        if (feat) cachedCandidates.push({ track: t, features: feat });
                      };

                      try {
                        if (typeof client?.likedSnapshots?.readSlots === "function") {
                          const slots = await client.likedSnapshots.readSlots();
                          if (job.cancelled) return { matches: [], message: "Cancelled." };
                          if (Array.isArray(slots)) {
                            for (const slot of slots) {
                              for (const t of Array.isArray(slot?.tracks) ? slot.tracks : []) {
                                addCandidate(t);
                              }
                            }
                          }
                        }
                      } catch {
                        // Ignore unreadable snapshot slots.
                      }

                      try {
                        const rawPl = S.Platform.Storage?.get?.("@suite/playlist-index-v1");
                        if (Array.isArray(rawPl?.playlists)) {
                          for (const pl of rawPl.playlists) {
                            for (const t of Array.isArray(pl?.tracks) ? pl.tracks : []) {
                              addCandidate(t);
                            }
                          }
                        }
                      } catch {
                        // Ignore missing playlist index cache.
                      }

                      const seedId = extractSpotifyTrackId(effectiveTrack || targetTrack) || "";
                      const matches = matchHarmonicTracks(
                        { uri: reqUri, id: seedId, features: seedFeatures },
                        cachedCandidates,
                        { bpmTolerancePct: 4, limit: 25 },
                      );
                      const toQueue = matches.slice(0, 10);
                      let queued = 0;
                      for (const m of toQueue) {
                        if (!m.uri) continue;
                        try {
                          S.Queue.add(m.uri);
                          queued += 1;
                        } catch {
                          // Continue queueing remaining compatible tracks.
                        }
                      }
                      const message = matches.length
                        ? `Queued ${queued} of ${matches.length} compatible track(s) (scanned ${cachedCandidates.length} enriched of ${libraryCount} cached library tracks).`
                        : `No harmonic matches found (scanned ${cachedCandidates.length} enriched of ${libraryCount} cached library tracks). Enrich a playlist in Sort Play or Shuffle+ first.`;
                      return { matches, message, queued };
                    },
                    (res) => {
                      if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                      setHarmonicMatches(res.matches || []);
                      setHarmonicMessage(res.message || "");
                      if (res.queued > 0) S.toast(`Queued ${res.queued} compatible track(s)`);
                    },
                  );
                }}
              />
            </View>
            <Status task={harmonicTask} />
            {audioFeaturesResult && audioFeaturesResult.trackUri === targetUri ? (
              <View style={{ marginTop: 4 }}>
                {audioFeaturesResult.features ? (
                  <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 4 }}>
                    {audioFeaturesResult.features.camelot ? (
                      <Label>Key: {audioFeaturesResult.features.camelot}</Label>
                    ) : null}
                    {audioFeaturesResult.features.tempo != null ? (
                      <Label>BPM: {Math.round(audioFeaturesResult.features.tempo)}</Label>
                    ) : null}
                    {audioFeaturesResult.features.energy != null ? (
                      <Label>Energy: {Math.round(audioFeaturesResult.features.energy * 100)}%</Label>
                    ) : null}
                    {audioFeaturesResult.features.valence != null ? (
                      <Label>Valence: {Math.round(audioFeaturesResult.features.valence * 100)}%</Label>
                    ) : null}
                    {audioFeaturesResult.features.danceability != null ? (
                      <Label>Dance: {Math.round(audioFeaturesResult.features.danceability * 100)}%</Label>
                    ) : null}
                  </View>
                ) : null}
                {audioFeaturesResult.features && !audioFeaturesResult.message ? (
                  <Label muted>{formatAudioFeatureSummary(audioFeaturesResult.features)}</Label>
                ) : null}
                {audioFeaturesResult.message ? (
                  <Label muted>{audioFeaturesResult.message}</Label>
                ) : null}
              </View>
            ) : null}
            {harmonicMessage ? <Label muted>{harmonicMessage}</Label> : null}
            {harmonicMatches.length ? (
              <View style={{ marginTop: 4 }}>
                {harmonicMatches.slice(0, 10).map((m: any) => (
                  <View
                    key={m.uri || m.id}
                    style={{
                      padding: 6,
                      backgroundColor: "#242834",
                      borderRadius: 8,
                      marginBottom: 4,
                    }}
                  >
                    <Label>{m.track?.title || m.uri}</Label>
                    <Label muted>
                      {m.track?.artist ? `${m.track.artist} · ` : ""}
                      {m.why}
                    </Label>
                  </View>
                ))}
              </View>
            ) : null}
          </View>
        ) : (
          <Label muted>Select or play a track to fetch BPM, Camelot key, and harmonic matches.</Label>
        )}
      </Collapsible>

      <Collapsible
        title="Open Knowledge (Opt-in)"
        summary="MusicBrainz · Wikidata · Wikipedia"
        defaultOpen={false}
      >
        <Label muted>
          Sends requests to MusicBrainz, Wikidata, and Wikipedia only when you press Load below.
        </Label>
        {isTrackTarget && targetTrack ? (
          <View>
            <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
              <Button
                title="Load Lineage & Lore"
                disabled={knowledgeTask.busy}
                onPress={() => {
                  const reqUri = targetUri;
                  const reqRev = targetRevRef.current;
                  knowledgeTask.run(
                    async (job, progress) => {
                      const reqFn = client?.request || client?.musicbrainz?.request;
                      const okClient = getOpenKnowledgeClient(reqFn);
                      const initialTrack = effectiveTrack || targetTrack;
                      let trackObj = initialTrack;
                      const initialArtists = Array.isArray(trackObj?.artists) ? trackObj.artists : [];
                      const initialPrimaryArtist = initialArtists.find((a: any) => a?.name?.trim()) || null;
                      const initialArtistId = extractSpotifyArtistId(initialPrimaryArtist?.uri || "");
                      const initialAlbumUri =
                        (trackObj as any)?.albumUri ||
                        (typeof (trackObj as any)?.album === "object" ? (trackObj as any)?.album?.uri : "");
                      const initialIsrc = classifyRecordingVariant(trackObj).isrc;

                      if (
                        (!initialIsrc || !initialArtistId || !initialAlbumUri) &&
                        typeof client?.recordingIdentity === "function"
                      ) {
                        progress("Reading track identity metadata…");
                        try {
                          const hydrated = await client.recordingIdentity(reqUri, job, { remoteFallback: true });
                          if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                          if (hydrated && hydrated.uri === reqUri) {
                            trackObj = hydrated;
                            if (targetRevRef.current === reqRev && targetUriRef.current === reqUri) {
                              setFullIdentity(hydrated);
                            }
                          }
                        } catch (err: any) {
                          if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                          if (Number(err?.status) === 429) {
                            // Continue with available track metadata; individual services report rate limits.
                          }
                        }
                      }

                      const resolvedVariant = classifyRecordingVariant(trackObj);
                      const resolvedTrackArtists = extractTrackArtists(trackObj);
                      const resolvedPrimaryArtistObj = Array.isArray(trackObj?.artists)
                        ? trackObj.artists.find((a: any) => a?.name?.trim())
                        : null;
                      const resolvedArtistName = String(
                        resolvedPrimaryArtistObj?.name || resolvedTrackArtists[0] || primaryArtistName || "",
                      ).trim();
                      const resolvedSpotifyArtistId =
                        extractSpotifyArtistId(resolvedPrimaryArtistObj?.uri || "") || primarySpotifyArtistId;
                      const resolvedAlbumUri =
                        (trackObj as any)?.albumUri ||
                        (typeof (trackObj as any)?.album === "object" ? (trackObj as any)?.album?.uri : "");

                      let recordingMbid = effectiveLinks.musicbrainzOverride?.mbid || "";
                      let lineageStatus = "";
                      let lineage: any = null;
                      let resolvedArtistMbid = "";

                      if (!recordingMbid && mbIsrcResult?.trackUri === reqUri) {
                        if (mbIsrcResult.outcome === "safe_match" && mbIsrcResult.choices?.[0]?.mbid) {
                          recordingMbid = mbIsrcResult.choices[0].mbid;
                        } else if (mbIsrcResult.outcome === "choices_shown") {
                          lineageStatus = "ambiguous";
                        } else if (mbIsrcResult.outcome === "no_match") {
                          lineageStatus = "not_found";
                        }
                      }

                      if (!recordingMbid && !lineageStatus && resolvedVariant?.isrc && client?.musicbrainz) {
                        progress("Checking MusicBrainz ISRC match…");
                        try {
                          const isrcRes = await lookupMusicBrainzByIsrc(trackObj, client.musicbrainz, job);
                          if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                          if (
                            (isrcRes.outcome === "safe_match" || isrcRes.outcome === "choices_shown") &&
                            targetRevRef.current === reqRev &&
                            targetUriRef.current === reqUri
                          ) {
                            setMbIsrcResult({ trackUri: reqUri, ...isrcRes });
                          }
                          if (isrcRes.outcome === "safe_match" && isrcRes.choices?.[0]?.mbid) {
                            recordingMbid = isrcRes.choices[0].mbid;
                          } else if (isrcRes.outcome === "choices_shown") {
                            lineageStatus = "ambiguous";
                          } else {
                            lineageStatus = "not_found";
                          }
                        } catch (err: any) {
                          if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                          lineageStatus = Number(err?.status) === 429 ? "rate_limited" : "not_found";
                        }
                      }

                      if (recordingMbid && client?.musicbrainz?.recordingRelationships) {
                        progress("Loading MusicBrainz relationships…");
                        try {
                          lineage = await client.musicbrainz.recordingRelationships(recordingMbid, job);
                          if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                          lineageStatus = lineage?.found ? "ok" : (lineage?.reason || "not_found");
                        } catch (err: any) {
                          if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                          lineageStatus = Number(err?.status) === 429 ? "rate_limited" : "error";
                        }
                      } else if (!lineageStatus) {
                        lineageStatus = "not_found";
                      }

                      if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                      progress("Loading Wikidata-verified Wikipedia summary…");
                      let artistLore: any = null;
                      try {
                        artistLore = await okClient.lookupArtistLore(
                          {
                            artistName: resolvedArtistName,
                            spotifyArtistId: resolvedSpotifyArtistId,
                            mbid: "",
                          },
                          job,
                        );
                      } catch {
                        artistLore = { found: false, reason: "error", attribution: WIKIPEDIA_ATTRIBUTION };
                      }
                      if (job.cancelled || artistLore?.reason === "cancelled") {
                        return { trackUri: reqUri, cancelled: true };
                      }

                      if (artistLore?.artistMbid) {
                        resolvedArtistMbid = artistLore.artistMbid;
                      } else if (
                        !artistLore?.found &&
                        artistLore?.reason !== "rate_limited" &&
                        artistLore?.reason !== "cancelled" &&
                        resolvedSpotifyArtistId &&
                        client?.musicbrainz?.resolveArtistMbidBySpotifyId
                      ) {
                        progress("Verifying artist on MusicBrainz…");
                        const artistMatch = await client.musicbrainz
                          .resolveArtistMbidBySpotifyId(resolvedSpotifyArtistId, resolvedArtistName, job)
                          .catch(() => null);
                        if (job.cancelled) return { trackUri: reqUri, cancelled: true };
                        if (artistMatch?.found && artistMatch.mbid) {
                          resolvedArtistMbid = artistMatch.mbid;
                          try {
                            artistLore = await okClient.lookupArtistLore(
                              {
                                artistName: resolvedArtistName,
                                spotifyArtistId: "",
                                mbid: resolvedArtistMbid,
                              },
                              job,
                            );
                          } catch {
                            artistLore = { found: false, reason: "error", attribution: WIKIPEDIA_ATTRIBUTION };
                          }
                          if (job.cancelled || artistLore?.reason === "cancelled") {
                            return { trackUri: reqUri, cancelled: true };
                          }
                        }
                      }

                      let albumLore: any = null;
                      if (resolvedAlbumUri) {
                        try {
                          albumLore = await okClient.lookupAlbumLore(
                            {
                              albumTitle: typeof trackObj?.album === "string" ? trackObj.album : "",
                              artistName: resolvedArtistName,
                              spotifyAlbumId: resolvedAlbumUri,
                            },
                            job,
                          );
                        } catch {
                          albumLore = { found: false, reason: "error", attribution: WIKIPEDIA_ATTRIBUTION };
                        }
                        if (job.cancelled || albumLore?.reason === "cancelled") {
                          return { trackUri: reqUri, cancelled: true };
                        }
                      }

                      return {
                        trackUri: reqUri,
                        cancelled: false,
                        recordingMbid,
                        resolvedArtistMbid,
                        lineageStatus,
                        lineage,
                        artistLore,
                        albumLore,
                      };
                    },
                    (res) => {
                      if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                      setKnowledgeResult(res);
                    },
                    { deliverCancelled: true },
                  );
                }}
              />
              {primaryArtistName ? (
                <Button
                  title={isArtistWatched ? `Watching ${primaryArtistName} ✓` : `Watch Artist`}
                  active={isArtistWatched}
                  onPress={() => {
                    try {
                      if (isArtistWatched) {
                        watchlistStore.remove({
                          spotifyArtistId: primarySpotifyArtistId,
                          artistName: primaryArtistName,
                        });
                        S.toast(`Removed ${primaryArtistName} from watchlist`);
                      } else {
                        watchlistStore.add({
                          artistName: primaryArtistName,
                          spotifyArtistId: primarySpotifyArtistId,
                          artistMbid:
                            knowledgeResult?.trackUri === targetUri
                              ? knowledgeResult.resolvedArtistMbid || ""
                              : "",
                        });
                        S.toast(`Added ${primaryArtistName} to watchlist`);
                      }
                      setTick((n) => n + 1);
                    } catch (err: any) {
                      S.toast(err?.message || "Could not update watchlist");
                    }
                  }}
                />
              ) : null}
            </View>
            <Status task={knowledgeTask} />

            {knowledgeResult && knowledgeResult.trackUri === targetUri ? (
              <View style={{ padding: 10, backgroundColor: palette.card, borderRadius: 10, marginTop: 6 }}>
                {knowledgeResult.cancelled ? (
                  <Label muted>Lookup cancelled.</Label>
                ) : (
                  <View>
                    <Label>MusicBrainz Lineage &amp; Art</Label>
                    {knowledgeResult.lineageStatus === "ok" && knowledgeResult.lineage ? (
                      <View style={{ marginBottom: 6 }}>
                        {([
                          ["samples", "Samples"],
                          ["sampledBy", "Sampled by"],
                          ["covers", "Covers"],
                          ["coveredBy", "Covered by"],
                          ["remixes", "Remixes"],
                          ["remixedBy", "Remixed by"],
                        ] as const).map(([bucket, heading]) => {
                          const items = knowledgeResult.lineage[bucket];
                          if (!Array.isArray(items) || !items.length) return null;
                          return (
                            <View key={bucket} style={{ marginBottom: 4 }}>
                              <Label muted>{heading} ({items.length}):</Label>
                              <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
                                {items.slice(0, 6).map((rel: any) => (
                                  <Button
                                    key={`${bucket}:${rel.mbid}`}
                                    title={rel.title || rel.mbid}
                                    onPress={() => openExternalSafe(rel.url)}
                                  />
                                ))}
                              </View>
                            </View>
                          );
                        })}
                        {!knowledgeResult.lineage.samples?.length &&
                        !knowledgeResult.lineage.sampledBy?.length &&
                        !knowledgeResult.lineage.covers?.length &&
                        !knowledgeResult.lineage.coveredBy?.length &&
                        !knowledgeResult.lineage.remixes?.length &&
                        !knowledgeResult.lineage.remixedBy?.length ? (
                          <Label muted>No sample, cover, or remix links listed for this recording.</Label>
                        ) : null}
                        {knowledgeResult.lineage.releaseArt ? (
                          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginTop: 4 }}>
                            <Button
                              title="Front Art (1200px)"
                              onPress={() => openExternalSafe(knowledgeResult.lineage.releaseArt.front1200)}
                            />
                            <Button
                              title="Back Art (1200px)"
                              onPress={() => openExternalSafe(knowledgeResult.lineage.releaseArt.back1200)}
                            />
                            <Button
                              title="Cover Art Archive"
                              onPress={() => openExternalSafe(knowledgeResult.lineage.releaseArt.release)}
                            />
                          </View>
                        ) : null}
                      </View>
                    ) : (
                      <Label muted>
                        {knowledgeResult.lineageStatus === "ambiguous"
                          ? "Multiple MusicBrainz recordings matched — pin one above first."
                          : knowledgeResult.lineageStatus === "rate_limited"
                            ? "MusicBrainz rate limited — wait before retrying."
                            : knowledgeResult.lineageStatus === "error"
                              ? "Could not load MusicBrainz relationships."
                              : "No verified MusicBrainz recording match found."}
                      </Label>
                    )}

                    <Label>Wikipedia Lore</Label>
                    {knowledgeResult.artistLore?.found ? (
                      <View style={{ marginBottom: 6 }}>
                        <Label>{knowledgeResult.artistLore.title}</Label>
                        {knowledgeResult.artistLore.extract ? (
                          <Label muted>{knowledgeResult.artistLore.extract}</Label>
                        ) : null}
                        <Button
                          title="Open Wikipedia Article"
                          onPress={() => openExternalSafe(knowledgeResult.artistLore.wikipediaUrl)}
                        />
                        <Label muted>{knowledgeResult.artistLore.attribution || WIKIPEDIA_ATTRIBUTION}</Label>
                      </View>
                    ) : (
                      <Label muted>
                        Artist lore:{" "}
                        {knowledgeResult.artistLore?.reason === "rate_limited"
                          ? "Rate limited — wait before retrying."
                          : knowledgeResult.artistLore?.reason === "ambiguous"
                            ? "Ambiguous Wikidata match — skipped."
                            : knowledgeResult.artistLore?.reason === "error"
                              ? "Lookup failed."
                              : "No verified Wikidata/Wikipedia match."}
                      </Label>
                    )}

                    {knowledgeResult.albumLore ? (
                      knowledgeResult.albumLore.found ? (
                        <View style={{ marginTop: 4 }}>
                          <Label>{knowledgeResult.albumLore.title} (Album)</Label>
                          {knowledgeResult.albumLore.extract ? (
                            <Label muted>{knowledgeResult.albumLore.extract}</Label>
                          ) : null}
                          <Button
                            title="Open Album Article"
                            onPress={() => openExternalSafe(knowledgeResult.albumLore.wikipediaUrl)}
                          />
                          <Label muted>{knowledgeResult.albumLore.attribution || WIKIPEDIA_ATTRIBUTION}</Label>
                        </View>
                      ) : (
                        <Label muted>
                          Album lore:{" "}
                          {knowledgeResult.albumLore.reason === "rate_limited"
                            ? "Rate limited — wait before retrying."
                            : knowledgeResult.albumLore.reason === "ambiguous"
                              ? "Ambiguous match — skipped."
                              : "No verified album match."}
                        </Label>
                      )
                    ) : null}
                  </View>
                )}
              </View>
            ) : null}
          </View>
        ) : (
          <Label muted>Select or play a track to load MusicBrainz lineage, cover art links, and Wikipedia lore.</Label>
        )}
      </Collapsible>

      <Collapsible
        title="Song Meaning & Community Annotations"
        summary="Opt-in Genius"
        defaultOpen={false}
      >
        <Label muted>
          Opt-in Genius toggle and Client Access Token are configured in Spotify Plus Settings.
        </Label>
        {isTrackTarget && targetTrack ? (
          <View>
            <Field
              label="Manual Genius Song ID or URL (optional)"
              value={geniusManualInput}
              onChange={setGeniusManualInput}
            />
            <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 6 }}>
              <Button
                title="Load song meaning"
                disabled={geniusTask.busy}
                onPress={() => {
                  const reqUri = targetUri;
                  const reqRev = targetRevRef.current;
                  const manualRaw = geniusManualInput.trim();
                  geniusTask.run(
                    async (job, progress) => {
                      progress("Loading Genius song meaning & community annotations…");
                      const opts: Record<string, any> = {
                        api: S,
                        job,
                      };
                      if (manualRaw) {
                        const parsed = parseManualGeniusInput(manualRaw);
                        if (!parsed.valid) {
                          return {
                            trackUri: reqUri,
                            ok: false,
                            status: "invalid_manual_override",
                            message: parsed.error,
                            song: null,
                            story: "",
                            annotations: [],
                            annotationsLabel: COMMUNITY_ANNOTATIONS_LABEL,
                            attribution: GENIUS_ATTRIBUTION,
                            fallbackUrl: buildGeniusSearchUrl(effectiveTrack || targetTrack),
                            fromCache: false,
                          };
                        }
                        if (parsed.songId) opts.manualSongId = parsed.songId;
                        else if (parsed.url) opts.manualUrl = parsed.url;
                      }
                      try {
                        const res = await getMeaning(effectiveTrack || targetTrack, opts);
                        return { trackUri: reqUri, ...res };
                      } catch (err: any) {
                        const safeDetail = redactGeniusErrorText(err?.message || String(err || ""));
                        return {
                          trackUri: reqUri,
                          ok: false,
                          status: "error",
                          message: safeDetail
                            ? `Could not load Genius song meaning (${safeDetail}). Open on Genius instead.`
                            : "Could not load Genius song meaning. Open on Genius instead.",
                          song: null,
                          story: "",
                          annotations: [],
                          annotationsLabel: COMMUNITY_ANNOTATIONS_LABEL,
                          attribution: GENIUS_ATTRIBUTION,
                          fallbackUrl: buildGeniusSearchUrl(effectiveTrack || targetTrack),
                          fromCache: false,
                        };
                      }
                    },
                    (res) => {
                      if (targetRevRef.current !== reqRev || targetUriRef.current !== reqUri) return;
                      setGeniusResult(res);
                    },
                  );
                }}
              />
              <Button
                title="Open on Genius"
                onPress={() => openExternalSafe(geniusFallbackUrl)}
              />
              {geniusManualInput ? (
                <Button
                  title="Clear override"
                  onPress={() => setGeniusManualInput("")}
                />
              ) : null}
            </View>
            <Status task={geniusTask} />

            {geniusResult && geniusResult.trackUri === targetUri ? (
              <View
                style={{
                  padding: 10,
                  backgroundColor: palette.card,
                  borderRadius: 10,
                  marginTop: 6,
                }}
              >
                {geniusResult.ok ? (
                  <View>
                    <Label>
                      {geniusResult.song?.title || effectiveTrack?.title || targetUri}
                    </Label>
                    <Label muted>
                      {geniusResult.song?.primaryArtist || effectiveTrack?.artist || ""}
                      {geniusResult.matchSource === "manual"
                        ? " · Manual Genius override"
                        : ` · Match confidence ${Math.round((geniusResult.confidence || 0) * 100)}%`}
                      {geniusResult.fromCache ? " · Cached" : ""}
                    </Label>
                    <Label>Song Story</Label>
                    <Label muted>
                      {geniusResult.story
                        ? geniusResult.story
                        : "No song story available on Genius for this track."}
                    </Label>
                    <Label>
                      {geniusResult.annotationsLabel || COMMUNITY_ANNOTATIONS_LABEL} (
                      {geniusResult.annotations?.length || 0})
                    </Label>
                    {geniusResult.annotations?.length ? (
                      <View>
                        {geniusResult.annotations.map((ann: any) => (
                          <View
                            key={ann.id}
                            style={{
                              padding: 8,
                              backgroundColor: "#242834",
                              borderRadius: 8,
                              marginBottom: 6,
                            }}
                          >
                            {ann.fragment ? <Label>“{ann.fragment}”</Label> : null}
                            <Label muted>{ann.body}</Label>
                            <Label muted>
                              {ann.label || COMMUNITY_ANNOTATIONS_LABEL}
                              {typeof ann.votes === "number" ? ` · Votes: ${ann.votes}` : ""}
                            </Label>
                          </View>
                        ))}
                      </View>
                    ) : (
                      <Label muted>No community annotations available for this track.</Label>
                    )}
                    {geniusResult.message ? (
                      <Label muted>{geniusResult.message}</Label>
                    ) : null}
                  </View>
                ) : (
                  <View>
                    <Label muted>{geniusResult.message}</Label>
                    {geniusResult.candidates?.length ? (
                      <View style={{ marginTop: 4 }}>
                        <Label muted>Candidate Genius IDs (paste above to override):</Label>
                        {geniusResult.candidates.map((cand: any) => (
                          <Label key={cand.id} muted>
                            #{cand.id} · {cand.title} — {cand.primaryArtist}
                          </Label>
                        ))}
                      </View>
                    ) : null}
                  </View>
                )}
                <Label muted>{geniusResult.attribution || GENIUS_ATTRIBUTION}</Label>
              </View>
            ) : null}
          </View>
        ) : (
          <View>
            <Label muted>
              Select or play a track to load Genius song meaning and community annotations.
            </Label>
            {onResolveCurrentTrack ? (
              <Button
                title="Use current track"
                onPress={onResolveCurrentTrack}
              />
            ) : null}
          </View>
        )}
      </Collapsible>

      <Label large>NowPlaying Badges &amp; Spotify Code</Label>
      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6, marginBottom: 8 }}>
        <Button
          title={`Overlay HUD: ${badgeSettings.enabled ? "ON" : "OFF"}`}
          active={badgeSettings.enabled}
          onPress={() => updateBadges({ enabled: !badgeSettings.enabled })}
        />
        <Button
          title={`Release & Age: ${badgeSettings.showReleaseAge ? "ON" : "OFF"}`}
          active={badgeSettings.showReleaseAge}
          onPress={() => updateBadges({ showReleaseAge: !badgeSettings.showReleaseAge })}
        />
        <Button
          title={`Rating & Plays: ${badgeSettings.showRatingAndPlays ? "ON" : "OFF"}`}
          active={badgeSettings.showRatingAndPlays}
          onPress={() =>
            updateBadges({ showRatingAndPlays: !badgeSettings.showRatingAndPlays })
          }
        />
        <Button
          title={`Quick +BM: ${badgeSettings.showQuickBookmark ? "ON" : "OFF"}`}
          active={badgeSettings.showQuickBookmark}
          onPress={() =>
            updateBadges({ showQuickBookmark: !badgeSettings.showQuickBookmark })
          }
        />
        <Button
          title={`Code Pill: ${badgeSettings.showSpotifyCodeButton ? "ON" : "OFF"}`}
          active={badgeSettings.showSpotifyCodeButton}
          onPress={() =>
            updateBadges({
              showSpotifyCodeButton: !badgeSettings.showSpotifyCodeButton,
            })
          }
        />
      </View>

      {isTrackTarget && codeUrl ? (
        <View
          style={{
            padding: 12,
            backgroundColor: "#181818",
            borderRadius: 12,
            alignItems: "center",
            marginBottom: 8,
          }}
        >
          <Label>Scannable Spotify Code (Charcoal Non-AMOLED)</Label>
          <Image
            src={codeUrl}
            style={{
              width: 240,
              height: 60,
              borderRadius: 8,
              backgroundColor: "#181818",
              marginTop: 6,
            }}
          />
          <View
            style={{
              flexDirection: "row",
              alignItems: "center",
              justifyContent: "center",
              height: 18,
              marginTop: 6,
              marginBottom: 8,
            }}
          >
            {codeBars.map((ratio, idx) => (
              <View
                key={idx}
                style={{
                  width: 3,
                  height: Math.max(4, Math.round(ratio * 16)),
                  backgroundColor: "#66A6F5CE",
                  borderRadius: 2,
                  marginHorizontal: 2,
                }}
              />
            ))}
          </View>
          <Button
            title="Open Scannable PNG in Browser"
            onPress={() => openExternalSafe(codeUrl)}
          />
        </View>
      ) : null}
        </View>
      ) : null}
    </View>
  );
}
