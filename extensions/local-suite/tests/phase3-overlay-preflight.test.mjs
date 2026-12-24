import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import Module from "node:module";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const sdk = await fs.realpath(path.join(root, "node_modules/spotifyplus"));
process.env.NODE_PATH = path.join(sdk, "node_modules");
Module._initPaths();
const host = path.resolve(sdk, "../nodejs");

const { ScriptLoader } = await import(
  pathToFileURL(path.join(host, "loader/script-loader.js"))
);
const { ScriptRegistry } = await import(
  pathToFileURL(path.join(host, "loader/script-registry.js"))
);
const { UITargetRegistry } = await import(
  pathToFileURL(path.join(host, "ui/target-registry.js"))
);
const { setCommitListener, dispatchReactEvent } = await import(
  pathToFileURL(path.join(host, "ui/renderer.js"))
);

const TRACK_A = "spotify:track:4cOdK2wGLETKBW3PvgPWqT";
const TRACK_B = "spotify:track:1111111111111111111111";
const TRACK_LIVE = "spotify:track:2222222222222222222222";

const text = (node) =>
  node?.type === "TEXT_INSTANCE"
    ? node.text
    : (node?.children || []).map(text).join(" ").replace(/\s+/g, " ").trim();
const nodes = (node) => [node, ...(node?.children || []).flatMap(nodes)];
const delay = () => new Promise((r) => setTimeout(r, 8));

