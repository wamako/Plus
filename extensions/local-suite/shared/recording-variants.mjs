import { clean, normalizeTitleArtistKey } from "./model.mjs";
import {
  buildStudioSearchQuery,
  extractTrackArtists,
  stripVersionSuffixes,
} from "./smart-skip.mjs";

const OVERRIDES_KEY = "@suite/recording-overrides-v1";
const TRACK_URI_RE = /^spotify:track:([A-Za-z0-9]{22})$/;
const ISRC_RE = /^[A-Z]{2}[A-Z0-9]{3}\d{7}$/;
const MBID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const MAX_OVERRIDE_TRACKS = 500;
const DURATION_TOLERANCE_MS = 3000;

export const OVERRIDE_PLATFORMS = [
  ["appleMusic", "Apple Music"],
  ["youtubeMusic", "YouTube Music"],
  ["youtube", "YouTube"],
  ["tidal", "TIDAL"],
  ["deezer", "Deezer"],
  ["soundcloud", "SoundCloud"],
  ["amazonMusic", "Amazon Music"],
  ["bandcamp", "Bandcamp"],
  ["musicbrainz", "MusicBrainz"],
  ["songlink", "Song.link"],
];

const OVERRIDE_PLATFORM_LABELS = Object.assign(
  Object.create(null),
  Object.fromEntries(OVERRIDE_PLATFORMS),
);

function hasOwn(obj, key) {
  return Boolean(obj && Object.prototype.hasOwnProperty.call(obj, key));
}

function isRateLimitError(error) {
  return Number(error?.status) === 429 || /\b429\b/.test(String(error?.message || ""));
}

function explicitSide(status) {
  if (status === "explicit" || status === "tagged_explicit") return "explicit";
  if (status === "clean" || status === "tagged_clean") return "clean";
  return "";
}

export function isValidTrackUri(uri) {
  return typeof uri === "string" && TRACK_URI_RE.test(uri.trim());
}

export function normalizeIsrc(raw) {
  const normalized = String(raw || "").replace(/[-\s]/g, "").toUpperCase();
  return ISRC_RE.test(normalized) ? normalized : "";
}

export function formatIsrc(raw) {
  const cleanIsrc = normalizeIsrc(raw);
  if (!cleanIsrc) return "";
  return `${cleanIsrc.slice(0, 2)}-${cleanIsrc.slice(2, 5)}-${cleanIsrc.slice(5, 7)}-${cleanIsrc.slice(7)}`;
}

export function sanitizeExternalOverrideUrl(raw) {
  const trimmed = String(raw || "").trim();
  if (!trimmed || trimmed.length > 1024 || /[\u0000-\u001f\u007f]/.test(trimmed)) {
    return "";
  }
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:" || parsed.username || parsed.password) {
      return "";
    }
    return parsed.toString();
  } catch {
    return "";
  }
}

function extractVersionClauses(track) {
  const clauses = [];
  if (typeof track?.versionTitle === "string" && track.versionTitle.trim()) {
    clauses.push(track.versionTitle.trim());
  }
  const rawTitle = String(track?.title || track?.name || "");
  for (const match of rawTitle.matchAll(/\(([^)]+)\)|\[([^\]]+)\]/g)) {
    const inner = (match[1] || match[2] || "").trim();
    if (inner) clauses.push(inner);
  }
  const dashMatch = /\s[-\u2013\u2014]\s(.+)$/.exec(rawTitle);
  if (dashMatch?.[1]?.trim()) {
    clauses.push(dashMatch[1].trim());
  }
  const albumTitle =
    typeof track?.album === "string"
      ? track.album
      : String(track?.album?.title || track?.album?.name || "");
  for (const match of albumTitle.matchAll(/\(([^)]+)\)|\[([^\]]+)\]/g)) {
    const inner = (match[1] || match[2] || "").trim();
    if (inner) clauses.push(inner);
  }
  return clauses.join(" · ");
}

