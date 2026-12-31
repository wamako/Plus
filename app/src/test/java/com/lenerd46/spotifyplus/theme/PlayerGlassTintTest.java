package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerGlassTintTest {
    private static AppearanceProfiles.ResolvedAppearanceConfig config(Map<String,Object> prefs) {
        var current = new java.util.HashMap<>(prefs);
        current.put("schema_version",1);
        return AppearanceProfiles.resolve(current, AppearanceProfiles.SystemAccessibilityState.DEFAULT);
    }

    private static int composite(PlayerGlassTint colors, int backdrop) {
        int tinted = ThemeContrast.over(colors.tint(), backdrop);
        int darker = ThemeContrast.over(colors.darken(), tinted);
        int result = 0xff000000;
        for (int shift = 0; shift < 24; shift += 8) {
            result |= Math.min((tinted >> shift) & 255, (darker >> shift) & 255) << shift;
        }
        return result;
    }

    @Test public void autoThemePreservesTintAndContrastAcrossArtworkAndStyles() {
        for (int seed : new int[]{0xff8434ed,0xff13a594,0xffffbd00,0xffe62021,0xff000000,0xffffffff}) {
            for (var style : ThemePaletteGenerator.Style.values()) {
                var palette = ThemePaletteGenerator.generate(seed,style);
                for (String preset : new String[]{"balanced","quality"}) {
                    for (String contrast : new String[]{"normal","high"}) {
                        var config = config(Map.of("preset",preset,"contrast_mode",contrast));
                        assertEquals(preset,config.preset().name().toLowerCase(java.util.Locale.ROOT));
                        var colors = PlayerGlassTint.resolve(config,true,palette.get("surface"),
                                palette.get("surfaceHighlight"),palette.get("accent"));
                        assertEquals(config.scrimAlpha(),colors.tint() >>> 24);
                        assertEquals(colors.fallback().baseColor(),colors.tint() | 0xff000000);
                        double minimum = config.highContrast() ? 7 : 4.5;
                        for (int bg : new int[]{0xff000000,0xffffffff,0xff00ff00,0xfffc00fe,seed}) {
                            for (int sheen : colors.fallback().sheenColors()) {
                                int pixel = ThemeContrast.over(sheen,composite(colors,bg));
                                assertTrue(ThemeContrast.ratio(0xffffffff,pixel)>=minimum);
                            }
                            assertTrue(ThemeContrast.ratio(0xffffffff,colors.fallback().compositedOver(bg))>=minimum);
                        }
                    }
                }
            }
        }
    }

    @Test public void stylesAdaptToArtworkWhileKeepingWhiteControlsReadable() {
        for (String style : new String[]{"crystal","liquid_glass","artwork","frosted"}) {
            for (String contrast : new String[]{"normal","high"}) {
                var profile=config(Map.of("enabled",true,"glass_style",style,"contrast_mode",contrast));
                for (int color : new int[]{0xff0a1321,0xffffffff,0xff7834e5,0xff00ff00}) {
                    var tint=PlayerGlassTint.resolve(profile,true,color,color,color);
                    for (int stop : tint.fallback().sheenColors()) {
                        int pixel=ThemeContrast.over(stop,composite(tint,0xffffffff));
                        assertTrue(style,ThemeContrast.ratio(0xffffffff,pixel)>=(profile.highContrast()?7:4.5));
                    }
                }
            }
        }
        var art=config(Map.of("enabled",true,"glass_style","artwork"));
        var liquid=config(Map.of("enabled",true));
        assertNotEquals(PlayerGlassTint.resolve(art,true,0xff151515,0xff333333,0xffbb44ff).fallback().baseColor(),
                PlayerGlassTint.resolve(liquid,true,0xff151515,0xff333333,0xffbb44ff).fallback().baseColor());
    }

    @Test public void darkDetailShowsThroughAndManualThemeChangesTheColor() {
        var config = config(Map.of("preset","balanced"));
        var purple = PlayerGlassTint.resolve(config,true,0xff391558,0xff6938a2,0xffb387ff);
        var green = PlayerGlassTint.resolve(config,true,0xff153c28,0xff387142,0xff73ff92);
        assertTrue((purple.tint() >>> 24)<purple.fallback().scrimAlpha());
        assertEquals(ThemeContrast.over(purple.tint(),0xff121212),composite(purple,0xff121212));
        assertNotEquals(composite(purple,0xff121212),composite(green,0xff121212));
        assertNotEquals(composite(purple,0xffcccccc),composite(purple,0xffffffff));
    }

    @Test public void respectsOpacityAndAccessibilityOverrides() {
        var opaque = config(Map.of("reduced_transparency_mode","on"));
        assertEquals(255,PlayerGlassTint.resolve(opaque,true,0xff391558,0xff6938a2,0xffb387ff).tint() >>> 24);
        var performance = config(Map.of("preset","performance"));
        assertTrue((PlayerGlassTint.resolve(performance,true,0xff391558,0xff6938a2,0xffb387ff).tint() >>> 24)>=216);
        var manual = config(Map.of("override_scrim_opacity",220,"amoled_enabled",true));
        var colors = PlayerGlassTint.resolve(manual,false,0,0,0);
        assertEquals(220,colors.tint() >>> 24);
        assertEquals(manual.flatGlassBase(),colors.tint() | 0xff000000);
        assertEquals(0,colors.fallback().sheenContrastOverlay());
    }

    @Test public void stylesSeparateOnTheSameThemeEvenInQualityAndFlatModes() {
        for (String preset : new String[]{"balanced","quality","performance"}) {
            for (boolean themed : new boolean[]{true,false}) {
                var fills = new java.util.HashSet<Integer>();
                var rims = new java.util.HashSet<Integer>();
                var cards = new java.util.HashSet<Integer>();
                var radii = new java.util.HashSet<Integer>();
                for (String style : new String[]{"crystal","liquid_glass","frosted","artwork"}) {
                    var cfg = config(Map.of("enabled",true,"glass_style",style,"preset",preset));
                    int base=0xffc14622, highlight=0xffdf5933, accent=0xff62eafa;
                    var tint = PlayerGlassTint.resolve(cfg,themed,base,highlight,accent);
                    var card = GlassThemeTint.resolveCard(cfg,themed,base,highlight,accent);
                    int pixel = composite(tint,0xff086e73);
                    if (themed) {
                        for (int previous : fills) {
                            int distance = 0;
                            for (int shift=0; shift<24; shift+=8) {
                                distance += Math.abs(((previous >>> shift) & 255) - ((pixel >>> shift) & 255));
                            }
                            assertTrue(style + " too close on teal", distance >= 30);
                        }
                    }
                    assertTrue(style, fills.add(pixel));
                    assertTrue(style, rims.add(tint.fallback().strokeColors()[0]));
                    assertTrue(style, cards.add(card.baseColor()));
                    if (cfg.captureEnabled()) assertTrue(style, radii.add(cfg.radius()));
                    for (int stop : tint.fallback().sheenColors()) {
                        assertTrue(style,ThemeContrast.ratio(0xffffffff,ThemeContrast.over(stop,pixel))>=4.5);
                    }
                    var manual = config(Map.of("glass_style",style,"override_blur_level",2));
                    assertEquals(3,manual.radius());
                }
            }
        }
    }

    @Test public void songChangesReachGlassEvenWhenSecondaryAndAccentStayTheSame() {
        for (String style : new String[]{"crystal","liquid_glass","frosted","artwork"}) {
            var cfg=config(Map.of("enabled",true,"glass_style",style));
            int secondary=0xff92294d, accent=0xffea98ca;
            int purple=GlassThemeTint.artworkSurface(cfg,0xff54107b,secondary);
            int green=GlassThemeTint.artworkSurface(cfg,0xff006536,secondary);
            var first=PlayerGlassTint.resolve(cfg,true,purple,secondary,accent);
            var second=PlayerGlassTint.resolve(cfg,true,green,secondary,accent);
            assertNotEquals(style,first.tint(),second.tint());
            assertNotEquals(style,first.tint(),first.endTint());
            assertNotEquals(style,GlassThemeTint.resolveCard(cfg,true,purple,secondary,accent).baseColor(),
                    GlassThemeTint.resolveCard(cfg,true,green,secondary,accent).baseColor());
        }
    }

    @Test public void gradientKeepsControlsReadableAcrossArtworkAndManualOpacity() {
        var art=new ArtworkColorExtractor.Swatches(0xff831aea,0xfff2572a,0xff11eeee);
        for (var mode : ThemePaletteGenerator.Style.values()) {
            var colors=ThemePaletteGenerator.generate(art,mode);
            for (var style : AppearanceProfiles.Style.values()) {
                for (int opacity : new int[]{-1,0,95,200,255}) {
                    var cfg=config(Map.of("enabled",true,"glass_style",style.key(),"override_scrim_opacity",opacity));
                    int base=GlassThemeTint.artworkSurface(cfg,colors.get("background"),colors.get("surface"));
                    var t=PlayerGlassTint.resolve(cfg,true,base,colors.get("surfaceHighlight"),colors.get("accent"));
                    assertEquals(cfg.scrimAlpha(),t.endTint()>>>24);
                    for (int i=0;i<=16;i++) {
                        int stop=ThemeContrast.blend(t.tint(),t.endTint(),i/16f);
                        var sample=new PlayerGlassTint(t.fallback(),stop,t.darken());
                        int result=ThemeContrast.over(t.fallback().sheenContrastOverlay(),composite(sample,0xffffffff));
                        assertTrue(style.key(),ThemeContrast.ratio(0xffffffff,result)>=4.5);
                    }
                }
            }
        }
    }

    @Test public void artworkVeilAndPlayerRespectOptOuts() {
        int overlay=0xc0390b59, secondary=0xffad358d;
        var cfg=config(Map.of("enabled",true));
        var stops=AnimatedThemePalette.artworkVeil(overlay,secondary,true,cfg);
        assertNotEquals(stops[0],stops[1]);
        for (int stop : stops) assertTrue(ThemeContrast.ratio(0xffffffff,ThemeContrast.over(stop,0xffffffff))>=4.5);
        assertArrayEquals(new int[]{overlay,overlay},AnimatedThemePalette.artworkVeil(overlay,secondary,false,cfg));
        for (var prefs : java.util.List.of(Map.of("glass_style","classic"),Map.of("override_artwork_gradients",0),
                Map.of("reduced_transparency_mode","on"),Map.of("contrast_mode","high"),Map.of("amoled_enabled",true))) {
            var values=new java.util.HashMap<String,Object>(prefs);
            values.put("enabled",true);
            var limited=config(values);
            assertArrayEquals(new int[]{overlay,overlay},AnimatedThemePalette.artworkVeil(overlay,secondary,true,limited));
            var tint=PlayerGlassTint.resolve(limited,true,overlay,secondary,0xffea98ca);
            assertEquals(tint.tint(),tint.endTint());
        }
    }

    @Test public void tintAndEndTintNeverWrapAlphaAcrossAllPresetsAndStyles() {
        int base = 0xff391558, hi = 0xff6938a2, acc = 0xffb387ff;
        for (AppearanceProfiles.Preset preset : AppearanceProfiles.Preset.values()) {
            for (AppearanceProfiles.Style style : AppearanceProfiles.Style.values()) {
                var cfg = config(Map.of("enabled", true,
                        "preset", preset.name().toLowerCase(java.util.Locale.ROOT),
                        "glass_style", style.key()));
                var resolved = PlayerGlassTint.resolve(cfg, true, base, hi, acc);
                int tintAlpha = resolved.tint() >>> 24;
                int endAlpha = resolved.endTint() >>> 24;
                assertEquals(preset + "/" + style, tintAlpha, endAlpha);
                if (cfg.captureEnabled()) {
                    assertEquals(preset + "/" + style, cfg.scrimAlpha(), tintAlpha);
                } else {
                    assertEquals(preset + "/" + style, resolved.fallback().scrimAlpha(), tintAlpha);
                }
            }
        }
        // Performance + Frosted with capture enabled via override_blur_level=1 previously wrapped 266 -> 0x0A.
        var perfFrostedBlur = config(Map.of("enabled", true, "preset", "performance",
                "glass_style", "frosted", "override_blur_level", 1));
        assertTrue(perfFrostedBlur.captureEnabled());
        var resolved = PlayerGlassTint.resolve(perfFrostedBlur, true, base, hi, acc);
        assertEquals(255, resolved.tint() >>> 24);
        assertEquals(255, resolved.endTint() >>> 24);
    }

    @Test public void flatTwoColorTintPreservesSongIdentityAndContrastInPerformanceAndBatterySaver() {
        var configs = java.util.List.of(
                new Object[]{"performance", false},
                new Object[]{"balanced", true},
                new Object[]{"quality", true}
        );
        int[][] palettes = {
                {0xff221036, 0xff6b359e, 0xffc688ff},
                {0xff083024, 0xff19825d, 0xff5cffaa},
                {0xffd4b817, 0xffffe959, 0xffffffff},
                {0xffffffff, 0xffeeeeee, 0xff00e5ff}
        };
        for (Object[] mode : configs) {
            String preset = (String) mode[0];
            boolean powerSave = (Boolean) mode[1];
            for (String style : new String[]{"crystal", "liquid_glass", "frosted", "artwork"}) {
                var prefs = Map.<String, Object>of("schema_version", 1, "enabled", true,
                        "preset", preset, "glass_style", style);
                var cfg = AppearanceProfiles.resolve(prefs,
                        AppearanceProfiles.SystemAccessibilityState.DEFAULT, true, powerSave);
                assertFalse(preset + "/" + powerSave + "/" + style, cfg.captureEnabled());
                for (int[] p : palettes) {
                    var resolved = PlayerGlassTint.resolve(cfg, true, p[0], p[1], p[2]);
                    assertEquals(0, resolved.darken());
                    int expectedAlpha = resolved.fallback().scrimAlpha();
                    assertEquals(expectedAlpha, resolved.tint() >>> 24);
                    assertEquals(expectedAlpha, resolved.endTint() >>> 24);
                    assertNotEquals(preset + "/" + powerSave + "/" + style + " should stay two-color",
                            resolved.tint(), resolved.endTint());
                    for (int i = 0; i <= 16; i++) {
                        int stop = ThemeContrast.blend(resolved.tint(), resolved.endTint(), i / 16f);
                        int pixel = ThemeContrast.over(resolved.fallback().sheenContrastOverlay(),
                                ThemeContrast.over(stop, 0xffffffff));
                        assertTrue(preset + "/" + powerSave + "/" + style + " stop " + i,
                                ThemeContrast.ratio(0xffffffff, pixel) >= 4.5);
                    }
                }
            }
            // All opt-outs and unthemed collapse to a single flat color.
            for (var optOut : java.util.List.of(
                    Map.<String, Object>of("schema_version", 1, "enabled", true, "preset", preset, "override_artwork_gradients", 0),
                    Map.<String, Object>of("schema_version", 1, "enabled", true, "preset", preset, "reduced_transparency_mode", "on"),
                    Map.<String, Object>of("schema_version", 1, "enabled", true, "preset", preset, "amoled_enabled", true),
                    Map.<String, Object>of("schema_version", 1, "enabled", true, "preset", preset, "contrast_mode", "high"),
                    Map.<String, Object>of("schema_version", 1, "enabled", true, "preset", preset, "glass_style", "classic")
            )) {
                var limited = AppearanceProfiles.resolve(optOut,
                        AppearanceProfiles.SystemAccessibilityState.DEFAULT, true, powerSave);
                var resolved = PlayerGlassTint.resolve(limited, true, 0xff221036, 0xff6b359e, 0xffc688ff);
                assertEquals(resolved.tint(), resolved.endTint());
            }
            var plain = AppearanceProfiles.resolve(
                    Map.of("schema_version", 1, "enabled", true, "preset", preset),
                    AppearanceProfiles.SystemAccessibilityState.DEFAULT, true, powerSave);
            var unthemed = PlayerGlassTint.resolve(plain, false, 0xff221036, 0xff6b359e, 0xffc688ff);
            assertEquals(unthemed.tint(), unthemed.endTint());
        }
    }
}
