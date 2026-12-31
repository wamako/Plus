"""Verify Wave 2 patches, bundled Play Next, local-suite assets, and backup/storage routing invariants."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest

import apply_wave2_updates
import apply_unified_settings
import prepare_api2

ROOT = Path(__file__).resolve().parents[1]


class Wave2AssetTests(unittest.TestCase):
    def test_apply_wave2_updates_is_idempotent_on_api2_source(self):
        src = ROOT / "app/api2-source"
        if not src.exists():
            self.skipTest("app/api2-source not unpacked")
        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp) / "api2-source"
            for rel in (
                "app/src/main/java/com/lenerd/spotifyplus/module/hooks/StorageHook.java",
                "app/src/main/java/com/lenerd/spotifyplus/module/hooks/SleepTimerHook.java",
                "app/src/main/java/com/lenerd/spotifyplus/module/scripting/SpotifyServices.java",
                "app/src/main/java/com/lenerd/spotifyplus/module/symbols/PageSymbols.java",
                "app/src/main/java/com/lenerd/spotifyplus/module/hooks/PageUITargets.java",
                "app/src/main/assets/nodejs-src/loader/script-loader.ts",
                "scripts/settings/src/app.tsx",
            ):
                dst = copy / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src / rel, dst)
            apply_wave2_updates.apply(copy)
            first = {
                rel: (copy / rel).read_text(encoding="utf-8")
                for rel in (
                    "app/src/main/java/com/lenerd/spotifyplus/module/hooks/StorageHook.java",
                    "app/src/main/java/com/lenerd/spotifyplus/module/hooks/SleepTimerHook.java",
                    "app/src/main/java/com/lenerd/spotifyplus/module/scripting/SpotifyServices.java",
                    "app/src/main/assets/nodejs-src/loader/script-loader.ts",
                    "scripts/settings/src/app.tsx",
                )
            }
            apply_wave2_updates.apply(copy)
            for rel, expected in first.items():
                self.assertEqual((copy / rel).read_text(encoding="utf-8"), expected)
            self.assertTrue((copy / "scripts/settings/src/backup-page.tsx").is_file())
            self.assertIn("com.wamako.suite", first["app/src/main/java/com/lenerd/spotifyplus/module/hooks/StorageHook.java"])
            self.assertIn("StorageBackupHelper", first["app/src/main/java/com/lenerd/spotifyplus/module/hooks/StorageHook.java"])
            self.assertIn("trackNativeDuration", first["app/src/main/java/com/lenerd/spotifyplus/module/hooks/SleepTimerHook.java"])
            self.assertIn("findClientField", first["app/src/main/java/com/lenerd/spotifyplus/module/scripting/SpotifyServices.java"])
            self.assertIn("Skipping duplicate script", first["app/src/main/assets/nodejs-src/loader/script-loader.ts"])
            self.assertIn("Replacing older duplicate script", first["app/src/main/assets/nodejs-src/loader/script-loader.ts"])
            self.assertIn("compareScriptVersions", first["app/src/main/assets/nodejs-src/loader/script-loader.ts"])
            self.assertIn("BackupPage", first["scripts/settings/src/app.tsx"])

    def test_unified_settings_patch_is_idempotent(self):
        src = ROOT / "app/api2-source"
        if not src.exists():
            self.skipTest("app/api2-source not unpacked")
        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp)
            settings = "scripts/settings/src/"
            hook = "app/src/main/java/com/lenerd/spotifyplus/module/hooks/StorageHook.java"
            files = [settings + name for name in ("app.tsx", "settings-components.tsx", "backup-page.tsx", "theme-page.tsx")] + [hook]
            for rel in files:
                dst = copy / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src / rel, dst)
            apply_unified_settings.apply(copy)
            generated = files + [settings + "unified-settings.tsx", settings + "settings-palette.ts"]
            first = {rel: (copy / rel).read_bytes() for rel in generated}
            apply_unified_settings.apply(copy)
            for rel in generated:
                self.assertEqual(first[rel], (copy / rel).read_bytes(), rel)
            self.assertIn(b"NATIVE_CHILD_APP", first[settings + "app.tsx"])
            self.assertIn(b"@unified/native-child", first[settings + "app.tsx"])
            for name in ("app.tsx", "settings-components.tsx", "theme-page.tsx", "backup-page.tsx"):
                self.assertIn(b'tag="plus:card"', first[settings + name], name)
            self.assertIn(b'plus:switch:on', first[settings + "settings-components.tsx"])
            self.assertIn(b'plus:switch:off', first[settings + "settings-components.tsx"])
            self.assertIn(b'plus:card:switch:on', first[settings + "app.tsx"])
            self.assertIn(b'plus:card:switch:off', first[settings + "app.tsx"])
            controls = first[settings + "settings-components.tsx"]
            self.assertNotIn(b'plus:card', controls.split(b'const SmallButton =')[1].split(b'const OptionRow =')[0].split(b');', 1)[0])
            self.assertIn(b'backgroundColor: draft.colors.background', first[settings + "theme-page.tsx"])
            self.assertNotIn(b"SETTINGS_GROUPS:", first[settings + "app.tsx"])
            self.assertIn(b"com.lenerd.settings", first[hook])
            self.assertIn(b"@unified/", first[hook])

    def test_marketplace_glass_patch_is_idempotent(self):
        source = ROOT / "app/api2-source/scripts/marketplace/src/app.tsx"
        if not source.exists():
            self.skipTest("Marketplace not unpacked")
        with tempfile.TemporaryDirectory() as tmp:
            app = Path(tmp) / "app.tsx"
            shutil.copy2(source, app)
            apply_unified_settings.patch_marketplace(app)
            first = app.read_bytes()
            apply_unified_settings.patch_marketplace(app)
            self.assertEqual(first, app.read_bytes())
            self.assertEqual(first.count(b'tag="plus:page"'), 5)
            self.assertIn(b'tag="plus:header"', first)
            self.assertIn(b'tag="plus:card"', first)

    def test_bundled_playnext_and_local_suite_assets_if_prepared(self):
        ext_root = ROOT / "app/api2-assets/api2-extensions"
        if not ext_root.exists():
            self.skipTest("api2-assets not prepared yet")
        pn = ext_root / "play-next"
        pn_manifest = json.loads((pn / "manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(pn_manifest["id"], "com.lenerd.playnext")
        self.assertEqual(pn_manifest["api"], 2)
        self.assertTrue((pn / pn_manifest["main"]).is_file())
        self.assertTrue((pn / "assets/list-start.svg").is_file())

        expected_suite = {
            "com.wamako.listeningstats",
            "com.wamako.sortplay",
            "com.wamako.genres",
            "com.wamako.playlistplus",
            "com.wamako.bookmarksplus",
            "com.wamako.shuffleplus",
        }
        suite_dir = ext_root / "local-suite"
        found = {p.name for p in suite_dir.iterdir() if p.is_dir()}
        self.assertEqual(found, expected_suite)
        for ext_id in expected_suite:
            m = json.loads((suite_dir / ext_id / "manifest.json").read_text(encoding="utf-8"))
            self.assertEqual(m["id"], ext_id)
            self.assertEqual(m["api"], 2)
            self.assertTrue((suite_dir / ext_id / m["main"]).is_file())

    def test_prepare_api2_patches_spotify_native_bridge_dispatch_idempotently(self):
        with tempfile.TemporaryDirectory() as tmp:
            bridge = Path(tmp) / "SpotifyNativeBridge.java"
            source_bridge = ROOT / "app/api2-source/app/src/main/java/com/lenerd/spotifyplus/module/scripting/SpotifyNativeBridge.java"
            if source_bridge.is_file():
                shutil.copy2(source_bridge, bridge)
            else:
                bridge.write_text(
                    'public class SpotifyNativeBridge {\n'
                    '    public void requestNativeApi(String operation) {\n'
                    '            apiExecutor.execute(() -> {\n'
                    '                if (future.isDone()) return;\n'
                    '            });\n'
                    '    }\n'
                    '    private final java.util.concurrent.ExecutorService apiExecutor = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.ArrayBlockingQueue<>(64), runnable -> new Thread(runnable, "SpotifyPlus-API"));\n'
                    '    public void handleIpc(String operation) {\n'
                    '            apiExecutor.execute(() -> {\n'
                    '                try {\n'
                    '                    if (android.os.SystemClock.elapsedRealtime() - queuedAt > 25000) throw new IllegalStateException("Spotify API request expired before execution");\n'
                    '                } catch (Throwable t) {}\n'
                    '            });\n'
                    '    }\n'
                    '}\n',
                    encoding="utf-8",
                )
            prepare_api2.patch_native_api_dispatch(bridge)
            first = bridge.read_text(encoding="utf-8")
            self.assertIn("NativeApiDispatch apiDispatch = new com.lenerd46.spotifyplus.api2.NativeApiDispatch(apiExecutor);", first)
            self.assertEqual(first.count("apiDispatch.execute(operation, snapshot, () -> {"), 1)
            self.assertEqual(first.count("apiDispatch.execute(operation, arguments, () -> {"), 1)
            self.assertNotIn("apiExecutor.execute(", first)
            prepare_api2.patch_native_api_dispatch(bridge)
            self.assertEqual(bridge.read_text(encoding="utf-8"), first)

            bad = Path(tmp) / "BadBridge.java"
            bad.write_text("public class SpotifyNativeBridge {}\n", encoding="utf-8")
            with self.assertRaises(RuntimeError):
                prepare_api2.patch_native_api_dispatch(bad)

    def test_theme_hook_v8_patch_is_idempotent(self):
        rel = "app/src/main/java/com/lenerd/spotifyplus/module/hooks/ThemeHook.java"
        src = ROOT / "app/api2-source" / rel
        if not src.is_file():
            self.skipTest("app/api2-source ThemeHook.java not unpacked")
        with tempfile.TemporaryDirectory() as tmp:
            copy_root = Path(tmp)
            copy = copy_root / rel
            copy.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, copy)
            apply_unified_settings.patch_api2_theme_hooks(copy_root)
            first = copy.read_text(encoding="utf-8")
            apply_unified_settings.patch_api2_theme_hooks(copy_root)
            self.assertEqual(copy.read_text(encoding="utf-8"), first)
            self.assertIn("UNIFIED_THEME_SYNC_V8", first)
            self.assertIn("UNIFIED_THEME_SYNC_V9", first)
            self.assertIn("UNIFIED_THEME_SYNC_V10", first)
            self.assertIn("UNIFIED_THEME_SYNC_V11", first)
            self.assertIn("ensureUnpinnedOnAccent", first)
            self.assertIn("commitConfiguration", first)
            self.assertIn("committedRevision", first)
            self.assertIn("syncFromUnifiedStore", first)
            self.assertIn("atomicFileWriter(instance.configurationFile)", first)
            self.assertIn("final Palette committedPalette = next;", first)
            self.assertLess(first.index("commitConfiguration"), first.index("instance.saved = committedPalette;"))
            self.assertLess(first.index("commitConfiguration"), first.index("UnifiedThemeStore.writeToPrefs("))
            self.assertIn("mergeOverrides(generated, overrideSlots)", first)
            self.assertIn("mergeOverrides(merged, overrideSlots)", first)
            self.assertIn("isArtworkGlassActive()", first)
            self.assertIn("refreshForAppearance()", first)
            self.assertIn('active.color("background"), active.color("surface"), active.color("accent")', first)
            self.assertIn('color("background"), color("surface"), color("accent")', first)

    def test_generated_theme_page_component_focus_and_actions(self):
        import subprocess
        test_file = ROOT / "tools/test_theme_page_component.mjs"
        if not (ROOT / "app/api2-source/scripts/settings/src/theme-page.tsx").is_file():
            self.skipTest("app/api2-source settings not unpacked")
        proc = subprocess.run(
            ["node", "--test", str(test_file)],
            cwd=ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)

    def test_settings_palette_contrast_and_on_accent_pinning(self):
        import subprocess
        script = """
