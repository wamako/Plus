#!/usr/bin/env python3
"""Apply Wave 3 (Phase 3.4) patches to staged API-2 extension assets."""
from pathlib import Path
import json

MARKER = "/* w3-ja-kanji-fallback */"

# Curated compound + single-kanji lyric reading table aligned with JapaneseRomanizer.java
JA_LEXICON = [
    ("愛している", "aishiteiru"),
    ("愛してる", "aishiteru"),
    ("愛して", "aishite"),
    ("いつまでも", "itsumademo"),
    ("どこまでも", "dokomademo"),
    ("ありがとう", "arigatou"),
    ("有り難う", "arigatou"),
    ("さようなら", "sayounara"),
    ("世界中の", "sekaijuu no"),
    ("世界中", "sekaijuu"),
    ("大丈夫", "daijoubu"),
    ("大好き", "daisuki"),
    ("大嫌い", "daikirai"),
    ("思い出", "omoide"),
    ("想い出", "omoide"),
    ("心の中", "kokoro no naka"),
    ("夕焼け", "yuuyake"),
    ("三日月", "mikazuki"),
    ("夏休み", "natsuyasumi"),
    ("当たり前", "atarimae"),
    ("誕生日", "tanjoubi"),
    ("交差点", "kousaten"),
    ("こんばんは", "konbanwa"),
    ("こんにちは", "konnichiwa"),
    ("忘れない", "wasurenai"),
    ("忘れて", "wasurete"),
    ("忘れる", "wasureru"),
    ("信じてる", "shinjiteru"),
    ("信じて", "shinjite"),
    ("信じる", "shinjiru"),
    ("待ってる", "matteru"),
    ("待って", "matte"),
    ("見つけた", "mitsuketa"),
    ("見つけて", "mitsukete"),
    ("消えない", "kienai"),
    ("消えて", "kiete"),
    ("消える", "kieru"),
    ("変わらない", "kawaranai"),
    ("変わって", "kawatte"),
    ("変わる", "kawaru"),
    ("届かない", "todokanai"),
    ("届いて", "todoite"),
    ("抱きしめて", "dakishimete"),
    ("抱きしめる", "dakishimeru"),
    ("新しい", "atarashii"),
    ("知らない", "shiranai"),
    ("始まりの", "hajimari no"),
    ("始まり", "hajimari"),
    ("始まる", "hajimaru"),
    ("終わらない", "owaranai"),
    ("終わり", "owari"),
    ("終わる", "owaru"),
    ("一人きり", "hitorikiri"),
    ("二人きり", "futarikiri"),
    ("世界", "sekai"),
    ("夜空", "yozora"),
    ("星空", "hoshizora"),
    ("青空", "aozora"),
    ("朝日", "asahi"),
    ("太陽", "taiyou"),
    ("満月", "mangetsu"),
    ("時間", "jikan"),
    ("瞬間", "shunkan"),
    ("永遠", "eien"),
    ("運命", "unmei"),
    ("未来", "mirai"),
    ("過去", "kako"),
    ("現在", "genzai"),
    ("昨日", "kinou"),
    ("今日", "kyou"),
    ("明日", "ashita"),
    ("今夜", "konya"),
    ("毎日", "mainichi"),
    ("毎年", "maitoshi"),
    ("季節", "kisetsu"),
    ("春風", "harukaze"),
    ("冬空", "fuyuzora"),
    ("約束", "yakusoku"),
    ("記憶", "kioku"),
    ("秘密", "himitsu"),
    ("奇跡", "kiseki"),
    ("希望", "kibou"),
    ("孤独", "kodoku"),
    ("現実", "genjitsu"),
    ("真実", "shinjitsu"),
    ("感情", "kanjou"),
    ("鼓動", "kodou"),
    ("呼吸", "kokyuu"),
    ("体温", "taion"),
    ("言葉", "kotoba"),
    ("物語", "monogatari"),
    ("魔法", "mahou"),
    ("夢中", "muchuu"),
    ("透明", "toumei"),
    ("青春", "seishun"),
    ("後悔", "koukai"),
    ("涙色", "namidairo"),
    ("笑顔", "egao"),
    ("横顔", "yokogao"),
    ("気持ち", "kimochi"),
    ("幸せ", "shiawase"),
    ("悲しみ", "kanashimi"),
    ("喜び", "yorokobi"),
    ("優しさ", "yasashisa"),
    ("優しい", "yasashii"),
    ("強さ", "tsuyosa"),
    ("弱さ", "yowasa"),
    ("痛み", "itami"),
    ("痛い", "itai"),
    ("寂しい", "sabishii"),
    ("眩しい", "mabushii"),
    ("愛しい", "itoshii"),
    ("恋しい", "koishii"),
    ("懐かしい", "natsukashii"),
    ("本当", "hontou"),
    ("理由", "wake"),
    ("友達", "tomodachi"),
    ("仲間", "nakama"),
    ("恋人", "koibito"),
    ("彼女", "kanojo"),
    ("彼氏", "kareshi"),
    ("一人", "hitori"),
    ("二人", "futari"),
    ("みんな", "minna"),
    ("自分", "jibun"),
    ("誰か", "dareka"),
    ("何か", "nanika"),
    ("何度", "nando"),
    ("全部", "zenbu"),
    ("全て", "subete"),
    ("少し", "sukoshi"),
    ("もっと", "motto"),
    ("ずっと", "zutto"),
    ("きっと", "kitto"),
    ("突然", "totsuzen"),
    ("偶然", "guuzen"),
    ("花火", "hanabi"),
    ("桜色", "sakurairo"),
    ("天使", "tenshi"),
    ("悪魔", "akuma"),
    ("天気", "tenki"),
    ("夕方", "yuugata"),
    ("音楽", "ongaku"),
    ("電車", "densha"),
    ("信号", "shingou"),
    ("景色", "keshiki"),
    ("風景", "fuukei"),
    ("東京", "toukyou"),
    ("日本", "nihon"),
    ("あなた", "anata"),
    ("貴方", "anata"),
    ("待つ", "matsu"),
    ("笑って", "waratte"),
    ("笑う", "warau"),
    ("泣いて", "naite"),
    ("泣く", "naku"),
    ("走って", "hashitte"),
    ("走る", "hashiru"),
    ("歩いて", "aruite"),
    ("歩く", "aruku"),
    ("探して", "sagashite"),
    ("探す", "sagasu"),
    ("届く", "todoku"),
    ("輝く", "kagayaku"),
    ("輝いて", "kagayaite"),
    ("光る", "hikaru"),
    ("好き", "suki"),
    ("嫌い", "kirai"),
    ("古い", "furui"),
    ("高い", "takai"),
    ("遠い", "tooi"),
    ("近い", "chikai"),
    ("深い", "fukai"),
    ("強い", "tsuyoi"),
    ("弱い", "yowai"),
    ("白い", "shiroi"),
    ("黒い", "kuroi"),
    ("赤い", "akai"),
    ("青い", "aoi"),
    ("黄色", "kiiro"),
    ("生まれる", "umareru"),
    ("生きる", "ikiru"),
    ("生きて", "ikite"),
    ("死ぬ", "shinu"),
    ("思う", "omou"),
    ("思って", "omotte"),
    ("想う", "omou"),
    ("願う", "negau"),
    ("願い", "negai"),
    ("祈り", "inori"),
    ("祈る", "inoru"),
    ("叫ぶ", "sakebu"),
    ("歌う", "utau"),
    ("踊る", "odoru"),
    ("会いたい", "aitai"),
    ("会える", "aeru"),
    ("会う", "au"),
    ("見る", "miru"),
    ("見て", "mite"),
    ("聞く", "kiku"),
    ("聴く", "kiku"),
    ("知る", "shiru"),
    ("分かる", "wakaru"),
    ("行く", "iku"),
    ("来る", "kuru"),
    ("帰る", "kaeru"),
    ("帰ろう", "kaerou"),
    ("飛ぶ", "tobu"),
    ("落ちる", "ochiru"),
    ("咲く", "saku"),
    ("散る", "chiru"),
    ("眠る", "nemuru"),
    ("覚める", "sameru"),
    ("起きる", "okiru"),
    ("心", "kokoro"),
    ("涙", "namida"),
    ("嘘", "uso"),
    ("翼", "tsubasa"),
    ("光", "hikari"),
    ("闇", "yami"),
    ("星", "hoshi"),
    ("月", "tsuki"),
    ("空", "sora"),
    ("雲", "kumo"),
    ("風", "kaze"),
    ("雨", "ame"),
    ("雪", "yuki"),
    ("虹", "niji"),
    ("雷", "kaminari"),
    ("花", "hana"),
    ("桜", "sakura"),
    ("海", "umi"),
    ("波", "nami"),
    ("山", "yama"),
    ("川", "kawa"),
    ("森", "mori"),
    ("春", "haru"),
    ("夏", "natsu"),
    ("秋", "aki"),
    ("冬", "fuyu"),
    ("朝", "asa"),
    ("昼", "hiru"),
    ("夜", "yoru"),
    ("今", "ima"),
    ("昔", "mukashi"),
    ("愛", "ai"),
    ("恋", "koi"),
    ("夢", "yume"),
    ("歌", "uta"),
    ("声", "koe"),
    ("音", "oto"),
    ("色", "iro"),
    ("影", "kage"),
    ("傷", "kizu"),
    ("道", "michi"),
    ("町", "machi"),
    ("街", "machi"),
    ("扉", "tobira"),
    ("鍵", "kagi"),
    ("窓", "mado"),
    ("部屋", "heya"),
    ("家", "ie"),
    ("駅", "eki"),
    ("私", "watashi"),
    ("僕", "boku"),
    ("俺", "ore"),
    ("君", "kimi"),
    ("誰", "dare"),
    ("何", "nani"),
    ("手", "te"),
    ("目", "me"),
    ("瞳", "hitomi"),
    ("唇", "kuchibiru"),
    ("胸", "mune"),
    ("背中", "senaka"),
    ("肩", "kata"),
    ("指", "yubi"),
    ("髪", "kami"),
    ("顔", "kao"),
    ("一", "ichi"),
    ("二", "ni"),
    ("三", "san"),
    ("四", "yon"),
    ("五", "go"),
    ("六", "roku"),
    ("七", "nana"),
    ("八", "hachi"),
    ("九", "kyuu"),
    ("十", "juu"),
    ("百", "hyaku"),
    ("千", "sen"),
    ("万", "man"),
    ("年", "toshi"),
    ("日", "hi"),
    ("前", "mae"),
    ("後", "ato"),
    ("上", "ue"),
    ("下", "shita"),
    ("中", "naka"),
    ("外", "soto"),
    ("隣", "tonari"),
]