test("Phase 3 runtime inside compiled bookmarks-plus bundle: overlay HUD, context menus, auto-skip & loop guard", async () => {
  const storage = new Map();
  const clipboard = [];
  const navigations = [];
  const toasts = [];
  const errors = [];
  const menus = [];
  const surfaces = new Map();
  let skipCount = 0;

  let activeTrack = {
    uri: TRACK_A,
    title: "Never Gonna Give You Up",
    artist: "Rick Astley",
    artists: [{ name: "Rick Astley" }],
    album: { title: "Whenever You Need Somebody", date: "1987-11-16" },
    durationMs: 213000,
  };
  let activeState = {
    trackUri: TRACK_A,
    contextUri: "spotify:album:6N9PS4PsX1X2T2X3X4X5X6",
    isPlaying: true,
    isPaused: false,
    positionMs: 42000,
  };

  const logger = {
    child() {
      return this;
    },
    info() {},
    warn() {},
    error(...args) {
      errors.push(args);
    },
  };
  const registry = new ScriptRegistry(logger, () => {});
  const ui = new UITargetRegistry({
    async request(op, data) {
      if (op === "ui.inspect") {
        return {
          name: typeof data?.target === "string" ? data.target : "nowPlaying.page",
          available: true,
          operations: ["replace", "overlay"],
          instances: 1,
          conflicts: [],
        };
      }
      if (op === "ui.attach") {
        const sid = `target:${data.instanceId}`;
        setCommitListener(sid, (ops) => {
          const tree = ui.targets.get(data.instanceId)?.root?.getTree() || null;
          surfaces.set(sid, { ops, tree });
        });
        return { surfaceId: sid };
      }
      if (op === "ui.detach") {
        surfaces.delete(data.surfaceId);
        return {};
      }
      return {};
    },
    registerSurface() {},
    unregisterSurface() {},
    report(_owner, err) {
      errors.push(["ui.report", err]);
    },
  });

  const runtime = {
    registry,
    getHostVersion() {
      return "9.2.0-test";
    },
    verifyInstalledExtensionIntegrity() {
      return "unverified";
    },
    ui,
    platformData: {
      clientVersion: "9.1.94.1929",
      osName: "Android",
      osVersion: "17",
      sdkVersion: 37,
    },
    session: { accessToken: "test-token" },
    storageGet: (s, k) => (storage.has(`${s}:${k}`) ? structuredClone(storage.get(`${s}:${k}`)) : null),
    storageSet: (s, k, v) => storage.set(`${s}:${k}`, structuredClone(v)),
    storageRemove: (s, k) => storage.delete(`${s}:${k}`),
    registerSideDrawer() {},
    registerContextMenu(_id, _scriptId, menu) {
      menus.push(menu);
    },
    createWorkletContext() {
      return true;
    },
    createAnimationAdapter() {
      return {};
    },
    disposeWorkletContext() {},
    unregisterScript: (s) => registry.unregisterScript(s),
    logScript(_s, level, args) {
      if (level === "error") errors.push(args);
    },
    callApiSync(op, args) {
      if (op === "player.state") return activeState;
      if (op === "player.currentTrack") return activeTrack;
      if (op === "player.progress") return activeState.positionMs;
      if (op === "player.skipNext") {
        skipCount++;
        return null;
      }
      if (op === "queue.get") return { next: [] };
      if (op === "upNext.get") return { current: { uri: activeTrack.uri }, next: [] };
      if (op === "clipboard.write") {
        clipboard.push(args?.text || "");
        return null;
      }
      if (op === "queue.add") return null;
      throw new Error(`Unexpected sync API: ${op}`);
    },
    async requestApi(op, args) {
      if (op === "library.list") return { items: [], total: 0 };
      if (op === "search") return { items: [] };
      throw new Error(`Unexpected async API: ${op}`);
    },
    async getTrack(uri) {
      if (uri === TRACK_LIVE) {
        return {
          uri,
          title: "Everlong (Live at Wembley)",
          artist: "Foo Fighters",
          artists: [{ name: "Foo Fighters" }],
          album: { title: "Live", date: "2008-06-07" },
          durationMs: 250000,
        };
      }
      if (uri === TRACK_B) {
        return {
          uri,
          title: "Skip Candidate",
          artist: "Some Artist",
          artists: [{ name: "Some Artist" }],
          album: { title: "Single", date: "2020-01-01" },
          durationMs: 180000,
        };
      }
      return activeTrack;
    },
    getCurrentTrack: () => activeTrack,
    getProgress: () => activeState.positionMs,
    closeSurface: (s) => {
      registry.unmountSurface(s, "sideDrawer");
      return true;
    },
    navigate(uri, target) {
      navigations.push({ uri, target });
      return true;
    },
    sendCommand() {},
    toast(msg) {
      toasts.push(String(msg));
    },
    navigateBack() {},
  };

  const loader = new ScriptLoader(runtime, logger);
  const originalFetch = globalThis.fetch;
  let unexpectedNetworkCalls = 0;
  globalThis.fetch = async (...args) => {
    unexpectedNetworkCalls += 1;
    if (typeof originalFetch === "function") return originalFetch(...args);
    throw new Error("Unexpected network fetch during preflight");
  };
  loader.loadScript(
    path.join(root, "build/SpotifyPlus-Local-Extensions/bookmarks-plus"),
    "user",
  );

  try {
    // 1) Verify all Phase 3 ContextMenus registered & execute cleanly
    const cleanMenu = menus.find((m) => m.name === "Copy Clean Link (no ?si=)");
    const ytMenu = menus.find((m) => m.name === "Watch Music Video (YouTube)");
    const trashMenu = menus.find((m) => m.name === "Trash & Smart-Skip Track");
    assert.ok(cleanMenu && ytMenu && trashMenu, "All 3 Phase 3 context menus must register");

    cleanMenu.onClick(TRACK_A);
    assert.equal(clipboard.at(-1), "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT");

    await ytMenu.onClick(TRACK_A);
    assert.ok(
      navigations.some((n) => n.target === "external" && n.uri.startsWith("https://www.youtube.com/results?search_query=")),
      "Watch Music Video should open YouTube external search",
    );

    // 2) Mount sideDrawer UI and configure Smart Auto-Skip (enable Auto-Trash N=2 & Live preset)
    const drawerEntry = [...registry.sideDrawerItems.values()][0];
    assert.ok(drawerEntry, "Queue & Bookmarks+ sideDrawer entry must exist");
    let drawerTree;
    setCommitListener("sideDrawer", (tree) => {
      drawerTree = tree;
    });
    registry.emitSideDrawerPress(drawerEntry.scriptId, drawerEntry.id);

    const until = async (pred) => {
      for (let i = 0; i < 200; i++) {
        drawerTree = [...registry.mountedSurfaces.values()].find((s) => s.surfaceId === "sideDrawer")?.root.getTree();
        if (pred()) {
          await delay();
          drawerTree = [...registry.mountedSurfaces.values()].find((s) => s.surfaceId === "sideDrawer")?.root.getTree();
          return;
        }
        await delay();
      }
      assert.fail("Timed out waiting for sideDrawer predicate");
    };
    const findBtn = (label) =>
      nodes(drawerTree).find((n) => n.props?.onPress?.id && text(n) === label);
    const press = (label) => {
      const b = findBtn(label);
      assert.ok(b, `Missing button: ${label}`);
      dispatchReactEvent(b.props.onPress.id, { surfaceId: "sideDrawer" });
    };

    await until(() => Boolean(findBtn("Playback")) && Boolean(findBtn("Filters & Tools")));
    press("Playback");
    await until(() => Boolean(findBtn("▸ Up-Next Peek · Lead window")));
    press("▸ Up-Next Peek · Lead window");
    await until(() => text(drawerTree).includes("Up-Next Peek"));
    assert.ok(!text(drawerTree).includes("(Phase 3.5)"));
    press("Filters & Tools");
    await until(() => text(drawerTree).includes("Smart Auto-Skip & Trashbin"));
    assert.ok(text(drawerTree).includes("NowPlaying Badges & Spotify Code"));
    assert.ok(Boolean(findBtn("▸ Song Meaning & Community Annotations · Opt-in Genius")));
    assert.equal(unexpectedNetworkCalls, 0, "Filters & Tools mount must not make network calls");
    press("▸ Song Meaning & Community Annotations · Opt-in Genius");
    await until(() => Boolean(findBtn("Load song meaning")) && Boolean(findBtn("Open on Genius")));
    assert.ok(text(drawerTree).includes("Spotify Plus Settings"));
    assert.equal(unexpectedNetworkCalls, 0, "Expanding Song Meaning & Community Annotations must not make network calls");
    assert.ok(!text(drawerTree).includes("(Phase 3.6)"));
    assert.ok(!text(drawerTree).includes("(Phase 3.7b / Item 27)"));
    assert.ok(!text(drawerTree).includes("(Phase 3.8)"));

    const playbackBeforeLinks = skipCount;
    press("Find on Other Services (Odesli)");
    await until(() => Boolean(findBtn("Open Song.link Page")));
    assert.ok(text(drawerTree).includes("Select a service on the public page"));
    press("Open Song.link Page");
    assert.deepEqual(navigations.at(-1), {
      uri: `https://odesli.co/embed?url=${encodeURIComponent(TRACK_A)}`,
      target: "external",
    });
    assert.equal(skipCount, playbackBeforeLinks);
    press("Copy Song.link URL");
    assert.equal(clipboard.at(-1), `https://odesli.co/embed?url=${encodeURIComponent(TRACK_A)}`);

    press("Auto-Trash Skipped: OFF");
    await until(() => Boolean(findBtn("-1")));
    press("-1"); // Threshold 3 -> 2
    await until(() => text(drawerTree).includes("Auto-trash after 2 manual skips"));
    press("Live / Concert versions");
    await until(() => Boolean(findBtn("Live / Concert versions ✓")));

    // 3) Exercise manual skip auto-trash & Smart Skip loop guard via songChanged emitter
    const emitSongChanged = (payload) =>
      registry.broadcastSpotifyEvent("songChanged", payload);

    await emitSongChanged({ uri: TRACK_A, previousUri: TRACK_B, reason: "skip-next", reasonSource: "command" });
    await delay();
    await emitSongChanged({ uri: TRACK_A, previousUri: TRACK_B, reason: "skip-next", reasonSource: "command" });
    await until(() => toasts.some((t) => t.includes("Auto-trashed")));

    // Playing trashed track B now triggers Smart Skip
    const skipsBefore = skipCount;
    await emitSongChanged({ uri: TRACK_B, previousUri: TRACK_A, reason: "track-ended", reasonSource: "command" });
    await delay();
    await delay();
    assert.equal(skipCount, skipsBefore + 1, "Trashed track must trigger auto-skip");

    // 4) Verify 5-skip loop guard stops runaway skipping
    const baseSkips = skipCount;
    for (let i = 0; i < 6; i++) {
      await emitSongChanged({ uri: TRACK_LIVE, previousUri: TRACK_A, reason: "track-ended", reasonSource: "command" });
      await delay();
    }
    assert.ok(skipCount - baseSkips <= 5, `Loop guard must cap rapid skips at 5 (got ${skipCount - baseSkips})`);
    assert.ok(toasts.some((t) => t.includes("Smart Skip paused 15s")));

    // 5) Mount actual nowPlaying.page UI overlay and exercise +BM & Code panel
    ui.open({
      id: "np-instance-1",
      target: "nowPlaying.page",
      context: { uri: TRACK_A, title: activeTrack.title, subtitle: activeTrack.artist },
      operations: ["replace", "overlay"],
      layout: "fill",
      nativeContent: true,
    });
    const overlaySurfaceId = "target:np-instance-1";
    const readOverlayTree = () => ui.targets.get("np-instance-1")?.root?.getTree() || surfaces.get(overlaySurfaceId)?.tree || null;
    for (let i = 0; i < 150; i++) {
      if (text(readOverlayTree() || {}).includes("1987")) break;
      await delay();
    }
    const overlayTree = readOverlayTree();
    const overlayTxt = text(overlayTree);
    assert.ok(overlayTxt.includes("1987") && overlayTxt.includes("+BM") && overlayTxt.includes("Code"), `Unexpected overlay text: ${overlayTxt}`);

    const bmBtn = nodes(overlayTree).find((n) => n.props?.onPress?.id && text(n) === "+BM");
    assert.ok(bmBtn, "+BM quick button missing in overlay");
    dispatchReactEvent(bmBtn.props.onPress.id, { surfaceId: overlaySurfaceId });
    await delay();
    assert.ok(toasts.some((t) => t.startsWith("Bookmarked @")), "Quick +BM must save bookmark");

    const codeBtn = nodes(readOverlayTree()).find((n) => n.props?.onPress?.id && text(n) === "Code");
    assert.ok(codeBtn, "Code button missing in overlay");
    dispatchReactEvent(codeBtn.props.onPress.id, { surfaceId: overlaySurfaceId });
    for (let i = 0; i < 80; i++) {
      if (text(readOverlayTree() || {}).includes("Scannable Spotify Code")) break;
      await delay();
    }
    assert.ok(text(readOverlayTree()).includes("Scannable Spotify Code"));
    assert.ok((surfaces.get(overlaySurfaceId)?.ops?.length || 0) > 0, "Expected overlay React commit ops");
    assert.equal(errors.length, 0, `Unexpected runtime errors: ${JSON.stringify(errors)}`);
  } finally {
    globalThis.fetch = originalFetch;
    ui.close("np-instance-1");
    registry.unregisterScript("com.wamako.bookmarksplus");
  }
});

