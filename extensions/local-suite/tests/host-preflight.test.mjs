import { applyRecoveredMetadata } from "../shared/model.mjs";
import nodeUtil from "node:util";
import { collectionResponse } from "./fixtures/collection.mjs";
import { LIKED_URI } from "../shared/liked-songs.mjs";
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import Module from "node:module";
import os from "node:os";
import { uriToHex } from "../shared/native-metadata.mjs";
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const sdk = await fs.realpath(
  process.env.SPOTIFYPLUS_SDK_SOURCE ||
    path.join(root, "node_modules/spotifyplus"),
);
process.env.NODE_PATH = path.join(sdk, "node_modules");
Module._initPaths();
const runtimeRoot = path.resolve(sdk, "../nodejs");
const { ScriptLoader } = await import(
  pathToFileURL(path.join(runtimeRoot, "loader/script-loader.js"))
);
const { ScriptRegistry } = await import(
  pathToFileURL(path.join(runtimeRoot, "loader/script-registry.js"))
);

test("duplicate installs prefer canonical directory at equal version and preserve newer versions", async () => {
  const temp = await fs.mkdtemp(path.join(os.tmpdir(), "plus-duplicate-"));
  const id = "com.wamako.bookmarksplus";
  const logger = { child() { return this; }, info() {}, warn() {}, error() {} };
  try {
    for (const [legacyVersion, expectedDirectory, expectedLoads] of [
      ["0.2.0", id, [id]],
      ["0.3.0", id, [id]],
      ["0.4.0", "bookmarks-plus", [id, "bookmarks-plus"]],
    ]) {
      const registry = new ScriptRegistry(logger);
      const loaded = [];
      const runtime = {
        registry,
        shouldLoadExtension: () => true,
        verifyInstalledExtensionIntegrity: () => "unverified",
        unregisterScript: (scriptId) => registry.unregisterScript(scriptId),
        handleInstalledExtensionLoadFailure: (_directory, _name, error) => assert.fail(error),
        ui: { forExtension: () => ({}) },
        platformData: {},
        session: {},
        getHostVersion: () => "25",
        logScript: (_id, _level, args) => loaded.push(...args),
      };
      for (const [name, version] of [["bookmarks-plus", legacyVersion], [id, "0.3.0"]]) {
        const directory = path.join(temp, name);
        await fs.mkdir(directory, { recursive: true });
        await fs.writeFile(path.join(directory, "manifest.json"), JSON.stringify({ id, name, version, api: 1, main: "index.js" }));
        await fs.writeFile(path.join(directory, "index.js"), `console.log(${JSON.stringify(name)});`);
      }
      const loader = new ScriptLoader(runtime, logger);
      loader.loadFromRoot(temp);
      assert.equal(registry.getScripts().length, 1);
      assert.equal(path.basename(registry.getScript(id).directoryPath), expectedDirectory);
      assert.deepEqual(loaded, expectedLoads);
      loader.unloadFromRoot(temp);
    }
  } finally {
    await fs.rm(temp, { recursive: true, force: true });
  }
});
const { setCommitListener, clearCommitListener, dispatchReactEvent } =
  await import(pathToFileURL(path.join(runtimeRoot, "ui/renderer.js")));
const id = (n) => String(n).padStart(22, "0"),
  uri = (n) => `spotify:track:${id(n)}`;
const album = {
  name: "Album",
  uri: `spotify:album:${id(4)}`,
  release_date: "2020-04-01",
};
const tracks = [1, 2, 3].map((n) => ({
  uri: uri(n),
  name: `Song ${n}`,
  artists: [{ id: id(n), uri: `spotify:artist:${id(n)}`, name: `Artist ${n}` }],
  album,
  duration_ms: 180000,
  explicit: false,
}));
const playlist = `spotify:playlist:${id(99)}`,
  copy = `spotify:playlist:${id(88)}`;
const text = (node) =>
  node?.type === "TEXT_INSTANCE"
    ? node.text
    : (node?.children || []).map(text).join(" ").replace(/\s+/g, " ").trim();
function nodes(tree) {
  return [tree, ...(tree?.children || []).flatMap(nodes)];
}
const settle = () => new Promise((resolve) => setTimeout(resolve, 5));
async function until(predicate, label) {
  for (const deadline = Date.now() + 5000; Date.now() < deadline; ) {
    if (predicate()) return;
    await settle();
  }
  assert.fail(`Did not render ${label}`);
}