TARGET_JA_LINE = '  if (code === "ja") return /[\\u3400-\\u4dbf\\u4e00-\\u9fff\\uf900-\\ufaff\\u{20000}-\\u{323af}]/u.test(text) ? void 0 : (0, import_wanakana.toRomaji)(text);'


def _build_helper_js() -> str:
    # Sort longest surface first so compound matches win over single characters.
    ordered = sorted(JA_LEXICON, key=lambda kv: (-len(kv[0]), kv[0]))
    entries_json = json.dumps(ordered, ensure_ascii=False, separators=(",", ":"))
    return (
        f"{MARKER}\n"
        f"var __w3JaLexicon = {entries_json};\n"
        "function __w3JaRomanize(text, toRomaji) {\n"
        "  if (!/[\\u3400-\\u4dbf\\u4e00-\\u9fff\\uf900-\\ufaff\\u{20000}-\\u{323af}]/u.test(text)) {\n"
        "    return toRomaji(text);\n"
        "  }\n"
        "  var out = \"\";\n"
        "  var i = 0;\n"
        "  while (i < text.length) {\n"
        "    var matched = null;\n"
        "    for (var j = 0; j < __w3JaLexicon.length; j++) {\n"
        "      var entry = __w3JaLexicon[j];\n"
        "      if (text.startsWith(entry[0], i)) {\n"
        "        matched = entry;\n"
        "        break;\n"
        "      }\n"
        "    }\n"
        "    if (matched) {\n"
        "      if (out.length > 0 && !/[\\s(]$/.test(out)) out += \" \";\n"
        "      out += matched[1] + \" \";\n"
        "      i += matched[0].length;\n"
        "    } else {\n"
        "      var kanaStart = i;\n"
        "      while (i < text.length) {\n"
        "        var ch = text[i];\n"
        "        var isKanji = (ch >= \"\\u3400\" && ch <= \"\\u4dbf\") || (ch >= \"\\u4e00\" && ch <= \"\\u9fff\") || (ch >= \"\\uf900\" && ch <= \"\\ufaff\");\n"
        "        if (isKanji) break;\n"
        "        i++;\n"
        "      }\n"
        "      if (i > kanaStart) {\n"
        "        out += toRomaji(text.slice(kanaStart, i));\n"
        "      } else {\n"
        "        if (out.length > 0 && !/[\\s(]$/.test(out)) out += \" \";\n"
        "        out += text[i] + \" \";\n"
        "        i++;\n"
        "      }\n"
        "    }\n"
        "  }\n"
        "  var cleaned = out.replace(/\\s+/g, \" \").replace(/\\s+([,.)!?])/g, \"$1\").trim();\n"
        "  return /[A-Za-z]/.test(cleaned) ? cleaned : void 0;\n"
        "}\n"
    )


def patch_beautiful_lyrics_bundle(bundle_js: Path) -> bool:
    """Patches beautiful-lyrics/index.js idempotently to romanize Kanji lyric lines."""
    content = bundle_js.read_text(encoding="utf-8")
    if MARKER in content:
        return False
    anchor = "function localRomanization(text, language) {"
    if anchor not in content or TARGET_JA_LINE not in content:
        raise ValueError(f"Expected localRomanization anchors not found in {bundle_js}")
    content = content.replace(anchor, _build_helper_js() + anchor, 1)
    content = content.replace(
        TARGET_JA_LINE,
        '  if (code === "ja") return __w3JaRomanize(text, function(s) { return (0, import_wanakana.toRomaji)(s); });',
        1,
    )
    bundle_js.write_text(content, encoding="utf-8")
    return True


