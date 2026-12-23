// Exercise the retained, prepared extension itself. Run after tools/prepare_api2.py.
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";
import { setImmediate as tick } from "node:timers/promises";

const bundle = readFileSync(new URL("../app/api2-assets/api2-extensions/beautiful-lyrics/index.js", import.meta.url), "utf8")
  .replaceAll("\r\n", "\n");
function section(start, end) {
  const i = bundle.indexOf("\n" + start);
  const j = bundle.indexOf("\n" + end, i + start.length);
  assert.ok(i >= 0 && j > i, start);
  return bundle.slice(i, j);
}

test("lyrics clock and inverse tap adjustment leave playback controls untouched", () => {
  const view = section("var LyricsView = ({", "var StaticLyrics =");
  const seek = section("  const seekToLine =", "  const tap =");
  assert.match(seek, /onSeekInteraction, trackOffsetMs\]\);/);
  assert.match(bundle, /lyrics_view_default, \{ lyrics: translated.lyrics, trackOffsetMs: timingOffset\?\.uri === track\?\.uri/);
  for (const offset of [-650, 0, 100]) {
    const env = {
      import_Animated5: { usePlaybackClock: options => options },
      import_jsx_runtime8: { jsx: (_, props) => props }, SyncedLyricsView: {},
      import_react15: { useCallback: f => f }, dragging: {}, momentum: {}, seekRequest: { value: { version: 0 } },
      import_spotifyplus4: { SpotifyPlus: { Player: { seek: ms => { env.target = ms; } } } },
      onSeekInteraction() {}, trackOffsetMs: offset
    };
    const props = runInNewContext(view + "\nLyricsView({lyrics:{Type:'Line'},trackOffsetMs})", env);
    assert.equal(props.playbackMs.unit, "ms");
    assert.equal(props.playbackMs.offset, offset);
    assert.equal(props.trackOffsetMs, offset);
    runInNewContext(seek + "\nseekToLine(0,1000)", env);
    assert.equal(env.target + offset, 1000);
  }
  assert.match(bundle, /import_Animated9\.usePlaybackClock\)\(\{\s*unit: "ms"\s*\}\)/);
});

test("repeated lines use half-open intervals with independent embedded and user offsets", () => {
  const code = section("var applyLyricOffset =", "function createLyricsTransformer") +
    section("function getTimeline(", "var ScrollingLyrics =") +
    section("function findActiveLine(", "var _spotifyPlusClosure3 =");
  const raw = { Type: "Line", StartTime: 1, EndTime: 3, LyricOffset: 0.25,
    Content: [1, 2].map(start => ({ Type: "Vocal", StartTime: start, EndTime: start + 1, Text: "Fixture" })) };
  const at = runInNewContext(code + "\napplyLyricOffset(raw); applyLyricOffset(raw); " +
    "const ranges = getTimeline(raw.Content); ms => findActiveLine(ranges, ms - 650)", { raw });
  assert.deepEqual([1899, 1900, 1901, 2899, 2900, 2901, 3900].map(at), [-1, 0, 0, 0, 1, 1, -1]);
});

function mount() {
  const effects = [];
  const events = new Map();
  const track = { id: "a".repeat(22), uri: "spotify:track:" + "a".repeat(22) };
  const state = { track, revisions: 0, cancelled: [] };
  const api = {
    Player: { getCurrentTrack: () => state.track }, Library: { isLiked: () => false },
    Platform: { Storage: { get: () => undefined } },
    Events: { on: (k, v) => events.set(k, v), off: k => events.delete(k) },
    lookupWordTiming: (_, ai, source, key, retry, target) => new Promise(resolve => { Object.assign(state, { resolve, key, target }); }),
    cancelWordTiming: async key => { state.cancelled.push(key); }
  };
  const env = {
    import_react29: { useEffect: f => effects.push(f) }, import_spotifyplus11: { SpotifyPlus: api },
    target: "fr", displaySettings: {}, songRevision: 0, lineOnlyLyrics: false, expectedTrackUri: {}, pendingTiming: {},
    retryTiming: {}, offsetRevision: { current: 0 }, createAbortController: () => new AbortController(),
    waitForCurrentTrack: async get => get(), setLoading() {}, setTrack() {}, updateLiked() {}, setProviderStatus() {},
    getDisplaySettings: () => ({}), transformLyrics: raw => raw,
    setError: e => { state.error = e; }, setSongRevision: () => { state.revisions++; },
    setTimingOffset: value => { state.offset = value.ms; state.timing = value; }, setProviderLyrics: value => { state.version = value; }
  };
  const code = section("  const disableAi = displaySettings.disableAi;", "    if (providerLyrics?.sourceTiming");
  runInNewContext(code.slice(0, code.lastIndexOf("(0, import_react29.useEffect)")), env);
  assert.equal(effects.length, 2);
  const dispose = effects.map(f => f());
  return { state, events, close: () => dispose.forEach(f => f()) };
}