import assert from 'node:assert/strict';
import {
  contrastRatio, compositeOver, readableForeground, ensureReadableText,
  applyCompleteControlColorEdit, unpinOnAccent, clearPinnedOverrides,
  baselineGeneratorInputs, revertGeneratorInputs, deriveThemeNotices,
  focusIndicatorColors, isThemeDraftDirty
} from './tools/backports/unified-settings/settings-palette.ts';
import { generateTheme } from './tools/backports/unified-settings/theme-generator.ts';

assert.ok(Math.abs(contrastRatio('#07170E', '#402060') - 1.40) < 0.02);
assert.ok(Math.abs(contrastRatio('#FFFFFF', '#402060') - 13.18) < 0.02);
assert.ok(Math.abs(contrastRatio('#402060', '#141B1B') - 1.33) < 0.02);
assert.ok(Math.abs(contrastRatio('#402060', '#000000') - 1.59) < 0.02);
assert.equal(readableForeground('#402060'), '#FFFFFF');
assert.equal(readableForeground('#1ED760'), '#07170E');
assert.ok(contrastRatio(ensureReadableText('#402060', '#141B1B', 4.5), '#141B1B') >= 4.5);
assert.ok(contrastRatio(ensureReadableText('#402060', '#000000', 4.5), '#000000') >= 4.5);