const LIVE_CLAUSE_RE = /(?:^|\b)(?:live(?:\s+(?:at|in|from|on|session|version|recording))?|in\s+concert|unplugged)(?:\b|$)/i;
const REMASTER_CLAUSE_RE = /\bremaster(?:ed)?\b/i;
const REMASTER_YEAR_RE = /(?:((?:19|20)\d{2})\s+remaster(?:ed)?|remaster(?:ed)?(?:\s+(?:in|version|edition))?\s+((?:19|20)\d{2}))/i;
const REMIX_CLAUSE_RE = /\b(remix|rework|vip\s*mix|club\s*mix|club\s*edit|dub\s*mix|extended\s*mix|dance\s*mix|bootleg|mashup)\b/i;
const ACOUSTIC_CLAUSE_RE = /\b(acoustic|unplugged|stripped)\b/i;
const RADIO_EDIT_CLAUSE_RE = /\b(radio\s*edit|single\s*version|single\s*edit)\b/i;
const INSTRUMENTAL_CLAUSE_RE = /\b(instrumental|karaoke|off\s*vocal|minus\s*one)\b/i;
const ACAPELLA_CLAUSE_RE = /\b(a\s*cappella|acapella)\b/i;
const DEMO_CLAUSE_RE = /\b(demo|rough\s*mix|early\s*version)\b/i;
const SPED_UP_CLAUSE_RE = /\b(sped\s*up|speed\s*up|nightcore)\b/i;
const SLOWED_CLAUSE_RE = /\b(slowed(?:\s*\+\s*reverb)?|slowed\s+down)\b/i;
const DELUXE_CLAUSE_RE = /\b(deluxe|expanded|anniversary|collector'?s|bonus\s*track)\b/i;
const EXPLICIT_TAG_RE = /\bexplicit\b/i;
const CLEAN_TAG_RE = /\b(clean(?:\s+version|\s+edit)?|edited)\b/i;

function extractReleaseYear(releaseDate) {
  const match = /^((?:19|20)\d{2})/.exec(String(releaseDate || "").trim());
  return match ? Number(match[1]) : null;
}

export function classifyRecordingVariant(track) {
  const uri = isValidTrackUri(track?.uri) ? track.uri.trim() : "";
  const canonicalUri = isValidTrackUri(track?.canonicalUri) ? track.canonicalUri.trim() : "";
  const relinked = Boolean(canonicalUri && uri && canonicalUri !== uri);
  const isrc = relinked ? "" : normalizeIsrc(track?.isrc || track?.external_ids?.isrc);
  const versionTitle = typeof track?.versionTitle === "string" ? track.versionTitle.trim() : "";
  const rawTitle = String(track?.title || track?.name || "").trim();
  const baseTitle = stripVersionSuffixes(rawTitle);
  const clauseText = extractVersionClauses(track);

  const tags = [];
  let remasterYear = null;

  if (LIVE_CLAUSE_RE.test(clauseText)) tags.push("live");
  if (REMIX_CLAUSE_RE.test(clauseText)) tags.push("remix");
  if (ACOUSTIC_CLAUSE_RE.test(clauseText)) tags.push("acoustic");
  if (INSTRUMENTAL_CLAUSE_RE.test(clauseText)) tags.push("instrumental");
  if (ACAPELLA_CLAUSE_RE.test(clauseText)) tags.push("acapella");
  if (DEMO_CLAUSE_RE.test(clauseText)) tags.push("demo");
  if (SPED_UP_CLAUSE_RE.test(clauseText)) tags.push("sped_up");
  if (SLOWED_CLAUSE_RE.test(clauseText)) tags.push("slowed");
  if (RADIO_EDIT_CLAUSE_RE.test(clauseText)) tags.push("radio_edit");
  if (REMASTER_CLAUSE_RE.test(clauseText)) {
    tags.push("remastered");
    const yearMatch = REMASTER_YEAR_RE.exec(clauseText);
    const yr = yearMatch?.[1] || yearMatch?.[2] || "";
    if (yr) remasterYear = Number(yr);
  }
  if (DELUXE_CLAUSE_RE.test(clauseText)) tags.push("alternate_release");

  let primaryKind = "original";
  for (const kind of [
    "live",
    "remix",
    "acoustic",
    "instrumental",
    "acapella",
    "demo",
    "sped_up",
    "slowed",
    "radio_edit",
    "remastered",
  ]) {
    if (tags.includes(kind)) {
      primaryKind = kind;
      break;
    }
  }

  let explicitStatus = "unknown";
  let explicitVerified = false;
  if (typeof track?.explicit === "boolean") {
    explicitVerified = true;
    explicitStatus = track.explicit ? "explicit" : "clean";
  } else if (EXPLICIT_TAG_RE.test(clauseText)) {
    explicitStatus = "tagged_explicit";
  } else if (CLEAN_TAG_RE.test(clauseText) || RADIO_EDIT_CLAUSE_RE.test(clauseText)) {
    explicitStatus = "tagged_clean";
  }

  const releaseYear = extractReleaseYear(track?.releaseDate);
  const releaseType = typeof track?.releaseType === "string" ? track.releaseType.trim().toLowerCase() : "";
  const durationMs =
    Number.isFinite(Number(track?.durationMs)) && Number(track.durationMs) > 0
      ? Number(track.durationMs)
      : null;

  const badges = [];
  if (relinked) badges.push("Relinked by Spotify");
  if (primaryKind === "remastered") {
    badges.push(remasterYear ? `${remasterYear} Remaster` : "Remastered");
  } else if (primaryKind === "live") {
    badges.push("Live");
  } else if (primaryKind === "remix") {
    badges.push("Remix");
  } else if (primaryKind === "acoustic") {
    badges.push("Acoustic");
  } else if (primaryKind === "radio_edit") {
    badges.push("Radio / Single Edit");
  } else if (primaryKind === "instrumental") {
    badges.push("Instrumental");
  } else if (primaryKind === "acapella") {
    badges.push("Acapella");
  } else if (primaryKind === "demo") {
    badges.push("Demo");
  } else if (primaryKind === "sped_up") {
    badges.push("Sped Up");
  } else if (primaryKind === "slowed") {
    badges.push("Slowed");
  } else {
    badges.push("Original / Studio");
  }
  if (tags.includes("alternate_release") && primaryKind === "original") {
    badges.push("Deluxe / Special Edition");
  }
  if (explicitStatus === "explicit") badges.push("Explicit");
  else if (explicitStatus === "clean") badges.push("Clean");
  else if (explicitStatus === "tagged_explicit") badges.push("Tagged Explicit");
  else if (explicitStatus === "tagged_clean") badges.push("Tagged Clean");
  else badges.push("Explicit status unknown");

  return {
    uri,
    canonicalUri,
    relinked,
    isrc,
    formattedIsrc: formatIsrc(isrc),
    title: rawTitle,
    baseTitle,
    versionTitle,
    primaryKind,
    tags,
    remasterYear,
    explicitStatus,
    explicitVerified,
    releaseYear,
    releaseType,
    durationMs,
    badges,
  };
}

function normalizedArtistSet(track) {
  return new Set(extractTrackArtists(track).map(clean).filter(Boolean));
}

function hasArtistOverlap(source, candidate) {
  const a = normalizedArtistSet(source);
  const b = normalizedArtistSet(candidate);
  if (!a.size || !b.size) return null;
  for (const name of a) {
    if (b.has(name)) return true;
  }
  return false;
}

function formatSecDiff(ms) {
  return `${Math.round(Math.abs(ms) / 100) / 10}s`;
}

export function evaluateRecordingMatch(source, candidate) {
  const srcVariant = classifyRecordingVariant(source);
  const candVariant = classifyRecordingVariant(candidate);
  const srcUri = srcVariant.uri;
  const candUri = candVariant.uri;
  const warnings = [];

  if (srcUri && candUri && srcUri === candUri) {
    return {
      outcome: "safe_match",
      matchReason: "exact_uri",
      isrcRelation: srcVariant.isrc ? "matching" : "missing",
      warnings,
      durationDiffMs: 0,
      sourceVariant: srcVariant,
      candidateVariant: candVariant,
    };
  }

  const artistOverlap = hasArtistOverlap(source, candidate);
  const srcBase = clean(srcVariant.baseTitle || source?.title || "");
  const candBase = clean(candVariant.baseTitle || candidate?.title || "");
  const titleArtistMatch = Boolean(
    normalizeTitleArtistKey(source) &&
      normalizeTitleArtistKey(candidate) &&
      normalizeTitleArtistKey(source) === normalizeTitleArtistKey(candidate),
  );
  const sameBaseTitle = Boolean(srcBase && candBase && srcBase === candBase);

  const durationDiffMs =
    srcVariant.durationMs != null && candVariant.durationMs != null
      ? Math.abs(srcVariant.durationMs - candVariant.durationMs)
      : null;

  const isRelink = Boolean(
    (srcVariant.canonicalUri && candUri && srcVariant.canonicalUri === candUri) ||
      (candVariant.canonicalUri && srcUri && candVariant.canonicalUri === srcUri),
  );
  const isNativeAlt = Array.isArray(source?.alternatives) && candUri
    ? source.alternatives.includes(candUri)
    : false;

  const hasVariantMismatch =
    srcVariant.primaryKind !== candVariant.primaryKind ||
    (srcVariant.remasterYear != null &&
      candVariant.remasterYear != null &&
      srcVariant.remasterYear !== candVariant.remasterYear);

  const srcExplicitSide = explicitSide(srcVariant.explicitStatus);
  const candExplicitSide = explicitSide(candVariant.explicitStatus);
  const hasExplicitConflict = Boolean(
    srcExplicitSide && candExplicitSide && srcExplicitSide !== candExplicitSide,
  );

  if (srcVariant.isrc && candVariant.isrc) {
    if (srcVariant.isrc !== candVariant.isrc) {
      if ((sameBaseTitle || titleArtistMatch || isRelink || isNativeAlt) && artistOverlap !== false) {
        warnings.push(
          `Different ISRC (${formatIsrc(candVariant.isrc)} vs ${formatIsrc(srcVariant.isrc)}) — distinct recording`,
        );
        if (hasVariantMismatch) {
          warnings.push(`Variant differs (${candVariant.badges[0]} vs ${srcVariant.badges[0]})`);
        }
        if (hasExplicitConflict) {
          warnings.push(`Explicitness differs (${candVariant.explicitStatus} vs ${srcVariant.explicitStatus})`);
        }
        if (durationDiffMs != null && durationDiffMs > DURATION_TOLERANCE_MS) {
          warnings.push(`Duration differs by ${formatSecDiff(durationDiffMs)}`);
        }
        return {
          outcome: "choices_shown",
          matchReason: "conflicting_isrc_variant",
          isrcRelation: "conflicting",
          warnings,
          durationDiffMs,
          sourceVariant: srcVariant,
          candidateVariant: candVariant,
        };
      }
      return {
        outcome: "no_match",
        matchReason: "conflicting_isrc_unrelated",
        isrcRelation: "conflicting",
        warnings: ["Different ISRC and artist/title"],
        durationDiffMs,
        sourceVariant: srcVariant,
        candidateVariant: candVariant,
      };
    }

    // Matching valid ISRC on both sides: still check artist, duration, explicitness, and variant tags.
    if (artistOverlap === false) {
      warnings.push("Artist names differ despite matching ISRC");
    } else if (artistOverlap === null) {
      warnings.push("Artist attribution missing on candidate");
    }
    if (!sameBaseTitle && !titleArtistMatch) {
      warnings.push("Title differs despite matching ISRC");
    }
    if (hasVariantMismatch) {
      warnings.push(`Variant label differs (${candVariant.badges[0]} vs ${srcVariant.badges[0]})`);
    }
    if (hasExplicitConflict) {
      warnings.push(`Explicitness differs (${candVariant.explicitStatus} vs ${srcVariant.explicitStatus})`);
    }
    if (durationDiffMs != null && durationDiffMs > DURATION_TOLERANCE_MS) {
      warnings.push(`Duration differs by ${formatSecDiff(durationDiffMs)}`);
    }

    if (warnings.length > 0) {
      return {
        outcome: "choices_shown",
        matchReason: "isrc_with_warnings",
        isrcRelation: "matching",
        warnings,
        durationDiffMs,
        sourceVariant: srcVariant,
        candidateVariant: candVariant,
      };
    }

    const srcAlbum = clean(source?.album || "");
    const candAlbum = clean(candidate?.album || "");
    const isAltRelease = Boolean(
      (srcAlbum && candAlbum && srcAlbum !== candAlbum) ||
        (candUri && srcUri && candUri !== srcUri),
    );
    return {
      outcome: "safe_match",
      matchReason: isAltRelease ? "isrc_alternate_release" : "isrc_exact",
      isrcRelation: "matching",
      warnings,
      durationDiffMs,
      sourceVariant: srcVariant,
      candidateVariant: candVariant,
    };
  }

  // Missing ISRC on one or both sides: never guess a safe automatic match from title+artist alone.
  if (artistOverlap === false) {
    return {
      outcome: "no_match",
      matchReason: "artist_mismatch",
      isrcRelation: "missing",
      warnings: ["Artist does not match"],
      durationDiffMs,
      sourceVariant: srcVariant,
      candidateVariant: candVariant,
    };
  }

  if (isRelink || isNativeAlt || (sameBaseTitle && artistOverlap === true) || titleArtistMatch) {
    if (!srcVariant.isrc && !candVariant.isrc) {
      warnings.push("ISRC unavailable on both tracks — confirm manually");
    } else if (!srcVariant.isrc) {
      warnings.push("Source ISRC unavailable — confirm manually");
    } else {
      warnings.push("Candidate ISRC unavailable — confirm manually");
    }
    if (isRelink) warnings.push("Spotify relinked track");
    else if (isNativeAlt) warnings.push("Spotify listed alternate track");
    if (hasVariantMismatch) {
      warnings.push(`Variant differs (${candVariant.badges[0]} vs ${srcVariant.badges[0]})`);
    }
    if (hasExplicitConflict) {
      warnings.push(`Explicitness differs (${candVariant.explicitStatus} vs ${srcVariant.explicitStatus})`);
    }
    if (durationDiffMs != null && durationDiffMs > DURATION_TOLERANCE_MS) {
      warnings.push(`Duration differs by ${formatSecDiff(durationDiffMs)}`);
    }
    return {
      outcome: "choices_shown",
      matchReason: isRelink
        ? "spotify_relink"
        : isNativeAlt
          ? "spotify_alternative"
          : "missing_isrc_ambiguous",
      isrcRelation: "missing",
      warnings,
      durationDiffMs,
      sourceVariant: srcVariant,
      candidateVariant: candVariant,
    };
  }

  return {
    outcome: "no_match",
    matchReason: "title_or_artist_mismatch",
    isrcRelation: "missing",
    warnings: ["Does not match recording title or artist"],
    durationDiffMs,
    sourceVariant: srcVariant,
    candidateVariant: candVariant,
  };
}

export function evaluateRecordingMatchSet(source, candidates = []) {
  const evaluated = (Array.isArray(candidates) ? candidates : []).map((candidate) => ({
    candidate,
    evaluation: evaluateRecordingMatch(source, candidate),
  }));
  const actionable = evaluated.filter((item) => item.evaluation.outcome !== "no_match");
  if (!actionable.length) {
    return {
      setOutcome: "no_match",
      reason: "no_matching_candidates",
      choices: [],
      filteredCount: evaluated.length,
    };
  }
  const hasAmbiguous = actionable.some((item) => item.evaluation.outcome === "choices_shown");
  const safeMatches = actionable.filter((item) => item.evaluation.outcome === "safe_match");
  if (!hasAmbiguous && safeMatches.length === 1) {
    return {
      setOutcome: "safe_match",
      reason: safeMatches[0].evaluation.matchReason,
      choices: actionable,
      filteredCount: evaluated.length - actionable.length,
    };
  }
  return {
    setOutcome: "choices_shown",
    reason:
      !hasAmbiguous && safeMatches.length > 1
        ? "multiple_compatible_releases"
        : "ambiguous_candidates",
    choices: actionable,
    filteredCount: evaluated.length - actionable.length,
  };
}

function variantSortRank(entry) {
  if (entry.matchReason === "spotify_relink" || entry.matchReason === "isrc_exact") return 0;
  if (entry.matchReason === "isrc_alternate_release") return 1;
  if (entry.matchReason === "spotify_alternative") return 2;
  const kind = entry.variant?.primaryKind || "original";
  const order = {
    original: 3,
    remastered: 4,
    radio_edit: 5,
    acoustic: 6,
    live: 7,
    demo: 8,
    remix: 9,
    instrumental: 10,
    acapella: 11,
    sped_up: 12,
    slowed: 13,
  };
  return order[kind] ?? 20;
}

export async function discoverRecordingVariants(client, sourceTrack, options = {}) {
  const { job = {}, progress = null, searchLimit = 12 } = options;
  if (!isValidTrackUri(sourceTrack?.uri)) {
    throw new Error("A valid Spotify track URI is required for variant discovery.");
  }
  const requestedUri = sourceTrack.uri.trim();
  if (job?.cancelled) {
    return {
      source: sourceTrack,
      sourceVariant: classifyRecordingVariant(sourceTrack),
      isrc: normalizeIsrc(sourceTrack?.isrc),
      relinkedUri: "",
      variants: [],
      filteredUnrelatedCount: 0,
      partialFailures: [],
      cancelled: true,
    };
  }

  progress?.("Reading recording identity and ISRC…");
  let source = sourceTrack;
  if (typeof client?.recordingIdentity === "function") {
    try {
      source = await client.recordingIdentity(requestedUri, job);
    } catch (error) {
      if (job?.cancelled) {
        return {
          source: sourceTrack,
          sourceVariant: classifyRecordingVariant(sourceTrack),
          isrc: normalizeIsrc(sourceTrack?.isrc),
          relinkedUri: "",
          variants: [],
          filteredUnrelatedCount: 0,
          partialFailures: [],
          cancelled: true,
        };
      }
      if (Number(error?.status) === 429 || /429/.test(String(error?.message || ""))) {
        throw error;
      }
    }
  }
  source = { ...source, uri: requestedUri };
  const sourceVariant = classifyRecordingVariant(source);

  const candidateUris = [];
  const seenUris = new Set([requestedUri]);
  const addCandidateUri = (uri) => {
    if (isValidTrackUri(uri) && !seenUris.has(uri.trim())) {
      seenUris.add(uri.trim());
      candidateUris.push(uri.trim());
    }
  };

  if (sourceVariant.canonicalUri && sourceVariant.canonicalUri !== requestedUri) {
    addCandidateUri(sourceVariant.canonicalUri);
  }
  for (const altUri of Array.isArray(source.alternatives) ? source.alternatives : []) {
    addCandidateUri(altUri);
  }

  const partialFailures = [];
  let rateLimited = false;
  const query = buildStudioSearchQuery(source);
  if (!rateLimited && !job?.cancelled && query && typeof client?.api?.Search?.search === "function") {
    try {
      progress?.(`Searching recording variants for "${query}"…`);
      const res = await client.api.Search.search(query, { limit: searchLimit });
      for (const item of Array.isArray(res?.items) ? res.items : []) {
        addCandidateUri(item?.uri);
      }
    } catch (error) {
      if (isRateLimitError(error)) {
        rateLimited = true;
        partialFailures.push("Stopped remaining lookups after Spotify HTTP 429 rate limit.");
      } else {
        partialFailures.push("Spotify catalog search failed; native relink/alternates only.");
      }
    }
  }

  if (job?.cancelled) {
    return {
      source,
      sourceVariant,
      isrc: sourceVariant.isrc,
      relinkedUri: sourceVariant.relinked ? sourceVariant.canonicalUri : "",
      variants: [],
      filteredUnrelatedCount: 0,
      partialFailures,
      cancelled: true,
    };
  }

  const boundedUris = candidateUris.slice(0, 16);
  const hydratedMap = new Map();
  if (!rateLimited && boundedUris.length && typeof client?.probeExtendedMetadata === "function") {
    try {
      progress?.(`Inspecting metadata for ${boundedUris.length} candidate recordings…`);
      const batch = await client.probeExtendedMetadata(boundedUris, job);
      for (const entry of Array.isArray(batch?.entries) ? batch.entries : []) {
        if (entry?.uri && !entry.malformed && entry.statusCode === 200 && entry.metadata) {
          hydratedMap.set(entry.uri, { ...entry.metadata, uri: entry.uri });
        }
      }
      const fatalStatus = Number(batch?.fatalStatus);
      if (fatalStatus === 429) {
        rateLimited = true;
        partialFailures.push("Stopped remaining lookups after Spotify HTTP 429 rate limit.");
      } else if ([401, 403].includes(fatalStatus)) {
        partialFailures.push(`Spotify metadata returned HTTP ${fatalStatus}; results may be partial.`);
      }
    } catch (error) {
      if (job?.cancelled) {
        return {
          source,
          sourceVariant,
          isrc: sourceVariant.isrc,
          relinkedUri: sourceVariant.relinked ? sourceVariant.canonicalUri : "",
          variants: [],
          filteredUnrelatedCount: 0,
          partialFailures,
          cancelled: true,
        };
      }
      if (isRateLimitError(error)) {
        rateLimited = true;
        partialFailures.push("Stopped remaining lookups after Spotify HTTP 429 rate limit.");
      } else {
        partialFailures.push("Batch metadata inspection unavailable; falling back to per-track reads.");
      }
    }
  }

  const remainingUris = boundedUris.filter((u) => !hydratedMap.has(u));
  let nextIdx = 0;
  const worker = async () => {
    while (!job?.cancelled && !rateLimited) {
      const i = nextIdx++;
      if (i >= remainingUris.length) return;
      const candUri = remainingUris[i];
      try {
        if (typeof client?.recordingIdentity === "function") {
          const item = await client.recordingIdentity(candUri, job);
          if (item) hydratedMap.set(candUri, { ...item, uri: candUri });
        } else if (typeof client?.track === "function") {
          const item = await client.track(candUri, job);
          if (item) hydratedMap.set(candUri, { ...item, uri: candUri });
        }
      } catch (error) {
        if (job?.cancelled) return;
        if (isRateLimitError(error)) {
          rateLimited = true;
          partialFailures.push("Stopped remaining lookups after Spotify HTTP 429 rate limit.");
          return;
        }
        partialFailures.push(`Skipped ${candUri} (metadata unavailable).`);
      }
    }
  };
  if (!rateLimited && !job?.cancelled && remainingUris.length) {
    await Promise.all(
      Array.from({ length: Math.min(2, remainingUris.length) }, worker),
    );
  }

  const variants = [];
  let filteredUnrelatedCount = 0;
  for (const candUri of boundedUris) {
    const candidate = hydratedMap.get(candUri);
    if (!candidate) continue;
    const evaluation = evaluateRecordingMatch(source, candidate);
    if (evaluation.outcome === "no_match") {
      filteredUnrelatedCount++;
      continue;
    }
    variants.push({
      track: candidate,
      uri: candUri,
      variant: evaluation.candidateVariant,
      outcome: evaluation.outcome,
      matchReason: evaluation.matchReason,
      isrcRelation: evaluation.isrcRelation,
      warnings: evaluation.warnings,
      durationDiffMs: evaluation.durationDiffMs,
    });
  }

  variants.sort(
    (a, b) =>
      variantSortRank(a) - variantSortRank(b) ||
      String(a.track.title || "").localeCompare(String(b.track.title || "")),
  );

  return {
    source,
    sourceVariant,
    isrc: sourceVariant.isrc,
    relinkedUri: sourceVariant.relinked ? sourceVariant.canonicalUri : "",
    variants,
    filteredUnrelatedCount,
    partialFailures,
    cancelled: Boolean(job?.cancelled),
  };
}

export function buildIsrcReferenceLinks(sourceTrack) {
  const isrc = classifyRecordingVariant(sourceTrack).isrc;
  const query = buildStudioSearchQuery(sourceTrack);
  const links = [];
  if (isrc) {
    links.push({
      id: "musicbrainz-isrc",
      label: `MusicBrainz ISRC (${formatIsrc(isrc)})`,
      url: `https://musicbrainz.org/isrc/${isrc}`,
      verified: true,
    });
  }
  if (query) {
    links.push({
      id: "discogs-search",
      label: "Search Discogs (unverified)",
      url: `https://www.discogs.com/search/?q=${encodeURIComponent(isrc || query)}&type=all`,
      verified: false,
    });
  }
  return links;
}

export async function lookupMusicBrainzByIsrc(sourceTrack, musicbrainzClient, job = {}) {
  if (job?.cancelled) throw new Error("Operation cancelled.");
  const isrc = classifyRecordingVariant(sourceTrack).isrc;
  if (!isrc) {
    return {
      outcome: "no_match",
      reason: "isrc_missing",
      isrc: "",
      formattedIsrc: "",
      fromCache: false,
      choices: [],
    };
  }
  if (typeof musicbrainzClient?.recordingByIsrc !== "function") {
    throw new Error("MusicBrainz ISRC lookup is unavailable.");
  }
  const response = await musicbrainzClient.recordingByIsrc(isrc, job);
  if (job?.cancelled) throw new Error("Operation cancelled.");
  const recordings = Array.isArray(response?.recordings) ? response.recordings : [];
  if (!recordings.length) {
    return {
      outcome: "no_match",
      reason: response?.reason || "not_found",
      isrc,
      formattedIsrc: formatIsrc(isrc),
      fromCache: Boolean(response?.fromCache),
      choices: [],
    };
  }

  const candidates = recordings.map((rec) => ({
    ...rec,
    isrc,
  }));
  const matchSet = evaluateRecordingMatchSet({ ...sourceTrack, isrc }, candidates);
  return {
    outcome: matchSet.setOutcome === "no_match" ? "choices_shown" : matchSet.setOutcome,
    reason: matchSet.reason,
    isrc,
    formattedIsrc: formatIsrc(isrc),
    fromCache: Boolean(response?.fromCache),
    choices: (matchSet.choices.length ? matchSet.choices : candidates.map((candidate) => ({
      candidate,
      evaluation: evaluateRecordingMatch({ ...sourceTrack, isrc }, candidate),
    }))).map(({ candidate, evaluation }) => ({
      mbid: candidate.id,
      title: candidate.title,
      artist: candidate.artist || "",
      disambiguation: candidate.disambiguation || "",
      durationMs: candidate.durationMs,
      firstReleaseDate: candidate.firstReleaseDate || "",
      releaseCount: candidate.releaseCount || 0,
      url: candidate.url,
      outcome: evaluation.outcome,
      warnings: evaluation.warnings,
    })),
  };
}

function normalizeOverrideEntry(uri, raw) {
  if (!isValidTrackUri(uri) || !raw || typeof raw !== "object") return null;
  const platforms = {};
  if (raw.platforms && typeof raw.platforms === "object") {
    for (const [pid, item] of Object.entries(raw.platforms)) {
      if (!hasOwn(OVERRIDE_PLATFORM_LABELS, pid)) continue;
      const safeUrl = sanitizeExternalOverrideUrl(typeof item === "string" ? item : item?.url);
      if (!safeUrl) continue;
      platforms[pid] = {
        url: safeUrl,
        note: typeof item?.note === "string" ? item.note.trim().slice(0, 120) : "",
        updatedAt: Number.isFinite(Number(item?.updatedAt)) ? Number(item.updatedAt) : 0,
      };
    }
  }
  let musicbrainz = null;
  if (raw.musicbrainz && typeof raw.musicbrainz === "object" && MBID_RE.test(String(raw.musicbrainz.mbid || "").trim())) {
    const id = String(raw.musicbrainz.mbid).trim().toLowerCase();
    musicbrainz = {
      mbid: id,
      url: `https://musicbrainz.org/recording/${id}`,
      title: typeof raw.musicbrainz.title === "string" ? raw.musicbrainz.title.trim().slice(0, 120) : "",
      updatedAt: Number.isFinite(Number(raw.musicbrainz.updatedAt)) ? Number(raw.musicbrainz.updatedAt) : 0,
    };
  }
  let preferredVariant = null;
  if (raw.preferredVariant && typeof raw.preferredVariant === "object" && isValidTrackUri(raw.preferredVariant.uri)) {
    const vUri = raw.preferredVariant.uri.trim();
    if (vUri !== uri) {
      preferredVariant = {
        uri: vUri,
        label: typeof raw.preferredVariant.label === "string" ? raw.preferredVariant.label.trim().slice(0, 120) : vUri,
        updatedAt: Number.isFinite(Number(raw.preferredVariant.updatedAt)) ? Number(raw.preferredVariant.updatedAt) : 0,
      };
    }
  }
  if (!Object.keys(platforms).length && !musicbrainz && !preferredVariant) return null;
  return {
    uri,
    platforms,
    musicbrainz,
    preferredVariant,
    updatedAt: Number.isFinite(Number(raw.updatedAt)) ? Number(raw.updatedAt) : 0,
  };
}

export class RecordingOverrideStore {
  constructor(storage) {
    this.storage = storage;
  }

  readState() {
    try {
      const raw = this.storage?.get?.(OVERRIDES_KEY);
      if (!raw || typeof raw !== "object" || !raw.tracks || typeof raw.tracks !== "object") {
        return { version: 1, tracks: {} };
      }
      const tracks = {};
      for (const [uri, entry] of Object.entries(raw.tracks)) {
        const cleanEntry = normalizeOverrideEntry(uri, entry);
        if (cleanEntry) tracks[uri] = cleanEntry;
      }
      return { version: 1, tracks };
    } catch {
      return { version: 1, tracks: {} };
    }
  }

  writeState(state) {
    const rawTracks = state?.tracks && typeof state.tracks === "object" ? state.tracks : {};
    const tracks = {};
    for (const [uri, entry] of Object.entries(rawTracks)) {
      const cleanEntry = normalizeOverrideEntry(uri, entry);
      if (cleanEntry) tracks[uri] = cleanEntry;
    }
    const keys = Object.keys(tracks);
    if (keys.length > MAX_OVERRIDE_TRACKS) {
      keys
        .sort((a, b) => (tracks[a]?.updatedAt || 0) - (tracks[b]?.updatedAt || 0))
        .slice(0, keys.length - MAX_OVERRIDE_TRACKS)
        .forEach((k) => delete tracks[k]);
    }
    const out = { version: 1, tracks };
    this.storage?.set?.(OVERRIDES_KEY, out);
    return out;
  }

  getForTrack(trackUri) {
    if (!isValidTrackUri(trackUri)) return null;
    const state = this.readState();
    return state.tracks[trackUri.trim()] || null;
  }

  setPlatformOverride(trackUri, platformId, rawUrl, note = "", nowMs = Date.now()) {
    if (!isValidTrackUri(trackUri)) throw new Error("A valid Spotify track URI is required.");
    if (!hasOwn(OVERRIDE_PLATFORM_LABELS, platformId)) throw new Error("Unsupported external service platform.");
    const safeUrl = sanitizeExternalOverrideUrl(rawUrl);
    if (!safeUrl) throw new Error("Enter a valid https:// link for the override.");
    const uri = trackUri.trim();
    const state = this.readState();
    const current = state.tracks[uri] || { uri, platforms: {}, musicbrainz: null, preferredVariant: null, updatedAt: nowMs };
    state.tracks[uri] = {
      ...current,
      platforms: {
        ...current.platforms,
        [platformId]: { url: safeUrl, note: String(note || "").trim().slice(0, 120), updatedAt: nowMs },
      },
      updatedAt: nowMs,
    };
    return this.writeState(state).tracks[uri];
  }

  clearPlatformOverride(trackUri, platformId, nowMs = Date.now()) {
    if (!isValidTrackUri(trackUri) || !hasOwn(OVERRIDE_PLATFORM_LABELS, platformId)) return null;
    const uri = trackUri.trim();
    const state = this.readState();
    const current = state.tracks[uri];
    if (!current) return null;
    const nextPlatforms = { ...current.platforms };
    delete nextPlatforms[platformId];
    state.tracks[uri] = { ...current, platforms: nextPlatforms, updatedAt: nowMs };
    return this.writeState(state).tracks[uri] || null;
  }

  setMusicBrainzOverride(trackUri, mbid, title = "", nowMs = Date.now()) {
    if (!isValidTrackUri(trackUri)) throw new Error("A valid Spotify track URI is required.");
    const cleanId = String(mbid || "").trim().toLowerCase();
    if (!MBID_RE.test(cleanId)) throw new Error("Enter a valid MusicBrainz recording UUID.");
    const uri = trackUri.trim();
    const state = this.readState();
    const current = state.tracks[uri] || { uri, platforms: {}, musicbrainz: null, preferredVariant: null, updatedAt: nowMs };
    state.tracks[uri] = {
      ...current,
      musicbrainz: {
        mbid: cleanId,
        url: `https://musicbrainz.org/recording/${cleanId}`,
        title: String(title || "").trim().slice(0, 120),
        updatedAt: nowMs,
      },
      updatedAt: nowMs,
    };
    return this.writeState(state).tracks[uri];
  }

  clearMusicBrainzOverride(trackUri, nowMs = Date.now()) {
    if (!isValidTrackUri(trackUri)) return null;
    const uri = trackUri.trim();
    const state = this.readState();
    const current = state.tracks[uri];
    if (!current) return null;
    state.tracks[uri] = { ...current, musicbrainz: null, updatedAt: nowMs };
    return this.writeState(state).tracks[uri] || null;
  }

  setPreferredVariant(trackUri, variantUri, label = "", nowMs = Date.now()) {
    if (!isValidTrackUri(trackUri) || !isValidTrackUri(variantUri)) {
      throw new Error("Both source and variant must be valid Spotify track URIs.");
    }
    const src = trackUri.trim();
    const target = variantUri.trim();
    if (src === target) throw new Error("Preferred variant must differ from the source recording.");
    const state = this.readState();
    const current = state.tracks[src] || { uri: src, platforms: {}, musicbrainz: null, preferredVariant: null, updatedAt: nowMs };
    state.tracks[src] = {
      ...current,
      preferredVariant: { uri: target, label: String(label || target).trim().slice(0, 120), updatedAt: nowMs },
      updatedAt: nowMs,
    };
    return this.writeState(state).tracks[src];
  }

  clearPreferredVariant(trackUri, nowMs = Date.now()) {
    if (!isValidTrackUri(trackUri)) return null;
    const uri = trackUri.trim();
    const state = this.readState();
    const current = state.tracks[uri];
    if (!current) return null;
    state.tracks[uri] = { ...current, preferredVariant: null, updatedAt: nowMs };
    return this.writeState(state).tracks[uri] || null;
  }

  clearTrack(trackUri) {
    if (!isValidTrackUri(trackUri)) return;
    const state = this.readState();
    delete state.tracks[trackUri.trim()];
    this.writeState(state);
  }
}

export function resolveEffectiveExternalLinks(trackUri, autoLinks, overrideStore) {
  const entry = isValidTrackUri(trackUri) ? overrideStore?.getForTrack?.(trackUri) : null;
  const overrides = entry?.platforms || {};
  const attributedLinks = autoLinks?.trackUri === trackUri && isValidTrackUri(trackUri) ? autoLinks : null;
  const autoPlatforms = Array.isArray(attributedLinks?.platforms)
    ? attributedLinks.platforms.filter((item) => item && hasOwn(OVERRIDE_PLATFORM_LABELS, item.id)
        && sanitizeExternalOverrideUrl(item.url))
        .map((item) => ({ ...item, url: sanitizeExternalOverrideUrl(item.url) }))
    : [];
  const seen = new Set();
  const platforms = [];

  for (const autoItem of autoPlatforms) {
    seen.add(autoItem.id);
    const manual = hasOwn(overrides, autoItem.id) ? overrides[autoItem.id] : null;
    if (manual) {
      platforms.push({
        ...autoItem,
        url: manual.url,
        autoUrl: autoItem.url,
        note: manual.note || "",
        source: "manual_override",
      });
    } else {
      platforms.push({
        ...autoItem,
        source: "automatic",
      });
    }
  }

  for (const [id, label] of OVERRIDE_PLATFORMS) {
    if (id === "songlink" || seen.has(id) || !hasOwn(overrides, id)) continue;
    platforms.push({
      id,
      label,
      url: overrides[id].url,
      autoUrl: "",
      note: overrides[id].note || "",
      source: "manual_override",
      matchStatus: "manual_override",
      warnings: [],
    });
  }

  const songlinkManual = hasOwn(overrides, "songlink") ? overrides.songlink : null;
  const autoPageUrl = sanitizeExternalOverrideUrl(attributedLinks?.pageUrl);
  return {
    pageUrl: songlinkManual ? songlinkManual.url : autoPageUrl,
    autoPageUrl,
    pageSource: songlinkManual ? "manual_override" : (autoPageUrl ? "automatic" : "none"),
    platforms,
    musicbrainzOverride: entry?.musicbrainz || null,
    preferredVariant: entry?.preferredVariant || null,
    hasOverrides: Boolean(entry),
  };
}