test("file lyrics retain tagged translations without sending missing lines or entering alignment", async () => {
  const translation = section("async function addTranslations(", "async function addPronunciation(");
  const rows = [
    { text: "Alpha", metadata: { Text: "Alpha", TranslatedText: "First", TranslationLanguage: "fr" } },
    { text: "Beta", metadata: { Text: "Beta", TranslatedText: "Other", TranslationLanguage: "de" } },
    { text: "Gamma", metadata: { Text: "Gamma" } }
  ];
  const calls = [];
  const add = runInNewContext(translation + "\naddTranslations", {
    cloneLyrics: structuredClone, leadRows: value => value, targetLanguage: x => x, sameLanguage: (a, b) => a === b,
    translateNative: async lines => { calls.push(...lines); return []; }, alignTranslation: () => []
  });
  const signal = new AbortController().signal;
  const result = await add(rows, "fr", signal, true);
  assert.equal(result[0].metadata.TranslatedText, "First");
  assert.equal(result[1].metadata.TranslatedText, undefined);
  assert.deepEqual(calls, []);
  await add(rows, "fr", signal, false);
  assert.deepEqual(calls, ["Beta", "Gamma"]);
  assert.match(bundle, /useTranslation\(lyrics, target, \(providerLyrics\?\.timingOwner === "imported" \|\| providerLyrics\?\.timingOwner === "external"\)\)/);
  assert.match(bundle, /addTranslations\(source, target, controller.signal, localOnly\)/);
  const generation = bundle.match(/if \(providerLyrics\?\.sourceTiming === "Line" .*setGenerationSource.*;/)[0];
  const sources = new Map([["stale", {}]]);
  runInNewContext(generation, { providerLyrics: { sourceTiming: "Line", timingOwner: "imported" }, sources });
  assert.equal(sources.size, 0);
  assert.ok(bundle.includes('generationLyrics && providerLyrics?.timingOwner !== "external" && !lineOnlyLyrics'));
  sources.set("stale", {});
  runInNewContext(generation, { providerLyrics: { sourceTiming: "Line", timingOwner: "external" }, sources });
  assert.equal(sources.size, 0);
});

test("language changes refresh only current imported or external lyrics", async () => {
  const { state, close } = mount();
  await tick();
  assert.equal(state.target, "fr");
  const refresh = section('    if ((providerLyrics?.timingOwner === "imported" || providerLyrics?.timingOwner === "external") && providerLyrics.translationTarget', '  }, [providerLyrics, target]);');
  let count = 0;
  const env = { target: "de", pendingTiming: {}, setSongRevision: () => count++,
    import_spotifyplus11: { SpotifyPlus: { Player: { getCurrentTrack: () => state.track } } } };
  for (const [timingOwner, translationTarget, trackId, expected] of [
      ["original", "fr", state.track.id, 0], ["imported", "fr", "old", 0],
      ["imported", "de", state.track.id, 0], ["imported", "fr", state.track.id, 1], ["external", "fr", state.track.id, 2]]) {
    runInNewContext(refresh, { ...env, providerLyrics: { timingOwner, translationTarget, trackId } });
    assert.equal(count, expected);
  }
  close();
});

test("live totals follow the timing owner even when the delayed lyrics credit a donor", async () => {
  const expression = bundle.match(/trackOffsetMs: (timingOffset\?\.uri === track\?\.uri [^,]+)/)[1];
  for (const [owner, expected] of [["original", -650], ["lrclib", -400], ["lyricsplus", 0], ["local", -650], ["imported", -300], ["external", 175]]) {
    const { state, events, close } = mount();
    await tick();
    const adjust = events.get("lyrics.offsetChanged");
    adjust({ uri: state.track.uri, offsetMs: -650,
      byOwner: { original: -650, lrclib: -400, lyricsplus: 0, local: 10001, imported: -300, external: 175 } });
    state.resolve({ offsetMs: 200, timingOwner: owner, lyrics: { Type: "Line", Source: "LRCLIB" } });
    await tick();
    const displayed = track => runInNewContext(expression, {
      timingOffset: state.timing, providerLyrics: state.version, track
    });
    assert.equal(state.version.timingOwner, owner);
    assert.equal(displayed(state.track), expected);
    assert.equal(displayed({ uri: "other" }), 0);
    adjust({ uri: state.track.uri, offsetMs: 50, byOwner: { [owner]: 0 } });
    assert.equal(displayed(state.track), 0);
    close();
  }
});

test("live offset wins over a delayed response and ignores other tracks", async () => {
  const { state, events, close } = mount();
  await tick();
  const adjust = events.get("lyrics.offsetChanged");
  adjust({ uri: state.track.uri, offsetMs: -650 });
  adjust({ uri: "other", offsetMs: 120 });
  adjust({ uri: state.track.uri, offsetMs: 10001 });
  state.resolve({ offsetMs: 0, lyrics: { Type: "Line", Source: "LRCLIB" } });
  await tick();
  assert.equal(state.offset, -650);
  assert.equal(state.version.raw.Source, "LRCLIB");
  assert.equal(state.revisions, 0);
  close();
  assert.equal(events.size, 0);
  assert.deepEqual(state.cancelled, []);
});

test("source refresh and teardown cancel owned requests and suppress late results", async () => {
  for (const action of ["refresh", "close", "track"]) {
    const { state, events, close } = mount();
    await tick();
    if (action === "refresh") events.get("lyrics.providerChanged")(state.track.uri);
    if (action === "close") close();
    if (action === "track") state.track = { uri: "other" };
    state.resolve({ offsetMs: -650, lyrics: { Type: "Line" } });
    await tick();
    assert.equal(state.version, undefined);
    assert.equal(state.offset, undefined);
    assert.equal(state.error, undefined);
    assert.equal(state.revisions, action === "refresh" ? 1 : 0);
    if (action !== "close") close();
    assert.deepEqual(state.cancelled, action === "track" ? [] : [state.key]);
  }
});