for (const accent of ['#402060', '#1ED760', '#FFBD4A', '#0044AA', '#E62021', '#777777', '#757575', '#FFFFFF', '#000000']) {
  for (const bg of ['#141B1B', '#000000']) {
    assert.ok(contrastRatio(readableForeground(accent), accent) >= 4.5, accent);
    const pressed = compositeOver(accent, 0.82, bg);
    assert.ok(contrastRatio(readableForeground(pressed), pressed) >= 4.5, accent + ' pressed');
    assert.ok(contrastRatio(ensureReadableText(accent, bg, 4.5), bg) >= 4.5, accent + ' notice');
  }
}

// Dual-ring focus indicator contrast across button fills (rest + pressed) and theme/AMOLED backgrounds.
for (const fill of ['#1ED760', '#FFE959', '#FFFFFF', '#402060', '#202B27', '#2A4136', '#000000', '#757575']) {
  for (const bg of ['#141B1B', '#000000', '#202B27', '#102030']) {
    const rest = focusIndicatorColors(fill, bg, '#F5F7F5');
    assert.ok(contrastRatio(rest.outerRing, bg) >= 4.5, `outer ${fill} over ${bg}`);
    assert.ok(contrastRatio(rest.innerRing, fill) >= 4.5, `inner ${fill} over ${bg}`);
    const pressedFill = compositeOver(fill, 0.82, bg);
    const pressed = focusIndicatorColors(pressedFill, bg, '#F5F7F5');
    assert.ok(contrastRatio(pressed.outerRing, bg) >= 4.5, `outer pressed ${fill} over ${bg}`);
    assert.ok(contrastRatio(pressed.innerRing, pressedFill) >= 4.5, `inner pressed ${fill} over ${bg}`);
  }
}