for (const mode of ["web", "native", "likes", "no-icu", "no-codecs", "large-likes", "recovery", "settings"]) {
  const nativeReads = mode !== "web",
    likedReads = ["likes", "no-icu", "no-codecs", "large-likes", "recovery"].includes(mode),
    largeLikes = mode === "large-likes", recovery = mode === "recovery", settingsMode = mode === "settings";
  test(`actual R10 loader: ${settingsMode ? "native text input, verified settings persistence and Last.fm 503 recovery" : recovery ? "metadata failures, awaited native save and opt-in MusicBrainz with real fetch" : largeLikes ? "20,001 context likes and explicit 10,000-track copy range" : mode === "no-icu" ? "Node 18 no-ICU decoder" : mode === "no-codecs" ? "missing optional text codecs" : likedReads ? "dedicated Liked Songs via paged collection" : nativeReads ? "native album/genre reads with public GET 404" : "public read fallback"}, four sandboxes and independent cleanup`, async () => {
    const errors = [],
      values = new Map(),
      http = [],
      native = [],
      worklets = new Set();
    let metadataScenario = false, releaseMetadata;
    const metadataRequests = [];
    let tree, failSettingsWrite = false, ignoreSettingsWrite = false;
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
    const runtime = {
      registry,
      getHostVersion() {
        return "9.2.0-test";
      },
      verifyInstalledExtensionIntegrity() {
        return "unverified";
      },
      ui: {
        forExtension() {
          return {};
        },
      },
      platformData: {
        clientVersion: "9.1.94.1929",
        osName: "Android",
        osVersion: "17",
        sdkVersion: 37,
      },
      session: { accessToken: "secret-token" },
      storageGet: (script, key) => values.get(`${script}:${key}`) ?? null,
      storageSet: (script, key, value) => {
        const setting = ["lastfm-key", "liked-username"].includes(key);
        if (setting && failSettingsWrite) throw new Error("Simulated settings storage failure");
        if (!(setting && ignoreSettingsWrite)) values.set(`${script}:${key}`, structuredClone(value));
      },
      storageRemove: (script, key) => values.delete(`${script}:${key}`),
      registerSideDrawer() {},
      registerContextMenu() {},
      createWorkletContext(script) {
        worklets.add(script);
        return true;
      },
      createAnimationAdapter() {
        return {};
      },
      disposeWorkletContext(script) {
        worklets.delete(script);
      },
      unregisterScript(script) {
        registry.unregisterScript(script);
        worklets.delete(script);
      },
      logScript(_script, level, args) {
        if (level === "error") errors.push(args);
      },
      callApiSync(operation, args) {
        native.push({ operation, args });
        if (operation === "player.state")
          return {
            trackUri: uri(1),
            contextUri: nativeReads && !likedReads ? album.uri : playlist,
            positionMs: 1000,
            isPlaying: true,
            isPaused: false,
            isBuffering: false,
          };
        if (recovery && operation === "playlists.create") return {uri:copy};
        if (recovery && operation === "playlists.addTracks") return;
        if (operation === "clipboard.write") return;
        throw new Error(`Unexpected native operation ${operation}`);
      },
      requestApi(operation, args) {
        if (likedReads && operation === "user.get")
          return Promise.resolve({
            uri: "spotify:user:self",
            username: "self",
          });
        if (nativeReads && operation === "album.get")
          return Promise.resolve({
            name: "Native album",
            artist: [
              { name: "Artist 1", gid: uriToHex(`spotify:artist:${id(1)}`) },
            ],
            date: { year: 2020, month: 4, day: 1 },
            disc: [
              {
                number: 1,
                track: tracks.map((t) => ({ gid: uriToHex(t.uri) })),
              },
            ],
          });
        if (nativeReads && operation === "artist.get")
          return Promise.resolve(recovery ? null : { name: "Artist 1", genre: ["hip hop"] });
        throw new Error("Unexpected native asynchronous mutation");
      },
      getCurrentTrack() {
        return {
          uri: uri(1),
          title: "Song 1",
          artist: "Artist 1",
          artists: ["Artist 1"],
          album: { title: "Album" },
          durationMs: 180000,
        };
      },
      getProgress() {
        return 1000;
      },
      getTrack: async (input) => {
        metadataReads++;
        if (recovery) throw new TypeError("simulated incompatible native metadata bridge");
        assert.ok(!largeLikes, "context metadata avoids per-track bridge calls");
        return nativeReads
          ? {
              uri: input,
              title: `Song ${Number(input.split(":").at(-1))}`,
              artist: "Artist 1",
              artists: ["Artist 1"],
              album: { title: "Native album", image: "" },
              durationMs: 180000,
              explicit: false,
            }
          : null;
      },
      closeSurface(script) {
        registry.unmountSurface(script, "sideDrawer");
        return true;
      },
      navigate(uri, target) {
        native.push({ operation: "navigate", uri, target });
      },
      sendCommand() {},
      toast() {},
      navigateBack() {},
    };
    const codecDescriptors = new Map(
      ["TextEncoder", "TextDecoder"].map((name) => [
        name,
        Object.getOwnPropertyDescriptor(nodeUtil, name),
      ]),
    );
    const NativeDecoder = nodeUtil.TextDecoder;
    if (mode === "no-icu")
      Object.defineProperty(nodeUtil, "TextDecoder", {
        configurable: true,
        value: class AndroidNoIcuDecoder extends NativeDecoder {
          constructor(encoding, options) {
            if (options?.fatal) {
              const error = new TypeError(
                'The "fatal" option is not supported in Node.js builds without ICU',
              );
              error.code = "ERR_NO_ICU";
              throw error;
            }
            super(encoding, options);
          }
        },
      });
    if (mode === "no-codecs")
      for (const name of codecDescriptors.keys())
        Object.defineProperty(nodeUtil, name, {
          configurable: true,
          value: undefined,
        });
    const originalFetch = globalThis.fetch;
    let likedPages = 0, contextPages = 0, metadataReads = 0;
    globalThis.fetch = async (input, options = {}) => {
      const url = new URL(String(input));
      // Real native Request performs the AbortSignal brand check ignored by a
      // plain fetch mock. R10 omits AbortController in the user sandbox.
      new Request(String(input), options);
      http.push({ url, options });
      let result;
      if (metadataScenario && url.pathname.includes("/context-resolve/")) {
        return Response.json({metadata: {track_count: "44"}, pages: [{tracks: Array.from({length: 44}, (_, i) => ({uri: uri(i + 1)}))}]});
      }
      if (metadataScenario && url.pathname.includes("/extended-metadata/")) {
        await new Promise(resolve => { releaseMetadata = resolve; });
        const entity = trackId => {
          const field = (tag, bytes) => [tag * 8 + 2, bytes.length, ...bytes];
          return field(3, [
            ...field(1, [8, 200, 1]), ...field(2, Buffer.from(trackId)),
            ...field(3, [
              ...field(1, Buffer.from("type.googleapis.com/spotify.metadata.Track")),
              ...field(2, [18, 4, ...Buffer.from("Song"), 56, 160, 194, 21]),
            ]),
          ]);
        };
        const requested = Buffer.from(options.body).toString().match(/spotify:track:[0-9]{22}/g);
        metadataRequests.push(requested);
        const batch = [16, 10, ...entity(requested[0])];
        return new Response(Uint8Array.from([18, batch.length, ...batch]));
      }
      if (url.hostname === "api.spotify.com") {
        assert.equal(options.headers.Authorization, "Bearer secret-token");
        if (nativeReads && options.method !== "POST")
          return new Response(JSON.stringify({ error: { status: 404 } }), {
            status: 404,
          });
        if (options.method === "POST") {
          if (url.pathname === "/v1/me/playlists") result = { uri: copy };
          else if (url.pathname === `/v1/playlists/${id(88)}/items`)
            result = { snapshot_id: "copy" };
          else if (url.pathname === "/v1/me/player/queue")
            return new Response(null, { status: 204 });
          else assert.fail(`Unexpected write ${url}`);
        } else if (url.pathname === `/v1/playlists/${id(99)}`)
          result = { name: "Original playlist" };
        else if (url.pathname === `/v1/playlists/${id(99)}/items`)
          result = {
            items: tracks.map((item) => ({ item })),
            total: 3,
            next: null,
          };
        else if (url.pathname.startsWith("/v1/tracks/"))
          result = tracks.find((t) =>
            t.uri.endsWith(url.pathname.split("/").at(-1)),
          );
        else if (url.pathname.startsWith("/v1/artists/"))
          result = { genres: ["hip hop"] };
        else assert.fail(`Unexpected read ${url}`);
      } else if (
        url.hostname === "spclient.wg.spotify.com" &&
        url.pathname === "/collection/v2/paging"
      ) {
        assert.equal(options.method, "POST");
        assert.equal(options.headers.Authorization, "Bearer secret-token");
        likedPages++;
        const body = Buffer.from(options.body);
        assert.ok(body.includes(Buffer.from("collection")));
        assert.ok(body.includes(Buffer.from("self")));
        const bytes =
          likedPages % 2 === 1
            ? collectionResponse(
                [{ uri: uri(1), seconds: 1700000000 }, { uri: album.uri }],
                "second",
              )
            : collectionResponse([{ uri: uri(2) }, { uri: uri(3) }]);
        return new Response(bytes, { status: 200 });
      } else if (url.hostname === "spclient.wg.spotify.com" &&
        (url.pathname.startsWith("/context-resolve/") || url.pathname.startsWith("/large-likes/"))) {
        assert.equal(options.headers.Authorization, "Bearer secret-token");
        if (recovery) {
          result = {uri:"spotify:user:self:collection",metadata:{track_count:"3"},pages:[{tracks:[{uri:uri(1)},{uri:uri(2)},{uri:uri(3),metadata:{title:"Recovered Song 3",artist_name:"Artist 3"}}]}]};
        } else {
        if (!largeLikes) return new Response(null, { status: 404 });
        contextPages++;
        const page = url.pathname.startsWith("/context-resolve/") ? 0 : Number(url.pathname.split("/").at(-1));
        const start = page * 10000 + 1, end = Math.min(20001, start + 9999);
        const value = {
          tracks: Array.from({ length: end - start + 1 }, (_, i) => ({
            uri: uri(start + i), metadata: {
              title: `Song ${start + i}`, artist_name: "Artist 1",
              artist_uri: `spotify:artist:${id(1)}`, album_title: "Liked album",
              duration: "180000", is_explicit: "false",
            },
          })),
          ...(end < 20001 ? { next_page_url: `/large-likes/${page + 1}` } : {}),
        };
        result = page === 0 ? { uri: "spotify:user:self:collection", metadata: { track_count: "20001" }, pages: [value] } : value;
        }
      } else if (url.hostname === "spclient.wg.spotify.com") {
        assert.equal(options.headers.Authorization, "Bearer secret-token");
        if (recovery && (url.pathname.startsWith("/metadata/4/artist/") || url.pathname.endsWith(uriToHex(uri(2))))) return new Response(null, {status:404});
        assert.ok(url.pathname.startsWith("/metadata/4/track/"));
        result = {
          name: recovery && url.pathname.endsWith(uriToHex(uri(3))) ? "Recovered Song 3" : "Song 1",
          artist: [
            { name: "Artist 1", gid: uriToHex(`spotify:artist:${id(1)}`) },
          ],
        };
      } else {
        assert.equal(options.headers?.Authorization, undefined);
        if (url.hostname === "ws.audioscrobbler.com" && settingsMode)
          return new Response(null, { status: 503 });
        if (url.hostname === "musicbrainz.org")
          result = url.searchParams.has("query")
            ? {count:1,artists:[{id:"01234567-0123-4567-89ab-0123456789ab",name:"Artist 1",score:100}]}
            : {id:"01234567-0123-4567-89ab-0123456789ab",name:"Artist 1",genres:[{name:"hip hop",count:3}],relations:[{url:{resource:`https://open.spotify.com/artist/${id(1)}`}}]};
        else if (url.hostname === "lucasoe.github.io")
          result = {
            pageProps: {
              genresAdvancedInfo: {
                name: "Hip hop",
                description: "Test directory description",
                playlists: [id(99)],
              },
              relatedGenres: [{ genre: "rap" }],
              topArtists: [{ name: "Artist 1", id: id(1) }],
            },
          };
        else assert.fail(`Unexpected provider ${url.hostname}`);
      }
      if (recovery) return originalFetch(`data:application/json,${encodeURIComponent(JSON.stringify(result))}`, {...options,method:"GET",body:undefined});
      return new Response(JSON.stringify(result), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    };
    setCommitListener("sideDrawer", () => {});
    const loader = new ScriptLoader(runtime, logger),
      extensionRoot = path.join(root, "build/SpotifyPlus-Local-Extensions");
    let retainedCallback;
    const press = (label) => {
      const node = nodes(tree).find(
        (n) => n.props?.onPress?.id && text(n).trim() === label,
      );
      assert.ok(node, `Missing button ${label}`);
      assert.ok(!node.props.disabled && node.props.enabled !== false, `Disabled button ${label}`);
      dispatchReactEvent(node.props.onPress.id, { surfaceId: "sideDrawer" });
      return node.props.onPress.id;
    };
    const input = label => {
      const field = nodes(tree).find(n => n.children?.some(c => text(c) === label) && n.children?.some(c => c.props?.onChangeText?.id));
      const node = field?.children.find(c => c.props?.onChangeText?.id);
      assert.ok(node, `Missing input ${label}`);
      return node;
    };
    const enter = (label, value) => dispatchReactEvent(input(label).props.onChangeText.id, { surfaceId: "sideDrawer", text: value });
    async function open(name) {
      registry.unmountAllSurfaces("sideDrawer");
      tree = null;
      const entry = [...registry.getSideDrawerItems().values()].find(
        (e) => e.item.name === name,
      );
      assert.ok(entry);
      assert.equal(
        registry.emitSideDrawerPress(entry.scriptId, entry.id),
        true,
      );
      await settle();
      tree = [...registry.mountedSurfaces.values()]
        .find((s) => s.surfaceId === "sideDrawer")
        ?.root.getTree();
      assert.ok(tree, `No tree for ${name}`);
      const roles = nodes(tree).map(node => node.props?.tag);
      assert.equal(roles.filter(role => role === "plus:header").length, 1, name);
      assert.ok(roles.includes("plus:page"), name);
      assert.ok(roles.includes("plus:action"), name);
      assert.match(
        text(tree),
        new RegExp(name === "What’s That Genre?" ? "Genre" : name),
      );
      return entry;
    }
    try {
      for (const folder of [
        "listening-stats",
        "sort-play",
        "genres",
        "playlist-plus",
      ])
        loader.loadScript(path.join(extensionRoot, folder), "user");
      assert.equal(registry.getScripts().length, 4);
      assert.equal(registry.getSideDrawerItems().size, 4);
      assert.equal(http.length, 0, "installation performs no HTTP request");
      await open("Listening Stats");
      assert.match(text(tree), /No recorded listening/);
      press("○ Record listening locally");
      await settle();
      assert.equal(
        values.get("com.wamako.listeningstats:tracking-enabled"),
        true,
      );
      assert.equal(http.length, 0);
      await open("Sort Play");
      if (!settingsMode) press(likedReads ? "Load Liked Songs" : "Load collection");
      if (settingsMode) {
        const usernameLabel = "Spotify username (only if automatic account lookup fails)",
          keyLabel = "Optional: your Last.fm API key (for tag fallback)",
          keyA = "0123456789abcdef0123456789abcdef",
          keyB = "abcdef0123456789abcdef0123456789";
        press("Liked Songs account options");
        await until(() => text(tree).includes(usernameLabel), "account options input");
        enter(usernameLabel, "self-account");
        press("Save username option"); // Same frame: the newest native text must be saved.
        assert.equal(values.get("com.wamako.sortplay:liked-username"), "self-account");
        await until(() => text(tree).includes("Spotify username saved"), "verified username save feedback");
        runtime.unregisterScript("com.wamako.sortplay");
        loader.loadScript(path.join(extensionRoot, "sort-play"), "user");
        await open("Sort Play");
        press("Liked Songs account options");
        await until(() => text(tree).includes(usernameLabel), "reloaded account options");
        assert.equal(input(usernameLabel).props.text, "self-account");
        failSettingsWrite = true;
        enter(usernameLabel, "changed-account"); press("Save username option");
        await until(() => text(tree).includes("Could not save Spotify username"), "storage error feedback");
        assert.equal(values.get("com.wamako.sortplay:liked-username"), "self-account");
        failSettingsWrite = false;
        enter(usernameLabel, ""); press("Save username option");
        await until(() => text(tree).includes("Automatic account lookup saved"), "saved automatic account option");
        assert.equal(values.get("com.wamako.sortplay:liked-username"), undefined);
        await open("What’s That Genre?");
        enter(keyLabel, keyA); press("Save key");
        assert.equal(values.get("com.wamako.genres:lastfm-key"), keyA);
        await until(() => text(tree).includes("Last.fm API key saved"), "verified key save feedback");
        assert.ok(!text(tree).includes(keyA), "key is never printed in feedback");
        runtime.unregisterScript("com.wamako.genres");
        loader.loadScript(path.join(extensionRoot, "genres"), "user");
        await open("What’s That Genre?");
        assert.equal(input(keyLabel).props.text, keyA);
        ignoreSettingsWrite = true;
        enter(keyLabel, keyB); press("Save key");
        await until(() => text(tree).includes("Could not save Last.fm API key"), "failed read-back feedback");
        assert.equal(values.get("com.wamako.genres:lastfm-key"), keyA);
        ignoreSettingsWrite = false;
        enter(keyLabel, "invalid-key"); press("Save key");
        await until(() => text(tree).includes("32-character"), "key validation feedback");
        assert.equal(values.get("com.wamako.genres:lastfm-key"), keyA);
        await open("Playlist Plus");
        press("Settings");
        await until(() => text(tree).includes(keyLabel), "playlist settings tab");
        assert.equal(input(keyLabel).props.text, "", "each extension has separate private settings");
        enter(keyLabel, keyB); press("Save key");
        await until(() => text(tree).includes("Last.fm API key saved"), "playlist key save");
        press("Source");
        await until(() => text(tree).includes("Load and classify genres"), "playlist source tab");
        press("Load and classify genres");
        await until(() => text(tree).includes("Done."), "503 fallback load completion");
        press("Browse");
        await until(() => text(tree).includes("hip hop · 3 (100%)"), "503 fallback classification");
        assert.match(text(tree), /Last.fm.*503/);
        assert.equal(values.get("com.wamako.playlistplus:lastfm-key"), keyB);
        assert.equal(values.get("com.wamako.genres:lastfm-key"), keyA);
        assert.ok(!text(tree).includes(keyB));
        const failedReads = http.filter(c => c.url.hostname === "ws.audioscrobbler.com");
        assert.ok(failedReads.length >= 1 && failedReads.length <= 2, "temporary outage suppresses per-track repeat failures");
        await open("What’s That Genre?");
        press("Remove saved key");
        await until(() => text(tree).includes("Last.fm API key removed"), "key removal feedback");
        assert.equal(values.get("com.wamako.genres:lastfm-key"), undefined);
        await open("Listening Stats");
        press("Last.fm");
        await until(() => text(tree).includes("Your public Last.fm username"), "stats provider fields");
        enter("Your public Last.fm username", "stats-account");
        enter("Your Last.fm API key", keyA);
        press("Save provider settings");
        assert.equal(values.get("com.wamako.listeningstats:provider-user"), "stats-account");
        assert.equal(values.get("com.wamako.listeningstats:lastfm-key"), keyA);
        await until(() => text(tree).includes("Provider settings saved in this extension"), "stats verified save");
        press("Fetch rankings");
        await until(() => text(tree).includes("Last.fm is temporarily unavailable (HTTP 503)"), "stats service outage feedback");
        assert.equal(values.get("com.wamako.listeningstats:lastfm-key"), keyA);
      } else if (recovery) {
        await until(() => text(tree).includes("3 tracks in preview"), "complete recovered membership");
        assert.match(text(tree), /2 saved tracks have unavailable metadata/);
        assert.match(text(tree), /Recovered Song 3/);
        const postRequests = http.filter(c => c.options.method === "POST");
        assert.ok(
          postRequests.every(c =>
            c.url.hostname === "spclient.wg.spotify.com" &&
            c.url.pathname === "/collection/v2/paging",
          ),
          `the metadata fallback may read saved-collection pages but must not perform writes: ${JSON.stringify(postRequests.map(c => ({ host: c.url.hostname, path: c.url.pathname, method: c.options.method })))}`,
        );
        press("Preview native Spotify copy");
        await until(() => text(tree).includes("visibility follows Spotify defaults"), "native copy confirmation");
        press("Confirm this action");
        await until(() => text(tree).includes("Confirmed 3 of 3"), "acknowledged native copy");
        const writes = native.filter(c => c.operation.startsWith("playlists."));
        assert.equal(writes.length, 2);
        assert.equal(writes[0].operation, "playlists.create");
        assert.equal(writes[1].operation, "playlists.addTracks");
        assert.equal(writes[1].args.uri, copy);
        assert.deepEqual([...writes[1].args.uris], [uri(3),uri(1),uri(2)], "title-sorted preview with unavailable metadata last");
        await open("What’s That Genre?");
        assert.equal(http.filter(c => c.url.hostname === "musicbrainz.org").length, 0);
        press("○ Use MusicBrainz fallback (no API key)");
        await until(() => text(tree).includes("✓ Use MusicBrainz fallback"), "MusicBrainz opt in");
        press("Look up current track");
        await until(() => text(tree).includes("Explore hip hop"), "keyless genre fallback");
        assert.match(text(tree), /MusicBrainz artist genres/);
        assert.equal(http.filter(c => c.url.hostname === "musicbrainz.org").length, 2);
        await open("Playlist Plus");
        press("Load Liked Songs");
        await until(() => text(tree).includes("Done."), "liked songs load completion");
        press("Browse");
        await until(() => text(tree).includes("3 tracks in preview"), "all songs preview without genre filters");
        assert.match(text(tree), /3 tracks have unknown genres/);
        assert.equal(
          http.filter(c => c.options.method === "POST").filter(c =>
            c.url.hostname !== "spclient.wg.spotify.com" || c.url.pathname !== "/collection/v2/paging",
          ).length,
          0,
          "native saves never fall through to Web writes; only read-only saved-collection POSTs are allowed",
        );
      } else if (largeLikes) {
        await until(() => text(tree).includes("20001 tracks in preview"), "full large-library preview");
        assert.equal(contextPages, 3);
        assert.equal(likedPages, 0);
        assert.equal(metadataReads, 0);
        assert.equal(nodes(tree).filter(n => n.props?.onPress?.id && text(n) === "Open track in Spotify").length, 40,
          "native view tree stays bounded to 40 preview rows");
        press("Duration");
        await until(() => nodes(tree).some(n => n.props?.onPress?.id && text(n) === "Duration" && n.props.backgroundColor === "#294c40"), "duration sort selection");
        press("Copy range 10001-20000");
        await until(() => nodes(tree).some(n => n.props?.onPress?.id && text(n) === "Copy range 10001-20000" && n.props.backgroundColor === "#294c40"), "selected copy range");
        press("Preview Web API copy");
        await until(() => text(tree).includes("Create “Liked Songs · Plus · 10001-20000” with 10000 tracks?"), "explicit range confirmation");
        assert.match(text(tree), /10001-20000/);
        assert.equal(http.filter(c => c.options.method === "POST").length, 0, "reads and range selection never write");
        press("Confirm this action");
        await until(() => text(tree).includes("Confirmed 10000 of 10000"), "range copy completion");
        const writes = http.filter(c => c.options.method === "POST");
        assert.equal(writes.length, 101);
        const created = JSON.parse(writes[0].options.body);
        assert.equal(created.public, false);
        assert.match(created.name, /10001-20000/);
        const copied = writes.slice(1).flatMap(c => {
          assert.equal(c.url.pathname, `/v1/playlists/${id(88)}/items`);
          const batch = JSON.parse(c.options.body).uris;
          assert.equal(batch.length, 100);
          return batch;
        });
        assert.deepEqual(copied, Array.from({ length: 10000 }, (_, i) => uri(10001 + i)));
        assert.equal(http.filter(c => c.url.hostname === "api.spotify.com" && c.options.method !== "POST").length, 0);
        assert.match(text(tree), /20001 tracks in preview/, "saving a range retains the full read preview");
      } else {
      await until(
        () => text(tree).includes("3 tracks in preview"),
        "sort preview",
      );
      assert.equal(
        http.filter(
          (c) =>
            c.options.method === "POST" && c.url.hostname === "api.spotify.com",
        ).length,
        0,
      );
      press("Preview Web API copy");
      await until(
        () => text(tree).includes("with 3 tracks?"),
        "copy confirmation",
      );
      press("Duration");
      await until(
        () => !text(tree).includes("Confirm this action"),
        "stale confirmation invalidation",
      );
      press("Preview Web API copy");
      await until(
        () => text(tree).includes("Confirm this action"),
        "replacement confirmation",
      );
      press("Confirm this action");
      await until(
        () => text(tree).includes("Confirmed 3 of 3"),
        "copy completion",
      );
      const writes = http.filter(
        (c) =>
          c.options.method === "POST" && c.url.hostname === "api.spotify.com",
      );
      assert.equal(writes.length, 2);
      assert.equal(JSON.parse(writes[0].options.body).public, false);
      assert.equal(writes[1].url.pathname, `/v1/playlists/${id(88)}/items`);
      press("Preview appending to queue (up to 100)");
      await until(
        () => text(tree).includes("Append 3 tracks in preview order?"),
        "queue confirmation",
      );
      press("Confirm this action");
      await until(
        () =>
          http.filter((c) => c.url.pathname === "/v1/me/player/queue")
            .length === 3,
        "queue append",
      );
      await settle();
      await open("What’s That Genre?");
      press("Look up current track");
      await until(() => text(tree).includes("Explore hip hop"), "genre lookup");
      press("Explore hip hop");
      await until(
        () => text(tree).includes("Test directory description"),
        "genre detail",
      );
      retainedCallback = press("Open genre playlist 1");
      assert.ok(
        native.some((c) => c.operation === "navigate" && c.uri === playlist),
      );
      await open("Playlist Plus");
      const genreReadsBeforeLoad = native.filter(c => c.operation === "artist.get").length;
      const httpBeforeLoad = http.length;
      press(likedReads ? "Load Liked Songs" : "Load and classify genres");
      if (likedReads) {
        await until(() => text(tree).includes("Done"), "liked collection load completes without classification");
        assert.equal(native.filter(c => c.operation === "artist.get").length, genreReadsBeforeLoad);
        assert.equal(http.slice(httpBeforeLoad).filter(c =>
          c.url.hostname === "ws.audioscrobbler.com" || c.url.hostname === "musicbrainz.org"
        ).length, 0, "loading likes does not request genre enrichment");
        assert.ok(!text(tree).includes("hip hop · 3 (100%)"));
        assert.equal(likedPages, 4, "Sort Play plus Playlist Plus load read two collection pages each");
        press("Load and classify genres");
        await until(() => text(tree).includes("Done."), "liked classification completes");
        press("Browse");
      } else {
        await until(() => text(tree).includes("Done."), "genre classification load completes");
        press("Browse");
      }
      if (likedReads) {
        await until(() => text(tree).includes("3 tracks have unknown genres"), "unknown genres retained for metadata-missing likes");
        assert.match(text(tree), /Track durations unavailable for this preview \(0 of 3 known\)/);
        assert.equal(http.filter(c => ["ws.audioscrobbler.com", "musicbrainz.org"].includes(c.url.hostname)).length, 0,
          "metadata-missing liked rows do not issue empty-title or empty-artist genre requests");
        assert.equal(http.filter(c => c.options.method === "POST" && c.url.hostname === "api.spotify.com").length, 5,
          "only the explicitly confirmed copy and queue actions write to Spotify");
      } else {
        await until(
          () => text(tree).includes("hip hop · 3 (100%)"),
          "genre classification",
        );
        press("hip hop · 3 (100%)");
        await until(
          () => text(tree).includes("3 tracks in preview"),
          "selected genre preview",
        );
        assert.equal(
          http.filter(
            (c) =>
              c.options.method === "POST" && c.url.hostname === "api.spotify.com",
          ).length,
          5,
          "classifying and filtering cause no writes",
        );
      }
      if (nativeReads && !likedReads) {
        assert.match(text(tree), /Native album metadata/);
        assert.ok(
          http.every(
            (c) =>
              c.url.hostname !== "api.spotify.com" ||
              c.options.method === "POST",
          ),
          "native read flow never needs public GET",
        );
      }
      if (likedReads) {
        assert.match(text(tree), /Spotify saved collection/);
        assert.equal(likedPages, 6, "Sort Play plus Playlist Plus load and explicit classification read two collection pages each");
        assert.ok(
          http.every(
            (c) =>
              c.url.hostname !== "api.spotify.com" ||
              c.options.method === "POST",
          ),
          "likes previews do not use playlist or Web API readers",
        );
      }
      if (mode === "likes") {
        metadataScenario = true;
        values.set("com.wamako.playlistplus:liked-username", "other-account");
        await open("Playlist Plus");
        press("Load Liked Songs");
        await until(() => text(tree).includes("Done.") && text(tree).includes("44 tracks loaded"), "other-account membership");
        press("Browse");
        await until(() => text(tree).includes("44 tracks in preview"), "other-account browse preview");
        press("Next page");
        await until(() => /Page\s+2\s+of\s+2/.test(text(tree)), "second preview page");
        press("Tools");
        await until(() => text(tree).includes("Metadata Batch Probe & Recovery"), "tools tab");
        const metaToggle = nodes(tree).find(n => n.props?.onPress?.id && text(n).includes("Metadata Batch Probe & Recovery"));
        assert.ok(metaToggle, "Missing Metadata Batch Probe & Recovery collapsible");
        dispatchReactEvent(metaToggle.props.onPress.id, { surfaceId: "sideDrawer" });
        await until(() => text(tree).includes("3 per request"), "metadata recovery controls");
        press("3 per request");
        press("Fetch current page (up to 40)");
        const button = label => nodes(tree).find(n => n.props?.onPress?.id && text(n) === label);
        await until(() => releaseMetadata && button("Stop after current request"), "pending batch");
        const stopId = button("Stop after current request").props.onPress.id;
        for (const size of [3,5,10,25,50]) assert.equal(button(size + " per request").props.enabled, false);
        press("Settings");
        await until(() => text(tree).includes("Liked Songs account options"), "settings tab during pending batch");
        press("Liked Songs account options");
        await until(() => text(tree).includes("Save username option"), "rerender during request");
        assert.equal(button("Stop after current request").props.onPress.id, stopId);
        dispatchReactEvent(stopId, {surfaceId: "sideDrawer"});
        releaseMetadata();
        await until(() => text(tree).includes("Stopped."), "stop completion");
        press("Tools");
        await until(() => /1 updated, 1 checked, 0 unavailable, 3 remaining\s*; stopped/.test(text(tree)), "metadata recovery summary");
        assert.deepEqual(metadataRequests, [[uri(41), uri(42), uri(43)]]);
        assert.match(text(tree), /Liked Songs snapshot: not-applicable/);
        press("Browse");
        await until(() => /Page 2 of 2/.test(text(tree)), "preserved browse page");
      }
      const removed = "com.wamako.genres";
      runtime.unregisterScript(removed);
      const before = native.length;
      dispatchReactEvent(retainedCallback, { surfaceId: "sideDrawer" });
      assert.equal(
        native.length,
        before,
        "stale callback from unloaded extension cannot navigate",
      );
      assert.equal(registry.getScripts().length, 3);
      assert.equal(
        registry.hasMountedSurface("sideDrawer"),
        true,
        "unloading Genres leaves Playlist Plus mounted",
      );
      await registry.emitToScript(
        "com.wamako.playlistplus",
        "android.backPressed",
        {},
      );
      assert.equal(registry.hasMountedSurface("sideDrawer"), false);
      await open("Sort Play");
      assert.match(text(tree), /Sort Play/);
      }
    } finally {
      for (const script of [...registry.getScripts()])
        runtime.unregisterScript(script.manifest.id);
      clearCommitListener("sideDrawer");
      globalThis.fetch = originalFetch;
      for (const [name, descriptor] of codecDescriptors)
        Object.defineProperty(nodeUtil, name, descriptor);
    }
    assert.equal(registry.getScripts().length, 0);
    assert.equal(registry.getSideDrawerItems().size, 0);
    assert.equal(registry.cleanupCallbacks.size, 0);
    assert.equal(registry.eventHandlers.size, 0);
    assert.equal(registry.extensionEventEmitters.size, 0);
    assert.equal(worklets.size, 0);
    assert.deepEqual(errors, []);
  });
}

test("Shuffle+ metadata projection preserves duplicate occurrence identity", () => {
  const rows = [
    {uri: uri(1), rowId: "first", sourceIndex: 2, addedAt: 100},
    {uri: uri(1), rowId: "second", sourceIndex: 7, addedAt: 200},
  ];
  const patch = {...rows[0], title: "Recovered", durationMs: 180000};
  assert.deepEqual(rows.map(row => applyRecoveredMetadata(row, patch)),
    rows.map(row => ({...row, title: "Recovered", durationMs: 180000})));
});
