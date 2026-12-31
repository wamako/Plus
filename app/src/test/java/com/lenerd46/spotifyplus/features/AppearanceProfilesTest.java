package com.lenerd46.spotifyplus.features;

import static com.lenerd46.spotifyplus.features.AppearanceProfiles.*;
import static org.junit.Assert.*;
import com.lenerd46.spotifyplus.theme.ThemeContrast;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class AppearanceProfilesTest {
    private ResolvedAppearanceConfig resolveV1(Map<String, ?> raw) {
        Map<String,Object> prefs = new HashMap<>(raw);
        prefs.put("schema_version", 1);
        return resolve(prefs, SystemAccessibilityState.DEFAULT);
    }

    @Test public void styleIsIndependentOfPerformanceAndManualOverrides() {
        assertEquals(Style.LIQUID_GLASS,resolveV1(Map.of()).style());
        assertEquals(Style.LIQUID_GLASS,resolveV1(Map.of("glass_style","future")).style());
        assertFalse(OVERRIDES.contains("glass_style"));
        assertTrue(KEYS.contains("glass_style"));
        for (Style style : Style.values()) {
            var config=resolveV1(Map.of("enabled",true,"glass_style",style.key(),"preset","quality",
                    "override_blur_level",2,"override_glass_intensity",72,"override_scrim_opacity",101));
            assertEquals(style,config.style());
            assertEquals(Preset.QUALITY,config.preset());
            assertEquals(2,config.blurPasses());
            assertEquals(72,config.intensity());
            assertEquals(101,config.scrimAlpha());
            assertEquals(style!=Style.CLASSIC,config.lensEnabled(33));
            var flat=resolveV1(Map.of("enabled",true,"glass_style",style.key(),"preset","performance"));
            assertFalse(flat.captureEnabled());
            var opaque=resolveV1(Map.of("enabled",true,"glass_style",style.key(),"reduced_transparency_mode","on"));
            assertEquals(255,opaque.scrimAlpha());
            assertFalse(opaque.lensEnabled(35));
            assertFalse(opaque.captureEnabled());
        }
        var crystal=resolveV1(Map.of("glass_style","crystal"));
        var liquid=resolveV1(Map.of("glass_style","liquid_glass"));
        var frost=resolveV1(Map.of("glass_style","frosted"));
        assertTrue(crystal.lensIntensity()>liquid.lensIntensity() && liquid.lensIntensity()>frost.lensIntensity());
        assertTrue(crystal.scrimAlpha()<liquid.scrimAlpha() && liquid.scrimAlpha()<frost.scrimAlpha());
        assertTrue(crystal.blurPasses()<liquid.blurPasses() && liquid.blurPasses()<frost.blurPasses());
    }

    @Test public void olderBackupClearsStyleWithoutTouchingFutureFields() {
        var previous=Map.of("schema_version",2,"glass_style","artwork","future",true);
        var restored=restoreSnapshot(previous, Map.of("schema_version",1,"enabled",true));
        assertFalse(restored.containsKey("glass_style"));
        assertEquals(true,restored.get("future"));
        assertEquals(Style.LIQUID_GLASS,resolve(restored,SystemAccessibilityState.DEFAULT).style());
    }

    @Test public void powerSaverSuspendsExpensiveEffectsWithoutChangingTheSavedProfile() {
        for (Style style : Style.values()) {
            var prefs=Map.of("schema_version",1,"enabled",true,"preset","quality","glass_style",style.key(),
                    "override_capture_interval_ms",120,"override_background_motion",1,
                    "override_glass_intensity",76,"reduced_motion_mode","off","contrast_mode","high");
            var normal=resolve(prefs,SystemAccessibilityState.DEFAULT);
            var saving=resolve(prefs,SystemAccessibilityState.DEFAULT,true,true);
            assertTrue(normal.animateFrost());
            assertTrue(saving.powerSave());
            assertTrue(saving.highContrast());
            assertFalse(saving.captureEnabled());
            assertFalse(saving.animateFrost());
            assertFalse(saving.backgroundMotion());
            assertFalse(saving.lensEnabled(35));
            assertEquals(0,saving.transitionMs(240));
            assertEquals(style,saving.style());
            assertEquals(76,saving.intensity());
            assertEquals(normal,resolve(prefs,SystemAccessibilityState.DEFAULT,true,false));
            assertEquals(Preset.QUALITY,saving.preset());
        }
    }

    @Test public void opaqueThemeStopsBackgroundWorkAndSafeguardsHighContrastOverBrightArtwork() {
        var neutral=resolveV1(Map.of());
        assertTrue(neutral.animateThemeFrost());
        assertFalse(resolveV1(Map.of("amoled_enabled",true)).animateThemeFrost());
        for(String opacity : new String[]{"on","off"}) {
            var config=resolveV1(Map.of("contrast_mode","high","reduced_transparency_mode",opacity));
            assertTrue(config.opaqueThemeBackground());
            assertFalse(config.animateThemeFrost());
            for (int base : new int[]{0xff151515,0xff9634cb,0xffeebc31,0xffffffff}) {
                int veil=com.lenerd46.spotifyplus.theme.AnimatedThemePalette.backdropOverlay(base,null,1,config);
                assertEquals(255,veil>>>24);
                assertTrue(ThemeContrast.ratio(0xffffffff,ThemeContrast.over(veil,0xffffffff))>=7);
            }
        }
    }

    @Test public void staticGlassNeverSchedulesRecurringFrost() {
        assertFalse(resolveV1(Map.of("override_capture_interval_ms",0)).animateFrost());
        assertFalse(resolveV1(Map.of("override_blur_level",0)).animateFrost());
        assertFalse(resolveV1(Map.of("reduced_transparency_mode","on")).animateFrost());
        var still=resolveV1(Map.of("reduced_motion_mode","on"));
        assertTrue(still.captureEnabled());
        assertFalse(still.animateFrost());
        assertFalse(resolve(Map.of(),SystemAccessibilityState.DEFAULT,false).animateFrost());
    }

    @Test public void opticsRequireSupportedPlayerAndAccessibleProfile() {
        var balanced = resolveV1(Map.of("enabled", true));
        assertFalse(balanced.lensEnabled(32));
        assertTrue(balanced.lensEnabled(33));
        assertTrue(resolveV1(Map.of("enabled", true, "preset", "quality")).lensEnabled(35));
        assertFalse(resolveV1(Map.of()).lensEnabled(35));
        assertFalse(resolveV1(Map.of("enabled", true, "player", false)).lensEnabled(35));
        assertFalse(resolveV1(Map.of("enabled", true, "override_blur_level", 2,
                "preset", "performance")).lensEnabled(35));
        assertFalse(resolveV1(Map.of("enabled", true, "override_glass_intensity", 0)).lensEnabled(35));
        assertFalse(resolveV1(Map.of("enabled", true, "override_scrim_opacity", 255)).lensEnabled(35));
        assertFalse(resolve(Map.of("enabled", true), SystemAccessibilityState.DEFAULT, false).lensEnabled(35));
        for (var system : new SystemAccessibilityState[]{
                new SystemAccessibilityState(true, false, false),
                new SystemAccessibilityState(false, true, false),
                new SystemAccessibilityState(false, false, true)}) {
            assertFalse(resolve(Map.of("enabled", true), system).lensEnabled(35));
        }
    }

    @Test public void settingsAlwaysCoverThePreviousPage() {
        var normal = resolveV1(Map.of());
        assertEquals(0xff141b1b, normal.settingsBackground(0));
        assertEquals(0xff123456, normal.settingsBackground(0xff123456));
        assertEquals(0xff, normal.settingsBackground(0x80445566) >>> 24);
        assertEquals(0xff000000, resolveV1(Map.of("amoled_enabled", true)).settingsBackground(0));
    }

    @Test public void presetBudgetsAndFreshInstall() {
        var balanced = resolve(Map.of(), SystemAccessibilityState.DEFAULT);
        assertEquals(Preset.BALANCED, balanced.preset());
        assertFalse(balanced.glassEnabled());
        assertEquals(2, balanced.blurPasses());
        assertEquals(160, balanced.maxEdge());
        assertEquals(250, balanced.captureIntervalMs());
        assertEquals(6, balanced.maxSurfaces());
        var performance = resolveV1(Map.of("preset", "performance"));
        assertFalse(performance.captureEnabled());
        assertEquals(0, performance.maxSurfaces());
        assertEquals(178, performance.scrimAlpha());
        var quality = resolveV1(Map.of("preset", "quality"));
        assertEquals(3, quality.blurPasses());
        assertEquals(240, quality.maxEdge());
        assertEquals(120, quality.captureIntervalMs());
        assertEquals(8, quality.maxSurfaces());
    }

    @Test public void migrationRetainsLegacyCategoriesAndIntensity() {
        var legacy = Map.of("enabled",true,"intensity",82,"player",false);
        var migrated = migrated(legacy);
        assertEquals(1,migrated.get("schema_version"));
        assertEquals(82,migrated.get("override_glass_intensity"));
        var config = resolve(legacy,SystemAccessibilityState.DEFAULT);
        assertTrue(config.glassEnabled());
        assertFalse(config.player());
        assertEquals(82,config.intensity());
        assertEquals(106,config.scrimAlpha());
        assertEquals(69,config.tintAlpha());
        assertEquals(legacy,Map.of("enabled",true,"intensity",82,"player",false));
    }

    @Test public void corruptAndFutureValuesAreSafe() {
        var future = Map.of("schema_version",7,"future_key","retained","preset",true,
                "enabled","true","override_blur_level",99,"override_glass_intensity",1000);
        assertEquals(future,migrated(future));
        var result = resolve(future,SystemAccessibilityState.DEFAULT);
        assertEquals(Preset.BALANCED,result.preset());
        assertFalse(result.glassEnabled());
        assertEquals(2,result.blurPasses());
        assertEquals(100,result.intensity());
    }

    @Test public void overridesSurvivePresetChangesAndRespectSafety() {
        var settings = new HashMap<String,Object>();
        settings.put("preset","performance");
        settings.put("override_blur_level",3);
        settings.put("override_scrim_opacity",204);
        var performance=resolveV1(settings);
        assertTrue(performance.captureEnabled());
        assertEquals(250,performance.captureIntervalMs());
        settings.put("preset","quality");
        settings.put("override_blur_level",0);
        var quality=resolveV1(settings);
        assertFalse(quality.captureEnabled());
        assertEquals(204,quality.scrimAlpha());
        settings.remove("override_blur_level");
        assertEquals(3,resolveV1(settings).blurPasses());
        settings.put("schema_version",1);
        assertFalse(resolve(settings,SystemAccessibilityState.DEFAULT,false).captureEnabled());
    }

    @Test public void accessibilityOverridesConflictingOverrides() {
        var config = resolveV1(Map.of("preset","quality","override_blur_level",3,
                "override_scrim_opacity",20,"override_background_motion",1,
                "reduced_transparency_mode","on","reduced_motion_mode","on",
                "contrast_mode","high","amoled_enabled",true));
        assertFalse(config.captureEnabled());
        assertEquals(255,config.scrimAlpha());
        assertEquals(0,config.tintAlpha());
        assertFalse(config.backgroundMotion());
        assertEquals(0,config.transitionMs(180));
        assertEquals(0xff121214,config.surface(0xffffffff));
        assertTrue(config.highContrast());
        assertTrue(ThemeContrast.ratio(0xffffffff,config.surface(0xffffffff)) >= 7);
    }

    @Test public void explicitModesOverrideSystemDefaults() {
        var system=new SystemAccessibilityState(true,true,true);
        var followed=resolve(Map.of(),system);
        assertTrue(followed.highContrast());
        assertTrue(followed.reducedTransparency());
        assertTrue(followed.reducedMotion());
        var overridden=resolve(Map.of("schema_version",1,"contrast_mode","normal",
                "reduced_transparency_mode","off","reduced_motion_mode","off"),system);
        assertFalse(overridden.highContrast());
        assertTrue(overridden.captureEnabled());
        assertTrue(overridden.backgroundMotion());
    }

    @Test public void contrastMathUsesRealLuminance() {
        assertEquals(21, ThemeContrast.ratio(0xffffffff,0xff000000),.00001);
        for(int color:new int[]{0xffffffff,0xff33ffaa,0xffcebdff,0xff343434,0xff000000}) {
            int opacity=ThemeContrast.scrimAlpha(color,51,7);
            assertTrue(ThemeContrast.ratio(0xffffffff,ThemeContrast.blend(color,0xff000000,opacity/255f))>=7);
        }
    }

    @Test public void sharedGlassOwnershipObeysCategoryAndAccessibility() {
        var config=resolveV1(Map.of("enabled",true,"player",false));
        assertTrue(config.wantsGlass("headers",true));
        assertFalse(config.wantsGlass("player",true));
        assertFalse(config.wantsGlass(null,false));
        var opaque=resolveV1(Map.of("enabled",true,"reduced_transparency_mode","on"));
        assertFalse(opaque.wantsGlass("headers",true));
        assertTrue(opaque.wantsGlass("headers",false));
        assertFalse(opaque.captureEnabled());
        assertFalse(resolveV1(Map.of()).wantsGlass("headers",false));
    }

    @Test public void cadenceOverrideAppliesToBothRendererBudgets() {
        var balanced=resolveV1(Map.of());
        assertEquals(100,balanced.frostedInterval());
        var quality=resolveV1(Map.of("preset","quality","override_capture_interval_ms",500));
        assertEquals(500,quality.captureIntervalMs());
        assertEquals(500,quality.frostedInterval());
        assertEquals(120,resolveV1(Map.of("preset","quality")).captureIntervalMs());
        assertEquals(66,resolveV1(Map.of("preset","quality")).frostedInterval());
        var off=resolveV1(Map.of("override_capture_interval_ms",0));
        assertFalse(off.captureEnabled());
    }

    @Test public void importedSnapshotClearsAbsentOverridesAndPreservesFutureFields() {
        var previous=Map.of("schema_version",9,"preset","quality","override_scrim_opacity",87,
                "override_blur_level",3,"future_key","retain");
        var legacy=Map.of("enabled",true,"intensity",72,"headers",false);
        var restored=restoreSnapshot(previous,legacy);
        assertEquals(9,restored.get("schema_version"));
        assertEquals("retain",restored.get("future_key"));
        assertFalse(restored.containsKey("override_scrim_opacity"));
        assertFalse(restored.containsKey("override_blur_level"));
        assertEquals(72,restored.get("override_glass_intensity"));
        var resolved=resolve(restored,SystemAccessibilityState.DEFAULT);
        assertEquals(Preset.BALANCED,resolved.preset());
        assertTrue(resolved.glassEnabled());
        assertFalse(resolved.headers());
    }

    @Test public void readableGlassUsesActualTintAndSupportsDarkSurfacesWithoutExtraScrim() {
        for(String preset:new String[]{"performance","balanced","quality"}) {
            var config=resolveV1(Map.of("preset",preset,"override_scrim_opacity",0));
            for(int backdrop:new int[]{0xff000000,0xff242424,0xffffffff,0xffe9c2ff}) {
                int alpha=config.readableGlassScrim(backdrop,config.flatGlassBase());
                int tint=config.glassTintForContrast();
                int actual=ThemeContrast.over(tint,ThemeContrast.over((alpha<<24)|(config.flatGlassBase()&0xffffff),backdrop));
                assertTrue(ThemeContrast.ratio(0xffffffff,actual)>=4.5);
            }
            assertEquals(0,config.readableGlassScrim(0xff000000,config.flatGlassBase()));
        }
        var high=resolveV1(Map.of("contrast_mode","high","override_scrim_opacity",0));
        int alpha=high.readableGlassScrim(0xffffffff,high.flatGlassBase());
        assertTrue(alpha>=196);
        assertTrue(ThemeContrast.ratio(0xffffffff,ThemeContrast.over((alpha<<24)|(high.flatGlassBase()&0xffffff),0xffffffff))>=7);
    }

    @Test public void artworkAmoledEndpointAndContrastAreIndependent() {
        var amoled=resolveV1(Map.of("amoled_enabled",true,"preset","quality"));
        int artwork=0xffd4c2a4;
        int[] stops=com.lenerd46.spotifyplus.theme.AlbumGradientColors.stops(artwork,0xff191919,false,amoled);
        assertEquals(3,stops.length);
        assertEquals(artwork,stops[0]);
        assertEquals(0xff000000,stops[2]);
        var off=resolveV1(Map.of("amoled_enabled",true,"override_artwork_gradients",0));
        assertArrayEquals(new int[]{0xff000000,0xff000000},
                com.lenerd46.spotifyplus.theme.AlbumGradientColors.stops(artwork,0xff191919,false,off));
        var high=resolveV1(Map.of("contrast_mode","high"));
        assertTrue(ThemeContrast.ratio(0xffffffff,
                com.lenerd46.spotifyplus.theme.AlbumGradientColors.stops(artwork,0xff191919,false,high)[0])>=7);
    }

    @Test public void nativeColorHistoryRestoresDistinctRolesAfterPaletteCollision() {
        int first=0xff112233,second=0xff445566,clamped=0xff121214;
        var original=new com.lenerd46.spotifyplus.theme.PaletteColors(new int[]{first,second},new int[]{});
        var modified=new com.lenerd46.spotifyplus.theme.PaletteColors(new int[]{clamped,clamped},new int[]{});
        var a=com.lenerd46.spotifyplus.theme.PaletteColors.ColorHistory.update(null,first,original,modified,false);
        var b=com.lenerd46.spotifyplus.theme.PaletteColors.ColorHistory.update(null,second,original,modified,false);
        assertEquals(clamped,a.rendered());
        assertEquals(clamped,b.rendered());
        assertEquals(first,com.lenerd46.spotifyplus.theme.PaletteColors.ColorHistory.update(a,clamped,modified,original,false).rendered());
        assertEquals(second,com.lenerd46.spotifyplus.theme.PaletteColors.ColorHistory.update(b,clamped,modified,original,false).rendered());
        assertEquals(0xffabcdef,com.lenerd46.spotifyplus.theme.PaletteColors.ColorHistory.update(b,0xffabcdef,modified,original,false).rendered());
    }

    @Test public void highContrastAccentSupportsReadableTextAndControlEdge() {
        var high=resolveV1(Map.of("contrast_mode","high"));
        for(int color:new int[]{0xff777777,0xff101010,0xffff0066,0xff88aaff}) {
            int background=high.surface(0xffffffff);
            int accent=high.highContrastAccent(color,background);
            assertTrue(ThemeContrast.ratio(0xff000000,accent)>=7);
            assertTrue(ThemeContrast.ratio(background,accent)>=3);
        }
    }

    @Test public void navigationFadeRevealsArtworkOnlyWithLiveGlass() {
        int fade=0xee563382;
        int previous=0;
        for (String style : new String[]{"crystal","liquid_glass","artwork","frosted"}) {
            var cfg=resolveV1(Map.of("enabled",true,"glass_style",style));
            int result=cfg.navigationFade(fade);
            assertEquals(fade & 0xffffff,result & 0xffffff);
            assertTrue((result>>>24)>previous && (result>>>24)<128);
            previous=result>>>24;
            assertEquals(0x10234567,cfg.navigationFade(0x10234567));
        }
        assertEquals(fade,resolveV1(Map.of()).navigationFade(fade));
        for (var prefs : java.util.List.of(Map.of("glass_style","classic"),Map.of("preset","performance"),
                Map.of("contrast_mode","high"),Map.of("reduced_transparency_mode","on"),Map.of("player",false))) {
            Map<String,Object> values=new HashMap<>(prefs);
            values.put("enabled",true);
            assertEquals(fade,resolveV1(values).navigationFade(fade));
        }
    }

    @Test public void inheritedScrimOpacityClampsAcrossAllPresetsAndStyles() {
        for (Preset preset : Preset.values()) {
            for (Style style : Style.values()) {
                var cfg = resolveV1(Map.of("enabled", true, "preset", preset.name().toLowerCase(java.util.Locale.ROOT),
                        "glass_style", style.key()));
                assertTrue(preset + "/" + style + " scrim out of range: " + cfg.scrimAlpha(),
                        cfg.scrimAlpha() >= 0 && cfg.scrimAlpha() <= 255);
            }
        }
        var perfFrosted = resolveV1(Map.of("enabled", true, "preset", "performance", "glass_style", "frosted"));
        assertFalse(perfFrosted.captureEnabled());
        assertEquals(255, perfFrosted.scrimAlpha());

        var perfFrostedBlur = resolveV1(Map.of("enabled", true, "preset", "performance",
                "glass_style", "frosted", "override_blur_level", 1));
        assertTrue(perfFrostedBlur.captureEnabled());
        assertEquals(255, perfFrostedBlur.scrimAlpha());

        assertEquals(0, resolveV1(Map.of("enabled", true, "preset", "performance",
                "glass_style", "frosted", "override_scrim_opacity", 0)).scrimAlpha());
        assertEquals(255, resolveV1(Map.of("enabled", true, "preset", "balanced",
                "glass_style", "crystal", "override_scrim_opacity", 255)).scrimAlpha());

        var batterySaver = resolve(Map.of("schema_version", 1, "enabled", true, "preset", "performance",
                "glass_style", "frosted", "override_blur_level", 1), SystemAccessibilityState.DEFAULT, true, true);
        assertFalse(batterySaver.captureEnabled());
        assertEquals(255, batterySaver.scrimAlpha());

        var reduced = resolveV1(Map.of("enabled", true, "preset", "performance",
                "glass_style", "frosted", "override_blur_level", 1, "reduced_transparency_mode", "on"));
        assertFalse(reduced.captureEnabled());
        assertEquals(255, reduced.scrimAlpha());
    }
}