def apply(assets: Path) -> None:
    loader = assets / "nodejs" / "loader" / "script-loader.js"
    if loader.is_file():
        text = loader.read_text(encoding="utf-8")
        guard = "if (!entry.isDirectory() || entry.name.startsWith('.'))"
        if guard not in text:
            original = "if (!entry.isDirectory())"
            if original not in text:
                raise ValueError("Extension discovery guard missing")
            loader.write_text(text.replace(original, guard, 1), encoding="utf-8")
    patch_word_timing_api(assets / "nodejs" / "loader" / "script-api.js")
    patch_lyrics_provider_api(assets / "nodejs" / "loader")
    patch_scrollview_vertical_container(assets / "nodejs" / "ui" / "components.js")
    bundle_js = assets / "api2-extensions" / "beautiful-lyrics" / "index.js"
    if bundle_js.is_file():
        patch_beautiful_lyrics_bundle(bundle_js)

        patch_lyrics_song_menu(bundle_js)
        patch_extension_word_timing(bundle_js)
        patch_lyrics_accessible_actions(bundle_js)
        patch_track_source_selection(bundle_js)
        patch_lyrics_liked_write(bundle_js)
        patch_phase5_lyrics_controls(bundle_js)
        patch_local_wav_help_labels(bundle_js)
        patch_lyrics_sheet_backing(bundle_js)
        patch_lyrics_genius_long_press(bundle_js)
        patch_static_lyrics_scroll_container(bundle_js)
        patch_lyrics_sheet_stable_styles(bundle_js)


