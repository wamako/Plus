package com.lenerd46.spotifyplus.features;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class GlassGeometryTest {
    private static AppearanceProfiles.ResolvedAppearanceConfig config(Map<String, Object> raw) {
        Map<String, Object> map = new HashMap<>(raw);
        map.put("schema_version", 1);
        return AppearanceProfiles.resolve(map, AppearanceProfiles.SystemAccessibilityState.DEFAULT);
    }

    @Test
    public void dockInsetPreservesSteppedSilhouetteWhenRoomyAndProtects48dpTargets() {
        // Classic keeps 12dp when space permits.
        assertEquals(12, GlassGeometry.dockHorizontalInsetDp(412, 5, 1.0f, true));
        assertEquals(12, GlassGeometry.dockHorizontalInsetDp(360, 5, 1.3f, true));

        // Modern keeps 18dp stepped silhouette on 360dp and wider at 1.0x font scale (4 and 5 tabs).
        assertEquals(18, GlassGeometry.dockHorizontalInsetDp(412, 4, 1.0f, false));
        assertEquals(18, GlassGeometry.dockHorizontalInsetDp(412, 5, 1.0f, false));
        assertEquals(18, GlassGeometry.dockHorizontalInsetDp(360, 4, 1.0f, false));
        assertEquals(18, GlassGeometry.dockHorizontalInsetDp(360, 5, 1.0f, false));

        // Enlarged font scale on 360dp / 412dp with 5 tabs reduces inset to give labels room.
        assertEquals(12, GlassGeometry.dockHorizontalInsetDp(360, 5, 1.3f, false));
        assertEquals(12, GlassGeometry.dockHorizontalInsetDp(412, 5, 1.3f, false));

        // Compact split-screen widths keep every tab >= 48dp whenever physically possible.
        for (int width : new int[]{240, 260, 280, 320, 360, 412}) {
            for (int tabs : new int[]{4, 5}) {
                int inset = GlassGeometry.dockHorizontalInsetDp(width, tabs, 1.0f, false);
                float perTab = (width - 2f * inset) / tabs;
                assertTrue("width=" + width + " tabs=" + tabs + " inset=" + inset + " perTab=" + perTab,
                        perTab >= 48f);
            }
        }
    }

    @Test
    public void strokeWidthsScaleWithDensityAndInsetPreventsOuterEdgeOverhang() {
        for (float density : new float[]{1.0f, 2.0f, 3.0f, 4.0f}) {
            for (boolean hc : new boolean[]{false, true}) {
                float playerStroke = GlassGeometry.strokeWidthPx(density, false, true, hc);
                float playerInset = GlassGeometry.insetPx(playerStroke);
                assertEquals(playerStroke * 0.5f, playerInset, 0.001f);
                // Outer stroke edge sits flush at 0px (no overhang past bounds).
                assertTrue(playerInset - playerStroke * 0.5f >= 0f);
                if (hc) {
                    assertEquals(2.0f * density, playerStroke, 0.01f);
                } else {
                    assertEquals(1.0f * density, playerStroke, 0.01f);
                }

                float cardStroke = GlassGeometry.strokeWidthPx(density, true, false, hc);
                float cardInset = GlassGeometry.insetPx(cardStroke);
                assertTrue(cardStroke >= 1.0f);
                assertEquals(Math.max(0.5f, cardStroke * 0.5f), cardInset, 0.001f);

                // Shared corner-radius limit matches across mdpi..xxxhdpi.
                int w = Math.round(320 * density), h = Math.round(64 * density);
                float r = GlassGeometry.clampedCornerRadius(40 * density, w, h, playerInset);
                assertEquals(h * 0.5f - playerInset, r, 0.01f);
            }
        }
    }

    @Test
    public void previewDiffusionProgressesMonotonicallyAcrossStylesAndHidesRawTelemetry() {
        var crystal = config(Map.of("enabled", true, "glass_style", "crystal"));
        var artwork = config(Map.of("enabled", true, "glass_style", "artwork"));
        var liquid = config(Map.of("enabled", true, "glass_style", "liquid_glass"));
        var frosted = config(Map.of("enabled", true, "glass_style", "frosted"));

        assertTrue(GlassGeometry.gpuBlurSigma(crystal.radius()) < GlassGeometry.gpuBlurSigma(artwork.radius()));
        assertTrue(GlassGeometry.gpuBlurSigma(artwork.radius()) < GlassGeometry.gpuBlurSigma(liquid.radius()));
        assertTrue(GlassGeometry.gpuBlurSigma(liquid.radius()) < GlassGeometry.gpuBlurSigma(frosted.radius()));

        int cStrength = GlassGeometry.previewBlurRadius(crystal.radius()) * GlassGeometry.previewBlurPasses(crystal.radius(), crystal.blurPasses());
        int aStrength = GlassGeometry.previewBlurRadius(artwork.radius()) * GlassGeometry.previewBlurPasses(artwork.radius(), artwork.blurPasses());
        int lStrength = GlassGeometry.previewBlurRadius(liquid.radius()) * GlassGeometry.previewBlurPasses(liquid.radius(), liquid.blurPasses());
        int fStrength = GlassGeometry.previewBlurRadius(frosted.radius()) * GlassGeometry.previewBlurPasses(frosted.radius(), frosted.blurPasses());
        assertTrue("Expected monotonic preview blur: " + cStrength + " < " + aStrength + " < " + lStrength + " < " + fStrength,
                cStrength < aStrength && aStrength < lStrength && lStrength < fStrength);

        for (var cfg : new AppearanceProfiles.ResolvedAppearanceConfig[]{crystal, artwork, liquid, frosted}) {
            String status = GlassGeometry.previewStatus(cfg);
            assertTrue("Status should describe live blur: " + status, status.startsWith("Live blur · "));
            assertFalse("Raw ms telemetry must not appear in preview: " + status, status.contains("ms"));
            assertFalse("Raw radius telemetry must not appear in preview: " + status, status.contains("radius"));
        }

        assertEquals("Live blur · Crisp", GlassGeometry.previewStatus(crystal));
        assertEquals("Live blur · Low", GlassGeometry.previewStatus(artwork));
        assertEquals("Live blur · Medium", GlassGeometry.previewStatus(liquid));
        assertEquals("Live blur · High", GlassGeometry.previewStatus(frosted));
        assertEquals("Opaque surfaces", GlassGeometry.previewStatus(config(Map.of("enabled", true, "reduced_transparency_mode", "on"))));
        assertEquals("Flat glass", GlassGeometry.previewStatus(config(Map.of("enabled", true, "preset", "performance"))));
        assertEquals("Glass disabled", GlassGeometry.previewStatus(config(Map.of("enabled", false))));
        assertEquals("Player glass disabled", GlassGeometry.previewStatus(config(Map.of("enabled", true, "player", false))));
        var batterySaver = AppearanceProfiles.resolve(Map.of("schema_version", 1, "enabled", true),
                AppearanceProfiles.SystemAccessibilityState.DEFAULT, true, true);
        assertEquals("Battery Saver · Flat glass", GlassGeometry.previewStatus(batterySaver));
    }

    @Test public void classicProtectsCompactTargets() {
        assertEquals(0, GlassGeometry.dockHorizontalInsetDp(240, 5, 1f, true));
        assertEquals(6, GlassGeometry.dockHorizontalInsetDp(252, 5, 1f, true));
    }
}
