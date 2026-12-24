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
  notifyPhase3Subscribers,
  subscribePhase3Updates,
  syncPhase3RuntimeTimers,
} from "./phase3-overlay";

const peekStore = new UpNextPeekStore(S.Platform.Storage);
const smartSkipStore = new SmartSkipStore(S.Platform.Storage);
const npBadgeStore = new NowPlayingBadgeStore(S.Platform.Storage);
const discoveryPrefsStore = new DiscoveryPrefsStore(S.Platform.Storage);
const overrideStore = new RecordingOverrideStore(S.Platform.Storage);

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

  const variantTask = useTask();
  const linksTask = useTask();
  const mbTask = useTask();
  const geniusTask = useTask();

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
    setVariantResult(null);
    setFullIdentity(null);
    setMbIsrcResult(null);
    setOverrideMessage("");
    setOverrideUrlInput("");
    setOverrideNoteInput("");
    setGeniusResult(null);
    setGeniusManualInput("");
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