const saved = {
  enabled: false, autoTheme: false, autoThemeFade: false, artworkBlend: 0.35,
  seedColor: '#224488', generatorStyle: 'dark', manualOverrides: false, overrideSlots: {},
  colors: { accent: '#1ED760', onAccent: '#0A0C0E', surface: '#202B27' },
};
assert.equal(isThemeDraftDirty(saved, saved), false);
const d1 = applyCompleteControlColorEdit(saved, 'accent', '#402060');
assert.equal(d1.colors.onAccent, '#FFFFFF');
assert.equal(d1.overrideSlots.onAccent, undefined);
assert.equal(isThemeDraftDirty(d1, saved), true);

const d2 = applyCompleteControlColorEdit(d1, 'onAccent', '#201030');
assert.equal(d2.overrideSlots.onAccent, '#201030');
const d3 = applyCompleteControlColorEdit(d2, 'accent', '#402060');
assert.equal(d3.colors.onAccent, '#201030');
assert.equal(d3.overrideSlots.onAccent, '#201030');

const d4 = unpinOnAccent(d3);
assert.equal(d4.overrideSlots.onAccent, undefined);
assert.equal(d4.colors.onAccent, '#FFFFFF');
assert.equal(d4.manualOverrides, true);

// Auto off: pin 1:1 #1ED760/#1ED760 then clearPinnedOverrides -> #0A0C0E (>10.2:1), preserve custom slots & options.
let pinned = applyCompleteControlColorEdit(saved, 'surface', '#1A2230');
pinned = applyCompleteControlColorEdit(pinned, 'accent', '#1ED760');
pinned = applyCompleteControlColorEdit(pinned, 'onAccent', '#1ED760');
assert.equal(contrastRatio(pinned.colors.onAccent, pinned.colors.accent), 1);
const cleared = clearPinnedOverrides(pinned);
assert.equal(cleared.manualOverrides, false);
assert.deepEqual(cleared.overrideSlots, {});
assert.equal(cleared.colors.onAccent, '#0A0C0E');
assert.ok(contrastRatio(cleared.colors.onAccent, cleared.colors.accent) >= 10.2);
assert.equal(cleared.colors.surface, '#1A2230');
assert.equal(cleared.autoThemeFade, false);
assert.equal(cleared.artworkBlend, 0.35);
assert.equal(cleared.seedColor, '#224488');
assert.equal(cleared.generatorStyle, 'dark');

