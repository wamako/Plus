#!/usr/bin/env python3
"""Regression checks for Wave 3 (Phase 3.4) Japanese Kanji romanization patch."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_wave3_updates
import prepare_api2

ROOT = Path(__file__).resolve().parents[1]
BUNDLE_JS = ROOT / "app/api2-assets/api2-extensions/beautiful-lyrics/index.js"
COMPONENTS_JS = ROOT / "app/api2-assets/nodejs/ui/components.js"
SCRIPT_VIEW_HOST = ROOT / "app/api2-generated/java/com/lenerd/spotifyplus/module/scripting/ScriptViewHost.java"


class Wave3AssetsTests(unittest.TestCase):
    def test_patch_is_idempotent_on_beautiful_lyrics_bundle(self):
        sample = (
            'function localRomanization(text, language) {\n'
            '  const code = languageCode(language).split("-")[0];\n'
            '  if (!supportsPronunciation(language)) return void 0;\n'
            '  if (code === "ja") return /[\\u3400-\\u4dbf\\u4e00-\\u9fff\\uf900-\\ufaff\\u{20000}-\\u{323af}]/u.test(text) ? void 0 : (0, import_wanakana.toRomaji)(text);\n'
            '  return text;\n'
            '}\n'
        )
        with tempfile.TemporaryDirectory() as tmp:
            bundle = Path(tmp) / "index.js"
            bundle.write_text(sample, encoding="utf-8")
            self.assertTrue(apply_wave3_updates.patch_beautiful_lyrics_bundle(bundle))
            first = bundle.read_text(encoding="utf-8")
            self.assertIn(apply_wave3_updates.MARKER, first)
            self.assertIn("__w3JaRomanize(text,", first)
            # Second pass must be a no-op
            self.assertFalse(apply_wave3_updates.patch_beautiful_lyrics_bundle(bundle))
            self.assertEqual(bundle.read_text(encoding="utf-8"), first)

    def test_staged_beautiful_lyrics_contains_ja_kanji_fallback_and_valid_js(self):
        self.assertTrue(BUNDLE_JS.is_file(), f"Missing {BUNDLE_JS}")
        content = BUNDLE_JS.read_text(encoding="utf-8")
        self.assertIn(apply_wave3_updates.MARKER, content)
        node = shutil.which("node")
        self.assertIsNotNone(node, "node must be on PATH to execute JS smoke check")
        # Extract the injected helper function and execute it against Kanji lyrics in Node
        marker_idx = content.index(apply_wave3_updates.MARKER)
        anchor_idx = content.index("function localRomanization(text, language)", marker_idx)
        helper_js = content[marker_idx:anchor_idx]
        script = (
            helper_js
            + "\nconst toRomajiMock = (s) => s.replace(/の/g, 'no').replace(/と/g, 'to').replace(/さくら/g, 'sakura');\n"
            + "const res = __w3JaRomanize('君の夜空と涙さくら', toRomajiMock);\n"
            + "if (!res || !res.includes('kimi') || !res.includes('yozora') || !res.includes('namida') || !res.includes('sakura')) {\n"
            + "  throw new Error('Unexpected romanization: ' + res);\n"
            + "}\n"
            + "if (__w3JaRomanize('龍龘齉', (x) => x) !== undefined) {\n"
            + "  throw new Error('Unmapped pure kanji must return undefined');\n"
            + "}\n"
        )
        proc = subprocess.run([node, "-e", script], capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stderr)

    def test_scrollview_and_static_lyrics_column_wrapper_patches_are_idempotent(self):
        comp_sample = (
            '    const HostComponent = horizontal ? NativeHorizontalScrollView : NativeScrollView;\n'
            '    const contentStyle = horizontal ? [{ flexDirection: "row" }, contentContainerStyle] : contentContainerStyle;\n'
            '    const content = contentStyle ? react_1.default.createElement(exports.View, { style: contentStyle }, children) : children;\n'
        )
        bundle_sample = (
            'var StaticLyrics = ({\n  lyrics\n}) => {\n'
            '  return (0, import_jsx_runtime8.jsx)(LyricsViewport, { style: {\n'
            '    flex: 1\n'
            '  }, animatedProps: mask, onPress: onRevealControls, children: /* @__PURE__ */ (0, import_jsx_runtime8.jsxs)(import_react18.ScrollView, { style: {\n'
            '    flex: 1\n'
            '  }, onScroll: (event) => {\n'
            '  } }) });\n'
            '};\n'
        )
        with tempfile.TemporaryDirectory() as tmp:
            comp = Path(tmp) / "components.js"
            comp.write_text(comp_sample, encoding="utf-8")
            self.assertTrue(apply_wave3_updates.patch_scrollview_vertical_container(comp))
            self.assertIn('flexDirection: "column", width: "100%"', comp.read_text(encoding="utf-8"))
            self.assertFalse(apply_wave3_updates.patch_scrollview_vertical_container(comp))

            bundle = Path(tmp) / "index.js"
            bundle.write_text(bundle_sample, encoding="utf-8")
            self.assertTrue(apply_wave3_updates.patch_static_lyrics_scroll_container(bundle))
            self.assertIn('contentContainerStyle: {\n    width: "100%",\n    flexDirection: "column"\n  }', bundle.read_text(encoding="utf-8"))
            self.assertFalse(apply_wave3_updates.patch_static_lyrics_scroll_container(bundle))

    def test_lyrics_sheet_stable_styles_and_worklet_canonicalization_are_idempotent(self):
        sheet_sample = (
            'function LyricsSheet({ onClosed }) {\n'
            '  const rootProps = (0, import_Animated10.useAnimatedProps)((() => {\n'
            '    return _spotifyPlusWorklet8;\n'
            '  })());\n'
            '  const sheetStyle = (0, import_Animated10.useAnimatedStyle)((() => {\n'
            '    return _spotifyPlusWorklet9;\n'
            '  })());\n'
            '  const shadeStyle = (0, import_Animated10.useAnimatedStyle)((() => {\n'
            '    return _spotifyPlusWorklet0;\n'
            '  })());\n'
            '}\n'
        )
        host_sample = (
            '    public boolean applyWorkletProperty(int nodeId, String property, Object value) {\n'
            '        RenderNode node = findNode(nodeId);\n'
            '        if (node == null || node.view == null || property == null || property.isEmpty()) return false;\n'
            '        return false;\n'
            '    }\n'
        )
        with tempfile.TemporaryDirectory() as tmp:
            bundle = Path(tmp) / "index.js"
            bundle.write_text(sheet_sample, encoding="utf-8")
            self.assertTrue(apply_wave3_updates.patch_lyrics_sheet_stable_styles(bundle))
            patched_sheet = bundle.read_text(encoding="utf-8")
            self.assertIn("useAnimatedStyle)((0, import_react31.useCallback)((() => {", patched_sheet)
            self.assertIn("})(), [offset]));", patched_sheet)
            self.assertIn("})(), [headerHeight]));", patched_sheet)
            self.assertIn("})(), [height, offset]));", patched_sheet)
            self.assertFalse(apply_wave3_updates.patch_lyrics_sheet_stable_styles(bundle))

            host = Path(tmp) / "ScriptViewHost.java"
            host.write_text(host_sample, encoding="utf-8")
            prepare_api2.patch_worklet_property_canonicalization(host)
            first = host.read_text(encoding="utf-8")
            self.assertIn('case "translateY": return "translationY";', first)
            self.assertIn('property = canonicalWorkletProperty(property);', first)
            prepare_api2.patch_worklet_property_canonicalization(host)
            self.assertEqual(host.read_text(encoding="utf-8"), first)

    def test_staged_assets_and_host_have_scrollview_and_worklet_fixes(self):
        self.assertIn('flexDirection: "column", width: "100%"', COMPONENTS_JS.read_text(encoding="utf-8"))
        bundle = BUNDLE_JS.read_text(encoding="utf-8")
        self.assertIn('contentContainerStyle: {\n    width: "100%",\n    flexDirection: "column"\n  }', bundle)
        self.assertIn("useAnimatedStyle)((0, import_react31.useCallback)((() => {", bundle)
        host = SCRIPT_VIEW_HOST.read_text(encoding="utf-8")
        self.assertIn("canonicalWorkletProperty(property);", host)
        node = shutil.which("node")
        self.assertIsNotNone(node)
        for js_file in (COMPONENTS_JS, BUNDLE_JS):
            check = subprocess.run([node, "--check", str(js_file)], capture_output=True, text=True)
            self.assertEqual(check.returncode, 0, check.stderr)


if __name__ == "__main__":
    unittest.main()
