package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ThemeChromeStateTest {
    private static AppearanceProfiles.ResolvedAppearanceConfig config(Map<String, Object> raw) {
        Map<String, Object> map = new HashMap<>(raw);
        map.put("schema_version", 1);
        return AppearanceProfiles.resolve(map, AppearanceProfiles.SystemAccessibilityState.DEFAULT);
    }

    @Test
    public void navigationFadeWorksWithoutCustomThemeAndPreservesZeroAlpha() {
        var liveGlass = config(Map.of("enabled", true, "glass_style", "liquid_glass"));
        var crystal = config(Map.of("enabled", true, "glass_style", "crystal"));
        var glassOff = config(Map.of("enabled", false));

        // Default Spotify theme (paletteEnabled=false) + live Glass active -> caps alpha, keeps host RGB.
        int hostColor = 0xEE121212;
        int defaultGlass = ThemeChromeState.resolveNavigationBottomColor(
                hostColor, false, false, 0xFF121212, 0xFF121212, liveGlass);
        assertEquals(0x38121212, defaultGlass);

        // Crystal caps lower than Liquid Glass.
        int crystalFade = ThemeChromeState.resolveNavigationBottomColor(
                hostColor, false, false, 0xFF121212, 0xFF121212, crystal);
        assertEquals(0x18121212, crystalFade);

        // Active theme + live Glass -> uses theme base RGB and caps alpha in a single pass.
        int themedGlass = ThemeChromeState.resolveNavigationBottomColor(
                hostColor, true, false, 0xFF3A1560, 0xFF3A1560, liveGlass);
        assertEquals(0x383A1560, themedGlass);

        // Active theme + Glass off -> uses theme RGB with host alpha (no alpha cap).
        int themedNoGlass = ThemeChromeState.resolveNavigationBottomColor(
                hostColor, true, false, 0xFF3A1560, 0xFF3A1560, glassOff);
        assertEquals(0xEE3A1560, themedNoGlass);

        // Opt-out (neither theme nor glass) -> restores exact host color.
        assertEquals(hostColor, ThemeChromeState.resolveNavigationBottomColor(
                hostColor, false, false, 0xFF3A1560, 0xFF3A1560, glassOff));

        // Zero alpha from host scroll/hide must ALWAYS stay transparent (alpha == 0).
        int hidden = 0x00121212;
        assertEquals(0, ThemeChromeState.resolveNavigationBottomColor(
                hidden, true, false, 0xFF3A1560, 0xFF3A1560, liveGlass) >>> 24);
        assertEquals(0, ThemeChromeState.resolveNavigationBottomColor(
                hidden, true, true, 0xFF3A1560, 0xCC3A1560, liveGlass) >>> 24);
        assertEquals(0, ThemeChromeState.resolveNavigationBottomColor(
                hidden, false, false, 0xFF121212, 0xFF121212, liveGlass) >>> 24);
    }

    @Test
    public void navigationFadeFallbackDrawableUsedOnlyWhenHostSetterUnavailable() {
        var liveGlass = config(Map.of("enabled", true, "glass_style", "liquid_glass"));
        var glassOff = config(Map.of("enabled", false));

        // Host setter working -> NEVER stack a fallback NavigationFade drawable.
        assertFalse(ThemeChromeState.shouldUseFallbackNavigationDrawable(true, 0xEE121212, true, false, liveGlass));
        assertFalse(ThemeChromeState.shouldUseFallbackNavigationDrawable(true, 0xEE121212, true, true, liveGlass));

        // Host setter missing -> use fallback drawable only when active AND host alpha > 0.
        assertTrue(ThemeChromeState.shouldUseFallbackNavigationDrawable(false, 0xEE121212, true, false, liveGlass));
        assertTrue(ThemeChromeState.shouldUseFallbackNavigationDrawable(false, 0xEE121212, false, false, liveGlass));
        assertFalse(ThemeChromeState.shouldUseFallbackNavigationDrawable(false, 0x00121212, true, false, liveGlass));
        assertFalse(ThemeChromeState.shouldUseFallbackNavigationDrawable(false, 0xEE121212, false, false, glassOff));
    }

    @Test
    public void shortcutCardRestoresThemeThenHostAndProtectsRecycledBindings() {
        Object hostTint = new Object();
        Object hostText = new Object();
        Object glassTint = new Object();
        Object glassText = new Object();
        Object themeTint = new Object();
        Object themeText = new Object();

        var state = new ThemeChromeState.SlotRestore<Object>();
        var textState = new ThemeChromeState.SlotRestore<Object>();

        // 1. Apply card glass over host original.
        state.recordBeforeApply(hostTint, glassTint);
        textState.recordBeforeApply(hostText, glassText);

        // 2. Turn card glass OFF while theme stays ON -> apply theme surface; original host tint stays preserved!
        state.recordBeforeApply(glassTint, themeTint);
        textState.recordBeforeApply(glassText, themeText);
        assertSame(hostTint, state.original());

        // 3. Turn theme OFF -> current still matches lastApplied, so original host tint & text restore!
        assertTrue(state.shouldRestore(themeTint));
        assertSame(hostTint, state.consumeRestore(themeTint));
        assertTrue(textState.shouldRestore(themeText));
        assertSame(hostText, textState.consumeRestore(themeText));
        assertFalse(state.isApplied());

        // 4. Recycled card protection: Theme applied, then host rebinds a brand new stateful tint ->
        //    turning theme OFF must NOT overwrite the newer host binding!
        Object recycledHostTint = new Object();
        state.recordBeforeApply(hostTint, themeTint);
        assertFalse("Must not overwrite a newer host binding on a recycled card",
                state.shouldRestore(recycledHostTint));
        assertNull(state.consumeRestore(recycledHostTint));
        assertFalse(state.isApplied());
    }
}