// Generator divergence state machine: generate A -> edit to B -> block Apply, deduplicate live region.
const genAColors = generateTheme('#2E86DE', 'dark');
const draftA = {
  ...saved, enabled: true, autoTheme: false, seedColor: '#2E86DE', generatorStyle: 'dark',
  manualOverrides: false, overrideSlots: {}, colors: { ...saved.colors, ...genAColors },
};
const baseA = baselineGeneratorInputs(draftA);
const afterGen = deriveThemeNotices({
  draft: draftA, saved, currentInputs: baseA, baselineInputs: baseA, lastOutcome: { kind: 'generated' },
});
assert.equal(afterGen.canApply, true);
assert.equal(afterGen.generatorNotice, 'Preview updated. Tap Apply theme to save.');
assert.equal(afterGen.footerNotice, '');

const inputsB = { seedColor: '#E62021', generatorStyle: 'light' };
const diverged = deriveThemeNotices({
  draft: draftA, saved, currentInputs: inputsB, baselineInputs: baseA, lastOutcome: { kind: 'generated' },
});
assert.equal(diverged.generatorInputsDiverged, true);
assert.equal(diverged.canApply, false);
assert.equal(diverged.generatorNotice, '');
assert.match(diverged.footerNotice, /Generate theme/);
assert.match(diverged.footerNotice, /Revert inputs/);

// Revert inputs keeps unrelated toggle edits and restores canApply.
const draftAWithToggle = { ...draftA, autoThemeFade: true };
const revertedInputs = revertGeneratorInputs(baseA);
const afterRevert = deriveThemeNotices({
  draft: draftAWithToggle, saved, currentInputs: revertedInputs, baselineInputs: baseA, lastOutcome: { kind: 'none' },
});
assert.equal(draftAWithToggle.autoThemeFade, true);
assert.deepEqual(revertedInputs, baseA);
assert.equal(afterRevert.generatorInputsDiverged, false);
assert.equal(afterRevert.canApply, true);

// Failed generation keeps draft A and clears stale success copy while inputs diverge.
assert.throws(() => generateTheme('#ZZZZZZ', 'dark'));
const afterError = deriveThemeNotices({
  draft: draftA, saved, currentInputs: { seedColor: '#ZZZZZZ', generatorStyle: 'dark' },
  baselineInputs: baseA, lastOutcome: { kind: 'none' }, hasError: true,
});
assert.equal(afterError.generatorInputsDiverged, true);
assert.equal(afterError.canApply, false);
assert.equal(afterError.generatorNotice, '');
assert.equal(afterError.footerNotice, '');

// Toggling enabled twice back to saved clears "Changes pending".
const savedBase = baselineGeneratorInputs(saved);
const toggledOnce = deriveThemeNotices({
  draft: { ...saved, enabled: true }, saved, currentInputs: savedBase, baselineInputs: savedBase,
});
assert.equal(toggledOnce.canApply, true);
assert.equal(toggledOnce.footerNotice, 'Changes pending. Tap Apply theme to save.');
const toggledTwice = deriveThemeNotices({
  draft: { ...saved, enabled: false }, saved, currentInputs: savedBase, baselineInputs: savedBase,
});
assert.equal(toggledTwice.canApply, false);
assert.equal(toggledTwice.canDiscard, false);
assert.equal(toggledTwice.footerNotice, '');

// Discard restores saved draft and baseline inputs.
const discarded = deriveThemeNotices({
  draft: saved, saved, currentInputs: savedBase, baselineInputs: savedBase, lastOutcome: { kind: 'none' },
});
assert.equal(discarded.dirty, false);
assert.equal(discarded.canApply, false);
assert.equal(discarded.canDiscard, false);

assert.equal(isThemeDraftDirty({...saved, seedColor: '#BBAACC'}, saved), true);
assert.equal(isThemeDraftDirty({...saved, generatorStyle: 'light'}, saved), true);
assert.equal(isThemeDraftDirty({...saved, artworkBlend: 0.4}, saved), true);
assert.equal(isThemeDraftDirty(saved, saved), false);
"""
        proc = subprocess.run(
            ["node", "--experimental-strip-types", "-e", script],
            cwd=ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