test("Mounted cross-extension discovery prefs: Queue & Bookmarks+ artist exclusions refresh an already-open Playlist Plus view, Shuffle+ honors saved shared artist cap, and unload cleans up", async () => {
  const storage = new Map();
  const errors = [];
  const playlistUri = "spotify:playlist:1111111111111111111111";
  const trackRick = {
    uri: "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
    title: "Never Gonna Give You Up",
    artist: "Rick Astley",
    artists: [{ name: "Rick Astley", uri: "spotify:artist:0gxyHStUsqpMadRV0Di1Qt" }],
    album: { title: "Whenever You Need Somebody", date: "1987-11-16" },
    durationMs: 213000,
    explicit: false,
  };
  const trackDaft1 = {
    uri: "spotify:track:1111111111111111111112",
    title: "One More Time",
    artist: "Daft Punk",
    artists: [{ name: "Daft Punk", uri: "spotify:artist:4tZwfgrHOc3mvqYlEYSvVi" }],
    album: { title: "Discovery", date: "2001-03-12" },
    durationMs: 320000,
    explicit: false,
  };
  const trackDaft2 = {
    uri: "spotify:track:1111111111111111111113",
    title: "Digital Love",
    artist: "Daft Punk",
    artists: [{ name: "Daft Punk", uri: "spotify:artist:4tZwfgrHOc3mvqYlEYSvVi" }],
    album: { title: "Discovery", date: "2001-03-12" },
    durationMs: 301000,
    explicit: false,
  };
  const trackMap = new Map([
    [trackRick.uri, trackRick],
    [trackDaft1.uri, trackDaft1],
    [trackDaft2.uri, trackDaft2],
  ]);

  // Mirror StorageHook.resolvePrefsName: @suite/* keys share "com.wamako.suite" across com.wamako.* extensions
  const resolveStoreKey = (scriptId, key) =>
    scriptId.startsWith("com.wamako.") && String(key).startsWith("@suite/")
      ? `com.wamako.suite:${key}`
      : `${scriptId}:${key}`;

  // Pre-seed shared discovery prefs with maxPerArtist = 1 before loading Shuffle+
  storage.set("com.wamako.suite:@suite/discovery-prefs-v1", {
    version: 1,
    explicitFilter: "off",
    excludedVersionPresets: {},
    excludedArtists: {},
    maxPerArtist: 1,
    respectSmartSkipBans: true,
  });

  const logger = {
    child() {
      return this;
    },
    info() {},
    warn() {},
    error(...args) {
      errors.push(args);
    },
  };
  const registry = new ScriptRegistry(logger, (...args) => errors.push(args));
  const ui = new UITargetRegistry({
    async request(op) {
      if (op === "ui.inspect") {
        return { name: "nowPlaying.page", available: true, operations: ["replace", "overlay"], instances: 0, conflicts: [] };
      }
      return {};
    },
    registerSurface() {},
    unregisterSurface() {},
    report(_owner, err) {
      errors.push(["ui.report", err]);
    },
  });

  const runtime = {
    registry,
    getHostVersion: () => "9.2.0-test",
    verifyInstalledExtensionIntegrity: () => "unverified",
    ui,
    platformData: { clientVersion: "9.2.0.2053", osName: "Android", osVersion: "17", sdkVersion: 37 },
    session: { accessToken: "test-token" },
    storageGet: (s, k) => {
      const sk = resolveStoreKey(s, k);
      return storage.has(sk) ? structuredClone(storage.get(sk)) : null;
    },
    storageSet: (s, k, v) => storage.set(resolveStoreKey(s, k), structuredClone(v)),
    storageRemove: (s, k) => storage.delete(resolveStoreKey(s, k)),
    registerSideDrawer() {},
    registerContextMenu() {},
    createWorkletContext: () => true,
    createAnimationAdapter: () => ({}),
    disposeWorkletContext() {},
    unregisterScript: (s) => registry.unregisterScript(s),
    logScript(_s, level, args) {
      if (level === "error") errors.push(args);
    },
    callApiSync(op) {
      if (op === "player.state") {
        return {
          trackUri: trackRick.uri,
          contextUri: playlistUri,
          isPlaying: true,
          isPaused: false,
          positionMs: 12000,
        };
      }
      if (op === "player.currentTrack") return trackRick;
      if (op === "player.progress") return 12000;
      if (op === "queue.get") return { next: [] };
      if (op === "upNext.get") return { current: { uri: trackRick.uri }, next: [] };
      if (op === "clipboard.write") return null;
      throw new Error(`Unexpected sync API: ${op}`);
    },
    async requestApi(op) {
      if (op === "shuffleplus.capabilities") {
        return {
          version: 1,
          host: 25,
          queueRevision: "observer-initial-cas",
          queueEntryProvider: "native-factory-default",
          observerReadiness: "await-initial-state",
          collectionVerification: "provider-aware-autoplay",
          collectionMode: "first-track-explicit-queue",
          route: "native-play-and-setqueue",
          queueMode: "native-editor-options",
          playerReady: true,
          limit: 10000,
        };
      }
      if (op === "liked.capabilities") {
        return { version: 1, contextRead: false, collectionRead: false, extendedMetadataBatch: false };
      }
      if (op === "artist.get") {
        return { name: "Artist", genre: ["synthpop"] };
      }
      if (op === "playlists.get") {
        return {
          uri: playlistUri,
          name: "Test Mix",
          total: 3,
          items: [{ uri: trackRick.uri }, { uri: trackDaft1.uri }, { uri: trackDaft2.uri }],
        };
      }
      if (op === "library.list") return { items: [], total: 0 };
      throw new Error(`Unexpected async API: ${op}`);
    },
    async getTrack(u) {
      return trackMap.get(u) || trackRick;
    },
    getCurrentTrack: () => trackRick,
    getProgress: () => 12000,
    closeSurface: (s) => {
      registry.unmountSurface(s, "sideDrawer");
      return true;
    },
    navigate: () => true,
    sendCommand() {},
    toast() {},
    navigateBack() {},
  };

  const webItems = [trackRick, trackDaft1, trackDaft2].map((t, i) => ({
    added_at: `2026-01-0${i + 1}T00:00:00Z`,
    track: {
      uri: t.uri,
      name: t.title,
      artists: t.artists,
      album: { name: t.album.title, release_date: t.album.date },
      duration_ms: t.durationMs,
      explicit: false,
    },
  }));
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (url) => {
    const u = String(url);
    const body = u.includes("/artists")
      ? { artists: [{ id: "0gxyHStUsqpMadRV0Di1Qt", genres: ["pop"] }, { id: "4tZwfgrHOc3mvqYlEYSvVi", genres: ["french house"] }], genres: ["pop"] }
      : {
          name: "Test Mix",
          total: webItems.length,
          next: null,
          items: webItems,
          tracks: { total: webItems.length, next: null, items: webItems },
        };
    return {
      ok: true,
      status: 200,
      headers: { get: () => null },
      json: async () => body,
    };
  };

  const loader = new ScriptLoader(runtime, logger);
  const surfaceTrees = new Map();
  for (const sid of ["playlistSurface", "bookmarksSurface", "shuffleSurface"]) {
    setCommitListener(sid, () => {
      for (const mounted of registry.mountedSurfaces.values()) {
        if (mounted.surfaceId === sid) {
          surfaceTrees.set(sid, mounted.root.getTree());
        }
      }
    });
  }
  const readSurface = (sid) => {
    for (const mounted of registry.mountedSurfaces.values()) {
      if (mounted.surfaceId === sid) {
        const t = mounted.root.getTree();
        surfaceTrees.set(sid, t);
        return text(t);
      }
    }
    return text(surfaceTrees.get(sid));
  };
  const findButton = (sid, label) =>
    nodes(surfaceTrees.get(sid)).find((n) => n.props?.onPress?.id && text(n) === label);
  const pressOn = (sid, label) => {
    readSurface(sid);
    const b = findButton(sid, label);
    assert.ok(b, `Missing button '${label}' on ${sid} (text: ${readSurface(sid).slice(0, 300)})`);
    dispatchReactEvent(b.props.onPress.id, { surfaceId: sid });
  };
  const waitUntil = async (predicate, label) => {
    for (let i = 0; i < 200; i++) {
      if (predicate()) return;
      await delay();
    }
    assert.fail(`Timed out waiting for ${label}`);
  };

  try {
    loader.loadScript(path.join(root, "build/SpotifyPlus-Local-Extensions/playlist-plus"), "user");
    loader.loadScript(path.join(root, "build/SpotifyPlus-Local-Extensions/bookmarks-plus"), "user");
    loader.loadScript(path.join(root, "build/SpotifyPlus-ShufflePlus/shuffle-plus"), "user");

    const drawerByScript = new Map();
    for (const entry of registry.getSideDrawerItems().values()) {
      drawerByScript.set(entry.scriptId, entry);
    }

    // 1. Mount Playlist Plus AND Queue & Bookmarks+ simultaneously in separate surfaces
    registry.mountSurface(
      "com.wamako.playlistplus",
      { id: "playlistSurface", type: "sideDrawer" },
      drawerByScript.get("com.wamako.playlistplus").item.onClick(),
    );
    registry.mountSurface(
      "com.wamako.bookmarksplus",
      { id: "bookmarksSurface", type: "sideDrawer" },
      drawerByScript.get("com.wamako.bookmarksplus").item.onClick(),
    );

    await waitUntil(() => readSurface("playlistSurface").includes("Load and classify genres"), "Playlist Plus mount");
    pressOn("playlistSurface", "Load and classify genres");
    await waitUntil(() => readSurface("playlistSurface").includes("Done."), "Playlist Plus load done");
    pressOn("playlistSurface", "Browse");
    await waitUntil(
      () =>
        readSurface("playlistSurface").includes("Never Gonna Give You Up") &&
        readSurface("playlistSurface").includes("One More Time"),
      "Playlist Plus loaded tracks",
    );

    // 2. Save artist exclusion for Rick Astley inside Queue & Bookmarks+ while Playlist Plus stays open!
    await waitUntil(
      () => Boolean(readSurface("bookmarksSurface") && findButton("bookmarksSurface", "Filters & Tools")),
      "Queue & Bookmarks+ Filters & Tools tab",
    );
    pressOn("bookmarksSurface", "Filters & Tools");
    await waitUntil(
      () => Boolean(readSurface("bookmarksSurface") && findButton("bookmarksSurface", "Exclude Rick Astley from Discovery")),
      "Queue & Bookmarks+ exclude button",
    );
    pressOn("bookmarksSurface", "Exclude Rick Astley from Discovery");

    // 3. Already-open Playlist Plus automatically refreshes and hides Rick Astley while keeping Daft Punk!
    await waitUntil(
      () =>
        !readSurface("playlistSurface").includes("Never Gonna Give You Up") &&
        readSurface("playlistSurface").includes("One More Time"),
      "already-open Playlist Plus live refresh after Queue & Bookmarks+ artist exclusion",
    );

    // 4. Mount Shuffle+ and verify Local Taste Radio honors the saved shared maxPerArtist = 1 (not hardcoded 2!)
    registry.mountSurface(
      "com.wamako.shuffleplus",
      { id: "shuffleSurface", type: "sideDrawer" },
      drawerByScript.get("com.wamako.shuffleplus").item.onClick(),
    );
    await waitUntil(() => readSurface("shuffleSurface").includes("Local Taste Radio"), "Shuffle+ mount");
    pressOn("shuffleSurface", "Local Taste Radio");
    await waitUntil(() => readSurface("shuffleSurface").includes("Deterministic radio seed"), "Shuffle+ radio controls");
    pressOn("shuffleSurface", "Load and shuffle collection");
    await waitUntil(
      () => readSurface("shuffleSurface").includes("1 songs loaded"),
      "Shuffle+ Local Taste Radio enforces saved maxPerArtist=1 + Rick Astley exclusion (1 of 2 Daft Punk songs kept)",
    );
    assert.ok(!readSurface("shuffleSurface").includes("Never Gonna Give You Up"));

    // Changing artist cap to 3 in Shuffle+ persists back to @suite/discovery-prefs-v1 and updates preview to 2 Daft Punk songs
    pressOn("shuffleSurface", "Cap: 3 per artist");
    await waitUntil(
      () => readSurface("shuffleSurface").includes("2 songs loaded"),
      "Shuffle+ artist cap change to 3 updates preview and shared prefs",
    );
    assert.equal(storage.get("com.wamako.suite:@suite/discovery-prefs-v1").maxPerArtist, 3);
  } finally {
    for (const s of [...registry.getScripts()]) {
      runtime.unregisterScript(s.manifest.id);
    }
    globalThis.fetch = originalFetch;
  }

  // 5. Verify complete extension cleanup on unload (no leaked scripts, surfaces, cleanup callbacks, or errors)
  await new Promise((r) => setTimeout(r, 350));
  assert.equal(registry.getScripts().length, 0);
  assert.equal(registry.mountedSurfaces.size, 0);
  assert.equal(registry.cleanupCallbacks.size, 0);
  assert.equal(registry.eventHandlers.size, 0);
  assert.deepEqual(errors, []);
});