def patch_lyrics_sheet_backing(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    sheet = text.index("function LyricsSheet(")
    anchor = """      flex: 1,
      borderTopLeftRadius: cornerRadius,
      borderTopRightRadius: cornerRadius,
      overflow: "hidden"
    }, sheetStyle]"""
    # The shade behind the sheet is intentionally translucent. Give the moving
    # sheet its own opaque surface even when its animated artwork is absent.
    backing = anchor.replace("      flex: 1,", '      flex: 1,\n      backgroundColor: "#121212",')
    if backing in text[sheet:]:
        return
    if anchor not in text[sheet:]:
        raise ValueError("Beautiful Lyrics sheet backing anchor missing")
    bundle.write_text(text[:sheet] + text[sheet:].replace(anchor, backing, 1), encoding="utf-8")


def patch_local_wav_help_labels(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    if 'label: "Show local WAV instructions"' in text:
        return
    edits = {
        "Automatically generate lyrics": "Show local WAV instructions",
        "When a song only has line by line lyrics, start generating word synced lyrics a few seconds after it starts playing with the lyrics open.": "Show how to align a local WAV when a song has line-timed lyrics. Spotify audio is not used.",
        "Spotify audio input unavailable. Choose a local WAV or use Split Lyrics.": "Automatic alignment from Spotify audio is off. Choose a matching local WAV.",
    }
    for old, new in edits.items():
        text = replace_lyrics_anchor(text, old, new)
    bundle.write_text(text, encoding="utf-8")


def replace_lyrics_anchor(text: str, anchor: str, replacement: str) -> str:
    if anchor not in text:
        raise ValueError(f"Phase 5 lyrics bundle anchor missing: {anchor[:110]}")
    return text.replace(anchor, replacement, 1)


def patch_lyrics_provider_api(loader: Path) -> None:
    api = loader / "script-api.js"
    if api.is_file():
        text = api.read_text(encoding="utf-8")
        new_genius_api = """showGeniusLyrics: (track, lineText, longPress) => runtime.requestApi('lyrics.genius', {
                    uri: spotifyUri(track), title: track.title, artist: track.artist,
                    ...(typeof lineText === 'string' && lineText.trim() ? { lineText: lineText.trim() } : {}),
                    ...(longPress ? { longPress: true } : {})
                }),"""
        if "chooseLyricsSource:" not in text:
            text = replace_lyrics_anchor(text, "lookupWordTiming: (track, original) =>", f"""chooseLyricsSource: track => runtime.requestApi('lyrics.chooseSource', {{ uri: spotifyUri(track) }}),
                {new_genius_api}
                alignLocalLyrics: (track, source) => runtime.requestApi('lyrics.alignLocal', {{
                    uri: spotifyUri(track), durationMs: track.durationMs, source
                }}),
                cancelWordTiming: requestId => runtime.requestApi('lyrics.cancelTiming', {{ requestId }}),
                lookupWordTiming: (track, disableAi, source, requestId, retry, translationTarget) =>""")
            text = replace_lyrics_anchor(text, "title: track.title, artist: track.artist, album: track.album?.title, durationMs: track.durationMs, original",
                                         "id: track.id, title: track.title, artist: track.artist, album: track.album?.title, durationMs: track.durationMs, disableAi, source, requestId, retry, translationTarget")
            api.write_text(text, encoding="utf-8")
        else:
            old_genius_api = """showGeniusLyrics: track => runtime.requestApi('lyrics.genius', {
                    uri: spotifyUri(track), title: track.title, artist: track.artist
                }),"""
            if old_genius_api in text:
                text = text.replace(old_genius_api, new_genius_api, 1)
                api.write_text(text, encoding="utf-8")
    runtime = loader / "host-runtime.js"
    if runtime.is_file():
        text = runtime.read_text(encoding="utf-8")
        if "'lyrics.providerChanged'" not in text:
            text = replace_lyrics_anchor(text, "const spotifyEvents = new Set(['contextChanged'", "const spotifyEvents = new Set(['lyrics.providerChanged', 'lyrics.offsetChanged', 'contextChanged'")
            runtime.write_text(text, encoding="utf-8")


def patch_phase5_lyrics_controls(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    if "const [providerStatus, setProviderStatus]" in text:
        return
    swap = replace_lyrics_anchor
    text = swap(text, "  const [providerLyrics, setProviderLyrics]", """  const [providerStatus, setProviderStatus] = (0, import_react29.useState)("");
  const [lyricsOptionsUri, setLyricsOptionsUri] = (0, import_react29.useState)(null);
  const [highContrast, setHighContrast] = (0, import_react29.useState)(
    () => import_spotifyplus11.SpotifyPlus.Platform.Storage.get("lyrics.highContrast") === true
  );
  const [providerLyrics, setProviderLyrics]""")
    # Only the scrolling lyrics clock is adjusted. Player controls retain raw progress.
    text = swap(text, 'var LyricsView = ({\n  lyrics,', 'var LyricsView = ({\n  lyrics,\n  trackOffsetMs = 0,')
    text = swap(text, 'import_Animated5.usePlaybackClock)({\n    unit: "ms"',
                'import_Animated5.usePlaybackClock)({\n    unit: "ms", offset: trackOffsetMs')
    text = swap(text, 'lyrics_view_default, { lyrics: translated.lyrics,',
                'lyrics_view_default, { lyrics: translated.lyrics, trackOffsetMs: timingOffset?.uri === track?.uri ? timingOffset?.byOwner?.[providerLyrics?.timingOwner] ?? timingOffset?.ms ?? 0 : 0,')
    text = swap(text, 'SyncedLyricsView, { lyrics, playbackMs, ...props }',
                'SyncedLyricsView, { lyrics, playbackMs, trackOffsetMs, ...props }')
    text = swap(text, 'var ScrollingLyrics = ({\n  lyrics,\n  playbackMs,',
                'var ScrollingLyrics = ({\n  lyrics,\n  playbackMs,\n  trackOffsetMs,')
    text = swap(text, 'import_spotifyplus4.SpotifyPlus.Player.seek(startMs);',
                'import_spotifyplus4.SpotifyPlus.Player.seek(Math.max(0, Math.round(startMs) - trackOffsetMs));')
    text = swap(text, '\n  }, [dragging, momentum, seekRequest, onSeekInteraction]);',
                '\n  }, [dragging, momentum, seekRequest, onSeekInteraction, trackOffsetMs]);')
    revision = '  const [songRevision, setSongRevision] = (0, import_react29.useState)(0);'
    text = swap(text, revision, revision + """
  const [timingOffset, setTimingOffset] = (0, import_react29.useState)(null);
  const offsetRevision = (0, import_react29.useRef)(0);
  const pendingTiming = (0, import_react29.useRef)(null);
  const retryTiming = (0, import_react29.useRef)(false);
  const retryLyrics = (0, import_react29.useCallback)(() => {
    retryTiming.current = true;
    pendingTiming.current?.();
    setSongRevision(value => value + 1);
  }, []);""")
    text = swap(text, '      expectedTrackUri.current = event.uri ?? void 0;',
                """      pendingTiming.current?.();
      retryTiming.current = false;
      expectedTrackUri.current = event.uri ?? void 0;""")
    text = swap(text, """  const disableAi = displaySettings.disableAi;
  (0, import_react29.useEffect)(() => {
    let cancelled = false;
    const controller = createAbortController();""", """  const disableAi = displaySettings.disableAi;
  (0, import_react29.useEffect)(() => {
    let cancelled = false;
    const controller = createAbortController();
    const requestId = Date.now().toString(36) + "_" + Math.random().toString(36).slice(2);
    let inFlight = false;
    const cancel = () => {
      if (cancelled) return;
      cancelled = true;
      controller.abort();
      if (inFlight) void import_spotifyplus11.SpotifyPlus.cancelWordTiming(requestId).catch(() => {});
    };
    pendingTiming.current = cancel;""")
    text = swap(text, """    loadLyrics();
    return () => {
      cancelled = true;
      controller.abort();
    };""", """    loadLyrics();
    return () => {
      if (pendingTiming.current === cancel) pendingTiming.current = null;
      cancel();
    };""")
    text = swap(text, "      setProviderLyrics(void 0);", "      setProviderStatus(\"\");\n      setProviderLyrics(void 0);")
    start = text.index('        const response = await fetch(`https://spotifyplus-api.devon-shoutz.workers.dev/api/lyrics/${current3.id}')
    end = text.index('        const interludeDuration', start)
    text = text[:start] + """        const offsetVersion = offsetRevision.current;
        const retry = retryTiming.current;
        retryTiming.current = false;
        inFlight = true;
        const result = await import_spotifyplus11.SpotifyPlus.lookupWordTiming(current3, disableAi,
          import_spotifyplus11.SpotifyPlus.Platform.Storage.get("lyrics.source:" + current3.id), requestId, retry, target).catch(() => null);
        inFlight = false;
        if (cancelled || import_spotifyplus11.SpotifyPlus.Player.getCurrentTrack()?.uri !== current3.uri) return;
        if (offsetVersion === offsetRevision.current) setTimingOffset({ uri: current3.uri, ms: result?.offsetMs ?? 0 });
        if (result?.status) setProviderStatus(result.status);
        let raw = result?.lyrics;
        if (!raw && result?.status) throw new Error(result.status);
        if (!raw) throw new Error(!result || result.retryable
          ? "Lyrics could not load. Check your connection."
          : "Lyrics are unavailable for this song.");
""" + text[end:]
    text = swap(text, "if (providerLyrics && loadedLyrics) setGenerationSource(providerLyrics.trackId, loadedLyrics);",
                "if (providerLyrics?.sourceTiming === \"Line\" && providerLyrics.timingOwner !== \"imported\" && providerLyrics.timingOwner !== \"external\") setGenerationSource(providerLyrics.trackId, providerLyrics.raw); else sources.clear();")
    text = swap(text, "        if (lineOnlyLyrics && raw.Type", "        const sourceTiming = raw.Type;\n        if (lineOnlyLyrics && raw.Type")
    text = swap(text, "              OppositeAligned: group.OppositeAligned,\n              Text: group.Lead", """              OppositeAligned: group.OppositeAligned,
              TranslatedText: group.Lead.TranslatedText, TranslationLanguage: group.Lead.TranslationLanguage,
              RomanizedText: group.Lead.RomanizedText,
              Text: group.Lead""")
    text = swap(text, "          trackId: current3.id,\n          raw,", "          trackId: current3.id,\n          raw,\n          sourceTiming,\n          timingOwner: result?.timingOwner,\n          translationTarget: target,")
    text = swap(text, "  }, [providerLyrics, loadedLyrics]);", """  }, [providerLyrics, loadedLyrics]);
  (0, import_react29.useEffect)(() => {
    if ((providerLyrics?.timingOwner === "imported" || providerLyrics?.timingOwner === "external") && providerLyrics.translationTarget !== target &&
        providerLyrics.trackId === import_spotifyplus11.SpotifyPlus.Player.getCurrentTrack()?.id) {
      pendingTiming.current?.();
      setSongRevision(value => value + 1);
    }
  }, [providerLyrics, target]);""")
    text = swap(text, "  }, [songRevision, updateLiked, disableAi, lineOnlyLyrics]);", """  }, [songRevision, updateLiked, disableAi, lineOnlyLyrics]);
  (0, import_react29.useEffect)(() => {
    const events = import_spotifyplus11.SpotifyPlus.Events;
    const refresh = uri => {
      if (uri !== "*" && import_spotifyplus11.SpotifyPlus.Player.getCurrentTrack()?.uri !== uri) return;
      pendingTiming.current?.();
      setSongRevision(value => value + 1);
    };
    const adjust = change => {
      if (!change || change.uri !== import_spotifyplus11.SpotifyPlus.Player.getCurrentTrack()?.uri ||
          !Number.isInteger(change.offsetMs) || Math.abs(change.offsetMs) > 10000) return;
      offsetRevision.current++;
      const byOwner = {};
      for (const key of ["original", "lrclib", "lyricsplus", "local", "imported", "external"]) {
        const ms = change.byOwner?.[key];
        if (Number.isInteger(ms) && Math.abs(ms) <= 10000) byOwner[key] = ms;
      }
      setTimingOffset({ uri: change.uri, ms: change.offsetMs, byOwner });
    };
    events.on("lyrics.providerChanged", refresh);
    events.on("lyrics.offsetChanged", adjust);
    return () => {
      events.off("lyrics.providerChanged", refresh);
      events.off("lyrics.offsetChanged", adjust);
    };
  }, []);""")
    start = text.index("function startGeneration(trackId) {")
    end = text.index("\n}", start) + 2
    text = text[:start] + """function startGeneration(trackId) {
  if (!canGenerate(trackId)) return;
  const api = import_spotifyplus10.SpotifyPlus;
  const track = api.Player.getCurrentTrack();
  if (track?.id !== trackId) return;
  void api.alignLocalLyrics(track, sources.get(trackId)).then(ok => {
    if (!ok) api.toast("Could not open local audio alignment");
  }).catch(() => api.toast("Could not open local audio alignment"));
}""" + text[end:]
    start = text.index('  (0, import_react29.useEffect)(() => {\n    const trackId = track?.id;\n    if (lineOnlyLyrics || !autoGenerate2')
    end = text.index("  }, [autoGenerate2, track?.id, loadedLyrics, lineOnlyLyrics]);", start) + len("  }, [autoGenerate2, track?.id, loadedLyrics, lineOnlyLyrics]);")
    text = text[:start] + text[end:]
    start = text.index('          !generationLyrics && providerLyrics?.raw?.Source === "LRCLIB"')
    end = text.index('          songActionsUri && songActionsUri === track?.uri', start)
    text = text[:start] + """          track && (0, import_jsx_runtime13.jsx)(import_react30.Text, {
            onPress: () => setLyricsOptionsUri(lyricsOptionsUri === track.uri ? null : track.uri),
            accessibilityRole: "button", accessibilityLabel: "Lyrics options",
            style: { color: "#FFFFFF", paddingHorizontal: 24, paddingVertical: 8 },
            children: "Lyrics options" + (providerLyrics ? " · " + (lineOnlyLyrics || providerLyrics.sourceTiming === "Line"
              ? "Line timing" : providerLyrics.sourceTiming === "Syllable" ? "Word timing" : "Unsynced") + " · "
              + (providerLyrics.raw.Source || "Original lyrics") + (providerLyrics.raw.UpstreamSource ? " (" + providerLyrics.raw.UpstreamSource + ")" : "") : "")
          }),
          !lyrics && !loading && track && (0, import_jsx_runtime13.jsx)(import_react30.Text, {
            onPress: retryLyrics, accessibilityRole: "button", accessibilityLabel: "Retry loading lyrics",
            style: { color: "#FFFFFF", paddingHorizontal: 28, paddingVertical: 12, backgroundColor: "#333333" },
            children: "Retry lyrics"
          }),
          lyricsOptionsUri && lyricsOptionsUri === track?.uri
            ? (0, import_jsx_runtime13.jsxs)(import_react30.View, {
              style: { paddingHorizontal: 24, paddingBottom: 8, backgroundColor: highContrast ? "#0A0A0A" : void 0 },
              children: [
                providerStatus && (0, import_jsx_runtime13.jsx)(import_react30.Text, { style: { color: "#FFFFFF" }, children: providerStatus }),
                providerLyrics?.raw?.EnrichmentSource && (0, import_jsx_runtime13.jsx)(import_react30.Text, {
                  style: { color: "#FFFFFF" }, children: "Enrichment source · " + providerLyrics.raw.EnrichmentSource
                }),
                autoGenerate2 && providerLyrics?.sourceTiming === "Line" && providerLyrics.timingOwner !== "imported" && providerLyrics.timingOwner !== "external" && !lineOnlyLyrics &&
                  (0, import_jsx_runtime13.jsx)(import_react30.Text, { style: { color: "#FFFFFF" }, children: "Spotify audio input unavailable. Choose a local WAV or use Split Lyrics." }),
                ...[
                  ["Choose lyrics source", async () => {
                    try {
                      if (!await import_spotifyplus11.SpotifyPlus.chooseLyricsSource(track)) throw new Error();
                    } catch (_) { import_spotifyplus11.SpotifyPlus.toast("Could not open lyrics sources"); }
                  }],
                  ["Reload lyrics", retryLyrics],
                  ...(providerLyrics?.sourceTiming === "Line" && providerLyrics.timingOwner !== "imported" && providerLyrics.timingOwner !== "external" ? [["Align local WAV file", () => startGeneration(track.id)]] : []),
                  [lineOnlyLyrics ? "Use available word timing" : "Show line timing only", () => {
                    import_spotifyplus11.SpotifyPlus.Platform.Storage.set("lyrics.lineOnly", !lineOnlyLyrics);
                    setLineOnlyLyrics(!lineOnlyLyrics);
                  }],
                  [highContrast ? "Use artwork background" : "Use high-contrast background", () => {
                    import_spotifyplus11.SpotifyPlus.Platform.Storage.set("lyrics.highContrast", !highContrast);
                    setHighContrast(!highContrast);
                  }],
                  ["Song story and annotations · Genius", async () => {
                    try {
                      if (!await import_spotifyplus11.SpotifyPlus.showGeniusLyrics(track)) throw new Error();
                    } catch (_) { import_spotifyplus11.SpotifyPlus.toast("Could not open Genius"); }
                  }]
                ].map(([label, action]) => (0, import_jsx_runtime13.jsx)(import_react30.Text, {
                  onPress: action, accessibilityRole: "button", style: { color: "#FFFFFF", paddingVertical: 7 }, children: label
                }, label))
              ]
            }) : null,
""" + text[end:]
    start = text.index('                  [import_spotifyplus11.SpotifyPlus.Platform.Storage.get("lyrics.source:" + track.id)')
    end = text.index('                ].map(([label, action])', start)
    text = text[:start] + '                  ["Open song in Spotify", () => import_spotifyplus11.SpotifyPlus.Navigation.openSpotify(track.uri)]\n' + text[end:]
    text = swap(text, '        position: "relative"\n      }, children: [\n        /* @__PURE__ */ (0, import_jsx_runtime13.jsxs)(import_react30.View, { style: {\n          flex: 1,\n          flexDirection: landscape',
                '        position: "relative",\n        backgroundColor: highContrast ? "#0A0A0A" : void 0\n      }, children: [\n        /* @__PURE__ */ (0, import_jsx_runtime13.jsxs)(import_react30.View, { style: {\n          flex: 1,\n          flexDirection: landscape')
    text = swap(text, "    /* @__PURE__ */ (0, import_jsx_runtime13.jsx)(AnimatedBackground, { imageUrl: track?.album.image, style: {", "    !highContrast && !reducedMotion && (0, import_jsx_runtime13.jsx)(AnimatedBackground, { imageUrl: track?.album.image, style: {")
    text = swap(text, """}, children: error === "fetch failed" ? "Lyrics could not load. Check your connection and tap to retry." : error ?? "Lyrics unavailable" }),
              onPress: () => setSongRevision((value) => value + 1),
              accessibilityLabel: "Retry loading lyrics" })""", """}, children: error ?? "Lyrics unavailable" }),
              })""")
    text = swap(text, "  metadata.RomanizedText = localRomanization(metadata.Text, information.language);",
                "  metadata.RomanizedText ??= localRomanization(metadata.Text, information.language);")
    text = swap(text, "async function addTranslations(lyrics, target, signal) {\n  signal.throwIfAborted();\n  const result = cloneLyrics(lyrics);\n  const rows = leadRows(result).filter((row) => row.text.trim());\n  const uniqueLines = [...new Set(rows.map((row) => row.text.trim()))];\n",
                "async function addTranslations(lyrics, target, signal) {\n  signal.throwIfAborted();\n  const result = cloneLyrics(lyrics);\n  const rows = leadRows(result).filter((row) => row.text.trim());\n")
    # User-selected files can supply tagged translations but must never reach remote translation.
    text = swap(text, "useTranslation(lyrics, target);", 'useTranslation(lyrics, target, (providerLyrics?.timingOwner === "imported" || providerLyrics?.timingOwner === "external"));')
    text = swap(text, "function useTranslation(source, target) {", "function useTranslation(source, target, localOnly) {")
    text = swap(text, "void addTranslations(source, target, controller.signal)", "void addTranslations(source, target, controller.signal, localOnly)")
    text = swap(text, "}, [source, target, translation]);", "}, [source, target, translation, localOnly]);")
    text = swap(text, "async function addTranslations(lyrics, target, signal) {", "async function addTranslations(lyrics, target, signal, localOnly) {")
    text = swap(text, "  const results = await translateNative(uniqueLines, normalizedTarget, signal);", """  const hasProviderTranslation = row => (row.metadata.TranslatedText?.trim() || row.metadata.Translation?.length) &&
    row.metadata.TranslationLanguage && sameLanguage(row.metadata.TranslationLanguage, normalizedTarget);
  const uniqueLines = localOnly ? [] : [...new Set(rows.filter(row => !hasProviderTranslation(row)).map(row => row.text.trim()))];
  const results = uniqueLines.length ? await translateNative(uniqueLines, normalizedTarget, signal) : [];""")
    text = swap(text, "  if (uniqueLines.length && !translations.size) {", "  if (uniqueLines.length && !translations.size && !rows.some(hasProviderTranslation)) {")
    text = swap(text, "    const translated = translations.get(row.text.trim());\n    if (!translated) return;", """    const provider = hasProviderTranslation(row);
    if (localOnly && provider) return;
    if (provider && row.metadata.Translation?.length && !("Text" in row.metadata)) return;
    const translated = provider && row.metadata.TranslatedText ? { text: row.metadata.TranslatedText } : translations.get(row.text.trim());
    if (!translated) {
      delete row.metadata.TranslatedText;
      delete row.metadata.Translation;
      return;
    }""")
    text = swap(text, '    if ("Text" in row.metadata) row.metadata.RomanizedText = reading(row.text);',
                '    if ("Text" in row.metadata) row.metadata.RomanizedText ??= reading(row.text);')
    text = swap(text, "    if (row.syllables.length) {\n      if (source !==", "    if (row.syllables.length && !row.metadata.Pronunciation?.length) {\n      if (source !==")
    bundle.write_text(text, encoding="utf-8")


def patch_lyrics_song_menu(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    original = 'import_spotifyplus11.SpotifyPlus.toast("Could not open the song menu");'
    if original not in text:
        return
    start = text.rfind('\n  const openContextMenu = async () => {', 0, text.index(original))
    if start < 0:
        raise ValueError("Beautiful Lyrics menu anchor missing")
    declaration = '\n  const [songActionsUri, setSongActionsUri] = (0, import_react29.useState)(null);'
    text = text[:start] + declaration + text[start:]
    text = text.replace(original, 'setSongActionsUri(track.uri);', 1)
    anchor = 'children: header }) : header,'
    if anchor not in text:
        raise ValueError("Beautiful Lyrics header anchor missing")
    text = text.replace(anchor, anchor + """
          songActionsUri && songActionsUri === track?.uri ? (0, import_jsx_runtime13.jsx)(ChromeButton, {
            name: "heart", label: liked ? "Unlike song" : "Like song", filled: liked,
            onPress: () => { setSongActionsUri(null); void toggleLike(); }
          }) : null,""", 1)
    bundle.write_text(text, encoding="utf-8")

def patch_word_timing_api(path: Path) -> None:
    if not path.is_file():
        return
    text = path.read_text(encoding="utf-8")
    if "lookupWordTiming:" in text:
        return
    anchor = "            request: (name, payload = {}) => this.runtime.request(name, payload),"
    if anchor not in text:
        raise ValueError("Extension API anchor missing")
    text = text.replace(anchor, """            ...(scriptId === 'com.lenerd.beautifullyrics' ? {
                setLyricsTrackLiked: async (track, liked) => {
                    return runtime.requestApi('lyrics.setLiked', { uri: spotifyUri(track), liked });
                },
                lookupWordTiming: (track, original) => runtime.requestApi('lyrics.wordTiming', {
                    title: track.title, artist: track.artist, album: track.album?.title, durationMs: track.durationMs, original
                }),
            } : {}),
""" + anchor, 1)
    path.write_text(text, encoding="utf-8")


def patch_extension_word_timing(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    if "lookupWordTiming?.(current3, raw)" not in text:
        anchor = "        const raw = await response.json();\n        const interludeDuration"
        if anchor not in text:
            raise ValueError("Beautiful Lyrics fetch anchor missing")
        text = text.replace(anchor, """        let raw = await response.json();
        if (!cancelled && raw.Type === "Line") {
          try {
            raw = await import_spotifyplus11.SpotifyPlus.lookupWordTiming?.(current3, raw) ?? raw;
          } catch (_) {
          }
        }
        if (cancelled) return;
        const interludeDuration""", 1)
    if 'providerLyrics?.raw?.Source === "LRCLIB"' not in text:
        anchor = "}, children: error }) })"
        if anchor not in text:
            raise ValueError("Beautiful Lyrics retry anchor missing")
        text = text.replace(anchor, """}, children: error === "fetch failed" ? "Lyrics could not load. Check your connection and tap to retry." : error ?? "Lyrics unavailable" }),
              onPress: () => setSongRevision((value) => value + 1),
              accessibilityLabel: "Retry loading lyrics" })""", 1)
        header = 'children: header }) : header,'
        text = text.replace(header, header + """
          !generationLyrics && providerLyrics?.raw?.Source === "LRCLIB"
            ? (0, import_jsx_runtime13.jsx)(import_react30.Text, {
              style: { color: "#FFFFFF", paddingHorizontal: 24, paddingBottom: 6 },
              children: lineOnlyLyrics ? "Line display · Timing source: LRCLIB" : "Word timing: LRCLIB"
            }) : null,""", 1)
    bundle.write_text(text, encoding="utf-8")

def patch_lyrics_accessible_actions(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    if "const [lineOnlyLyrics, setLineOnlyLyrics]" in text:
        return
    anchor = "  const [providerLyrics, setProviderLyrics] = (0, import_react29.useState)();"
    if anchor not in text:
        raise ValueError("Beautiful Lyrics settings anchor missing")
    text = text.replace(anchor, """  const [lineOnlyLyrics, setLineOnlyLyrics] = (0, import_react29.useState)(
    () => import_spotifyplus11.SpotifyPlus.Platform.Storage.get("lyrics.lineOnly") === true
  );
""" + anchor, 1)
    anchor = "        const transformed = transformLyrics(raw, interludeDuration);"
    if anchor not in text:
        raise ValueError("Beautiful Lyrics transformation anchor missing")
    text = text.replace(anchor, """        if (lineOnlyLyrics && raw.Type === "Syllable") {
          raw = { ...raw, Type: "Line", Content: raw.Content.map(group => {
            if (!group.Lead) return group;
            return {
              Type: "Vocal", StartTime: group.Lead.StartTime, EndTime: group.Lead.EndTime,
              OppositeAligned: group.OppositeAligned,
              Text: group.Lead.Syllables.map(word => word.Text + (word.IsPartOfWord ? "" : " ")).join("").trim()
            };
          }) };
        }
""" + anchor, 1)
    text = text.replace("[songRevision, updateLiked, disableAi]);", "[songRevision, updateLiked, disableAi, lineOnlyLyrics]);", 1)
    text = text.replace("\n    if (!autoGenerate2 || !trackId ||", "\n    if (lineOnlyLyrics || !autoGenerate2 || !trackId ||", 1)
    text = text.replace("[autoGenerate2, track?.id, loadedLyrics]);", "[autoGenerate2, track?.id, loadedLyrics, lineOnlyLyrics]);", 1)
    text = text.replace("generationLyrics ? transformGeneration(generationLyrics) : loadedLyrics", 'generationLyrics && providerLyrics?.timingOwner !== "external" && !lineOnlyLyrics ? transformGeneration(generationLyrics) : loadedLyrics', 1)
    text = text.replace("[generationLyrics, loadedLyrics, transformGeneration]", "[generationLyrics, loadedLyrics, transformGeneration, lineOnlyLyrics, providerLyrics]", 1)
    anchor = """songActionsUri === track?.uri ? (0, import_jsx_runtime13.jsx)(ChromeButton, {
            name: "heart", label: liked ? "Unlike song" : "Like song", filled: liked,
            onPress: () => { setSongActionsUri(null); void toggleLike(); }
          }) : null,"""
    if anchor not in text:
        raise ValueError("Beautiful Lyrics fallback menu anchor missing")
    text = text.replace(anchor, """songActionsUri === track?.uri
            ? (0, import_jsx_runtime13.jsxs)(import_react30.View, {
              style: { paddingHorizontal: 24, paddingBottom: 8 },
              children: [
                (0, import_jsx_runtime13.jsx)(import_react30.Text, {
                  accessibilityRole: "button", onPress: toggleLike,
                  style: { color: "#FFFFFF", fontSize: 17, paddingVertical: 10 },
                  children: liked ? "Unlike song" : "Like song"
                }),
                ...[
                  ["Open song in Spotify", () => import_spotifyplus11.SpotifyPlus.Navigation.openSpotify(track.uri)],
                  ["Find song on Genius", () => import_spotifyplus11.SpotifyPlus.Navigation.openExternal(
                    "https://genius.com/search?q=" + encodeURIComponent(track.title + " " + track.artist)
                  )],
                  [lineOnlyLyrics ? "Use word timing when available" : "Show line timing only", () => {
                    import_spotifyplus11.SpotifyPlus.Platform.Storage.set("lyrics.lineOnly", !lineOnlyLyrics);
                    setLineOnlyLyrics(!lineOnlyLyrics);
                  }]
                ].map(([label, action]) => (0, import_jsx_runtime13.jsx)(import_react30.Text, {
                  onPress: action, accessibilityRole: "button", accessibilityLabel: label,
                  style: { color: "#FFFFFF", fontSize: 17, paddingVertical: 10 },
                  children: label
                }, label))
              ]
            }) : null,""", 1)
    bundle.write_text(text, encoding="utf-8")

def patch_track_source_selection(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    if "lyrics.source:" in text:
        return
    original = 'if (!cancelled && raw.Type === "Line") {'
    if original not in text:
        raise ValueError("Beautiful Lyrics provider selection anchor missing")
    text = text.replace(original, """if (!cancelled && raw.Type === "Line" &&
            import_spotifyplus11.SpotifyPlus.Platform.Storage.get("lyrics.source:" + current3.id) !== "default") {""", 1)
    anchor = '                  ["Open song in Spotify",'
    if anchor not in text:
        raise ValueError("Beautiful Lyrics menu source anchor missing")
    text = text.replace(anchor, """                  [import_spotifyplus11.SpotifyPlus.Platform.Storage.get("lyrics.source:" + track.id) === "default"
                    ? "Use preferred timing for this song" : "Use original lyrics for this song", () => {
                      const storage = import_spotifyplus11.SpotifyPlus.Platform.Storage;
                      const key = "lyrics.source:" + track.id;
                      if (storage.get(key) === "default") storage.remove(key);
                      else storage.set(key, "default");
                      setSongRevision(value => value + 1);
                    }],
""" + anchor, 1)
    bundle.write_text(text, encoding="utf-8")

def patch_lyrics_liked_write(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    start = text.index("\n  const toggleLike = ")
    stop = text.index("\n  };", start)
    if "await import_spotifyplus11.SpotifyPlus.setLyricsTrackLiked" in text[start:stop]:
        return
    text = text[:start] + """
  const toggleLike = async () => {
    if (!track || likedWritePending.current) return;
    likedWritePending.current = true;
    const requested = !likedRef.current;
    try {
      const confirmed = await import_spotifyplus11.SpotifyPlus.setLyricsTrackLiked(track, requested);
      if (import_spotifyplus11.SpotifyPlus.Player.getCurrentTrack()?.uri === track.uri) updateLiked(confirmed);
    } catch (error) {
      import_spotifyplus11.SpotifyPlus.toast(error.message || "Could not update Liked Songs");
    } finally {
      likedWritePending.current = false;
    }""" + text[stop:]
    anchor = "\n  const likedRef = (0, import_react29.useRef)(false);"
    if anchor not in text:
        raise ValueError("Beautiful Lyrics liked state anchor missing")
    text = text.replace(anchor, anchor + "\n  const likedWritePending = (0, import_react29.useRef)(false);", 1)
    bundle.write_text(text, encoding="utf-8")


def patch_lyrics_genius_long_press(bundle: Path) -> None:
    text = bundle.read_text(encoding="utf-8")
    if "sp_genius_longpress_line_v1" in text:
        return
    # 1. Wire onLongPressLine into ScrollingLyrics and pass down to ScrollingLine
    text = replace_lyrics_anchor(
        text,
        """  onInteractionStart,
  onInteractionEnd,
  onSeekInteraction
}) => {""",
        """  onInteractionStart,
  onInteractionEnd,
  onSeekInteraction,
  onLongPressLine
}) => {""",
    )
    text = replace_lyrics_anchor(
        text,
        "onSeekLine: seekToLine, onRevealControls }, index);",
        "onSeekLine: seekToLine, onRevealControls, onLongPressLine }, index);",
    )
    # 2. Wire Gesture.LongPress worklet into ScrollingLine's Gesture.Race
    text = replace_lyrics_anchor(
        text,
        """  onSeekLine,
  onRevealControls,
  viewportWidth
}) => {""",
        """  onSeekLine,
  onRevealControls,
  onLongPressLine,
  viewportWidth
}) => {""",
    )
    text = replace_lyrics_anchor(
        text,
        """  })()), [index, range, playbackMs, controlsShown, item.Type, onSeekLine, onRevealControls, pressed]);
  const gesture = (0, import_react15.useMemo)(() => import_Gesture2.Gesture.Race(pan, tap), [pan, tap]);""",
        """  })()), [index, range, playbackMs, controlsShown, item.Type, onSeekLine, onRevealControls, pressed]);
  const longPress = (0, import_react15.useMemo)(() => import_Gesture2.Gesture.LongPress().minDuration(500).maxDistance(16).onStart((() => {
    const _spotifyPlusWorkletLp = function worklet_longpress_line() {
      if (item.Type !== "Interlude" && onLongPressLine) {
        pressed.value = false;
        (0, import_Animated4.runOnJS)(onLongPressLine)(index);
      }
    };
    const _spotifyPlusClosureLp = {
      index,
      itemType: item.Type,
      hasLongPress: Boolean(onLongPressLine),
      onLongPressLine,
      pressed,
      runOnJS: {
        __spotifyPlusShareable: "workletGlobal",
        module: "spotifyplus/react/reanimated",
        name: "runOnJS"
      }
    };
    const _spotifyPlusCodeLp = "function worklet_longpress_line() {\\n  const {\\n    index,\\n    itemType,\\n    hasLongPress,\\n    onLongPressLine,\\n    pressed,\\n    runOnJS\\n  } = this.__closure;\\n  if (itemType !== 'Interlude' && hasLongPress) {\\n    pressed.value = false;\\n    runOnJS(onLongPressLine)(index);\\n  }\\n}";
    const _spotifyPlusHashLp = "sp_genius_longpress_line_v1";
    _spotifyPlusWorkletLp.__spotifyPlusWorklet = {
      version: 2,
      hash: _spotifyPlusHashLp,
      code: _spotifyPlusCodeLp,
      closure: _spotifyPlusClosureLp,
      location: "src/Lyrics/scrolling-lyrics.tsx:longpress",
      globals: {
        "runOnJS": "runOnJS"
      }
    };
    _spotifyPlusWorkletLp.__workletHash = _spotifyPlusHashLp;
    _spotifyPlusWorkletLp.__closure = _spotifyPlusClosureLp;
    _spotifyPlusWorkletLp.__initData = {
      code: _spotifyPlusCodeLp,
      location: "src/Lyrics/scrolling-lyrics.tsx:longpress",
      globals: {
        "runOnJS": "runOnJS"
      }
    };
    return _spotifyPlusWorkletLp;
  })()), [index, item.Type, onLongPressLine, pressed]);
  const gesture = (0, import_react15.useMemo)(() => import_Gesture2.Gesture.Race(pan, longPress, tap), [pan, longPress, tap]);""",
    )
    # 3. Wire onLongPressLine into StaticLyrics line Views
    text = replace_lyrics_anchor(
        text,
        """var StaticLyrics = ({
  lyrics,
  controlsOpacity,
  controlsHeight,
  onRevealControls,
  presentation
}) => {""",
        """var StaticLyrics = ({
  lyrics,
  controlsOpacity,
  controlsHeight,
  onRevealControls,
  onLongPressLine,
  presentation
}) => {""",
    )
    text = replace_lyrics_anchor(
        text,
        """      return /* @__PURE__ */ (0, import_jsx_runtime8.jsxs)(import_react18.View, { onPress: onRevealControls, style: {""",
        """      return /* @__PURE__ */ (0, import_jsx_runtime8.jsxs)(import_react18.View, { onPress: onRevealControls, onLongPress: () => onLongPressLine?.(index), style: {""",
    )
    # 4. Pass guarded onLongPressLine from app.tsx into lyrics_view_default
    text = replace_lyrics_anchor(
        text,
        "onInteractionStart: holdControls, onInteractionEnd: releaseControls, onSeekInteraction: seekInteraction }, `${track?.id}:${generationLyrics?.GenerationId ?? \"provider\"}`)",
        """onInteractionStart: holdControls, onInteractionEnd: releaseControls, onSeekInteraction: seekInteraction, onLongPressLine: (lineIndex) => {
                if (!track?.uri || !translated.lyrics || !Number.isInteger(lineIndex) || lineIndex < 0) return;
                const items = translated.lyrics.Type === "Static" ? translated.lyrics.Lines : translated.lyrics.Content;
                if (!Array.isArray(items) || lineIndex >= items.length) return;
                const row = items[lineIndex];
                if (!row || row.Type === "Interlude") return;
                let lineText = "";
                if (typeof row.Text === "string") lineText = row.Text;
                else if (row.Lead && Array.isArray(row.Lead.Syllables)) {
                  lineText = row.Lead.Syllables.map((s) => (s?.Text || "") + (s?.IsPartOfWord ? "" : " ")).join("").trim();
                } else if (typeof row.Lead?.Text === "string") lineText = row.Lead.Text;
                lineText = lineText.trim();
                if (!lineText) return;
                void import_spotifyplus11.SpotifyPlus.showGeniusLyrics(track, lineText, true).catch(() => {});
              } }, `${track?.id}:${generationLyrics?.GenerationId ?? "provider"}`)""",
    )
    bundle.write_text(text, encoding="utf-8")


def patch_scrollview_vertical_container(components_js: Path) -> bool:
    """Wrap vertical ScrollView children in a single column View so YogaScrollContainer stacks them instead of overlapping at y=0."""
    if not components_js.is_file():
        return False
    text = components_js.read_text(encoding="utf-8")
    patched = (
        '    const contentStyle = horizontal ? [{ flexDirection: "row" }, contentContainerStyle] : [{ flexDirection: "column", width: "100%" }, contentContainerStyle];\n'
        '    const content = react_1.default.createElement(exports.View, { style: contentStyle }, children);'
    )
    if patched in text:
        return False
    original = (
        '    const contentStyle = horizontal ? [{ flexDirection: "row" }, contentContainerStyle] : contentContainerStyle;\n'
        '    const content = contentStyle ? react_1.default.createElement(exports.View, { style: contentStyle }, children) : children;'
    )
    if original not in text:
        raise ValueError(f"ScrollView container anchor missing in {components_js}")
    components_js.write_text(text.replace(original, patched, 1), encoding="utf-8")
    return True


def patch_static_lyrics_scroll_container(bundle: Path) -> bool:
    """Give StaticLyrics ScrollView an explicit column contentContainerStyle so unsynced lines never stack at (0, 0)."""
    text = bundle.read_text(encoding="utf-8")
    marker = 'contentContainerStyle: {\n    width: "100%",\n    flexDirection: "column"\n  }, onScroll: (event) => {'
    if marker in text:
        return False
    static_idx = text.index("var StaticLyrics = (")
    anchor = (
        '  }, animatedProps: mask, onPress: onRevealControls, children: /* @__PURE__ */ (0, import_jsx_runtime8.jsxs)(import_react18.ScrollView, { style: {\n'
        '    flex: 1\n'
        '  }, onScroll: (event) => {'
    )
    replacement = (
        '  }, animatedProps: mask, onPress: onRevealControls, children: /* @__PURE__ */ (0, import_jsx_runtime8.jsxs)(import_react18.ScrollView, { style: {\n'
        '    flex: 1\n'
        '  }, contentContainerStyle: {\n'
        '    width: "100%",\n'
        '    flexDirection: "column"\n'
        '  }, onScroll: (event) => {'
    )
    if anchor not in text[static_idx:]:
        raise ValueError("StaticLyrics ScrollView anchor missing")
    bundle.write_text(text[:static_idx] + text[static_idx:].replace(anchor, replacement, 1), encoding="utf-8")
    return True


def patch_lyrics_sheet_stable_styles(bundle: Path) -> bool:
    """Memoize LyricsSheet worklet style/prop updaters so viewport re-renders do not tear down active translateY animations."""
    text = bundle.read_text(encoding="utf-8")
    sheet = text.index("function LyricsSheet(")
    tail = text[sheet:]
    if "const sheetStyle = (0, import_Animated10.useAnimatedStyle)((0, import_react31.useCallback)(" in tail:
        return False
    replacements = [
        (
            "  const rootProps = (0, import_Animated10.useAnimatedProps)((() => {",
            "  const rootProps = (0, import_Animated10.useAnimatedProps)((0, import_react31.useCallback)((() => {",
        ),
        (
            "    return _spotifyPlusWorklet8;\n  })());",
            "    return _spotifyPlusWorklet8;\n  })(), [headerHeight]));",
        ),
        (
            "  const sheetStyle = (0, import_Animated10.useAnimatedStyle)((() => {",
            "  const sheetStyle = (0, import_Animated10.useAnimatedStyle)((0, import_react31.useCallback)((() => {",
        ),
        (
            "    return _spotifyPlusWorklet9;\n  })());",
            "    return _spotifyPlusWorklet9;\n  })(), [offset]));",
        ),
        (
            "  const shadeStyle = (0, import_Animated10.useAnimatedStyle)((() => {",
            "  const shadeStyle = (0, import_Animated10.useAnimatedStyle)((0, import_react31.useCallback)((() => {",
        ),
        (
            "    return _spotifyPlusWorklet0;\n  })());",
            "    return _spotifyPlusWorklet0;\n  })(), [height, offset]));",
        ),
    ]
    for old, new in replacements:
        if old not in tail:
            raise ValueError(f"LyricsSheet animated style anchor missing: {old[:80]}")
        tail = tail.replace(old, new, 1)
    bundle.write_text(text[:sheet] + tail, encoding="utf-8")
    return True