test("Queue & Bookmarks+ actions: Refresh queue fallback, Jump to bookmark seek, Update resume + Jump to resume, and Open episode URI", async () => {
  const storage = new Map();
  const navigations = [];
  const toasts = [];
  const seeks = [];
  const errors = [];
  const EPISODE_URI = "spotify:episode:1234567890123456789012";

  const activeTrack = {
    uri: TRACK_A,
    title: "Never Gonna Give You Up",
    artist: "Rick Astley",
    artists: [{ name: "Rick Astley" }],
    album: { title: "Whenever You Need Somebody", date: "1987-11-16" },
    durationMs: 213000,
  };
  const activeState = {
    trackUri: TRACK_A,
    contextUri: "spotify:album:6N9PS4PsX1X2T2X3X4X5X6",
    isPlaying: true,
    isPaused: false,
    positionMs: 12000,
  };
  let queueItems = [];

  storage.set("com.wamako.suite:@suite/bookmarks-v1", [
    {
      schemaVersion: 2,
      id: "bm-track-a",
      uri: TRACK_A,
      title: "Never Gonna Give You Up",
      artist: "Rick Astley",
      positionMs: 2000,
      note: "Intro hit",
      folder: "",
      tags: [],
      resumePositionMs: null,
      lastResumedAt: null,
      createdAt: 1000,
      updatedAt: 1000,
    },
    {
      schemaVersion: 2,
      id: "bm-ep-1",
      uri: EPISODE_URI,
      title: "Episode One",
      artist: "Podcast",
      positionMs: 15000,
      note: "Topic start",
      folder: "",
      tags: [],
      resumePositionMs: null,
      lastResumedAt: null,
      createdAt: 900,
      updatedAt: 900,
    },
  ]);

  const resolveStoreKey = (scriptId, key) =>
    scriptId.startsWith("com.wamako.") && String(key).startsWith("@suite/")
      ? `com.wamako.suite:${key}`
      : `${scriptId}:${key}`;

  const logger = {
    child() { return this; },
    info() {},
    warn() {},
    error(...args) { errors.push(args); },
  };
  const registry = new ScriptRegistry(logger, (...args) => errors.push(args));
  const ui = new UITargetRegistry({
    async request(op) {
      if (op === "ui.inspect") {
        return { name: "nowPlaying.page", available: true, operations: ["replace", "overlay"], instances: 0, conflicts: [] };
      }
      return {};
    },
    registerSurface() {},
    unregisterSurface() {},
    report(_owner, err) { errors.push(["ui.report", err]); },
  });

  const runtime = {
    registry,
    getHostVersion: () => "9.2.0-test",
    verifyInstalledExtensionIntegrity: () => "unverified",
    ui,
    platformData: { clientVersion: "9.2.0.2053", osName: "Android", osVersion: "17", sdkVersion: 37 },
    session: { accessToken: "test-token" },
    storageGet: (s, k) => {
      const sk = resolveStoreKey(s, k);
      return storage.has(sk) ? structuredClone(storage.get(sk)) : null;
    },
    storageSet: (s, k, v) => storage.set(resolveStoreKey(s, k), structuredClone(v)),
    storageRemove: (s, k) => storage.delete(resolveStoreKey(s, k)),
    registerSideDrawer() {},
    registerContextMenu() {},
    createWorkletContext: () => true,
    createAnimationAdapter: () => ({}),
    disposeWorkletContext() {},
    unregisterScript: (s) => registry.unregisterScript(s),
    logScript(_s, level, args) { if (level === "error") errors.push(args); },
    callApiSync(op, args) {
      if (op === "player.state") return activeState;
      if (op === "player.currentTrack") return activeTrack;
      if (op === "player.progress") return activeState.positionMs;
      if (op === "player.seek") {
        seeks.push(args?.positionMs);
        activeState.positionMs = args?.positionMs ?? 0;
        return null;
      }
      if (op === "upNext.get") return { current: { uri: TRACK_A }, next: [] };
      if (op === "queue.get") return { current: { uri: TRACK_A }, next: queueItems };
      if (op === "clipboard.write") return null;
      throw new Error(`Unexpected sync API: ${op}`);
    },
    async requestApi(op) {
      if (op === "library.list") return { items: [], total: 0 };
      throw new Error(`Unexpected async API: ${op}`);
    },
    getTrack: async () => activeTrack,
    getCurrentTrack: () => activeTrack,
    getProgress: () => activeState.positionMs,
    closeSurface: (s) => { registry.unmountSurface(s, "sideDrawer"); return true; },
    navigate(uri, target) { navigations.push({ uri, target }); return true; },
    sendCommand() {},
    toast(msg) { toasts.push(String(msg)); },
    navigateBack() {},
  };

  const loader = new ScriptLoader(runtime, logger);
  loader.loadScript(
    path.join(root, "build/SpotifyPlus-Local-Extensions/bookmarks-plus"),
    "user",
  );

  try {
    const drawerEntry = [...registry.sideDrawerItems.values()][0];
    let drawerTree;
    setCommitListener("sideDrawer", () => {
      drawerTree = [...registry.mountedSurfaces.values()].find((s) => s.surfaceId === "sideDrawer")?.root.getTree();
    });
    registry.emitSideDrawerPress(drawerEntry.scriptId, drawerEntry.id);

    const readTree = () => {
      drawerTree = [...registry.mountedSurfaces.values()].find((s) => s.surfaceId === "sideDrawer")?.root.getTree();
      return drawerTree;
    };
    const until = async (pred, label) => {
      for (let i = 0; i < 200; i++) {
        readTree();
        if (pred()) {
          await delay();
          readTree();
          return;
        }
        await delay();
      }
      assert.fail(`Timed out waiting for ${label} (text: ${text(drawerTree).slice(0, 400)})`);
    };
    const findBtn = (label) =>
      nodes(readTree()).find((n) => n.props?.onPress?.id && text(n) === label);
    const press = (label) => {
      const b = findBtn(label);
      assert.ok(b, `Missing button: ${label}`);
      dispatchReactEvent(b.props.onPress.id, { surfaceId: "sideDrawer" });
    };

    await until(() => Boolean(findBtn("Refresh queue summary")), "Queue tab mount");

    // 1. Refresh queue summary falls back to Queue.get when UpNext.get is empty and prints timestamp
    queueItems = [{ uri: TRACK_B, durationMs: 180000 }];
    press("Refresh queue summary");
    await until(
      () => text(drawerTree).includes("Queue refreshed at") && text(drawerTree).includes("2 tracks via queue"),
      "queue refresh confirmation with queue fallback",
    );

    // 2. Jump to bookmark seeks player to exact integer positionMs and shows feedback
    press("Bookmarks");
    await until(() => Boolean(findBtn("Jump to bookmark")), "Bookmarks tab");
    press("Jump to bookmark");
    await until(() => text(drawerTree).includes("Jumped to bookmark (2s)"), "seek feedback");
    assert.deepEqual(seeks, [2000]);

    // 3. Update resume reads fresh live playback position (84000ms), renders Resume + Jump to resume
    activeState.positionMs = 84000;
    press("Update resume");
    await until(
      () =>
        text(drawerTree).includes("Saved resume at 1m 24s") &&
        text(drawerTree).includes("Resume: 1m 24s") &&
        Boolean(findBtn("Jump to resume")),
      "resume saved and rendered",
    );
    const saved = storage.get("com.wamako.suite:@suite/bookmarks-v1").find((b) => b.id === "bm-track-a");
    assert.equal(saved.resumePositionMs, 84000);

    activeState.positionMs = 1000;
    press("Jump to resume");
    await until(() => text(drawerTree).includes("Jumped to resume (1m 24s)"), "jump to resume feedback");
    assert.equal(seeks.at(-1), 84000);

    // 4. Open track in Spotify handles non-current spotify:episode: URI cleanly
    press("○ Show all saved bookmarks across tracks");
    await until(() => Boolean(findBtn("Open track in Spotify")), "episode Open track button");
    press("Open track in Spotify");
    await until(() => navigations.some((n) => n.uri === EPISODE_URI && n.target === "spotify"), "episode navigation");
    assert.ok(toasts.some((t) => t.includes("Opened Episode One in Spotify")));
    assert.deepEqual(errors, []);
  } finally {
    registry.unregisterScript("com.wamako.bookmarksplus");
  }
});
