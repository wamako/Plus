package com.lenerd46.spotifyplus.api2;

import org.junit.Test;
import java.util.Set;
import static org.junit.Assert.*;

public class UnifiedSettingsBridgeTest {
    @Test public void onlyBuiltInSettingsMayUseReservedBridge() {
        assertTrue(UnifiedSettingsBridge.authorized("com.lenerd.settings","@unified/layout"));
        assertFalse(UnifiedSettingsBridge.authorized("com.wamako.shuffle","@unified/layout"));
        assertFalse(UnifiedSettingsBridge.authorized("com.lenerd.settings","other-key"));
        assertFalse(UnifiedSettingsBridge.authorized(null,"@unified/layout"));
    }

    @Test public void rejectUnknownAndWronglyTypedAppearanceWrites() {
        for (String name : new String[]{"crystal","liquid_glass","frosted","artwork","classic"})
            assertTrue(UnifiedSettingsBridge.validAppearanceValue("glass_style",name));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("glass_style","unknown"));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("glass_style",3));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("preset","quality"));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("override_glass_intensity",73));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("override_scrim_opacity",255));
        assertTrue(UnifiedSettingsBridge.validAppearanceValue("override_blur_level",null));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("override_glass_intensity",101));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("enabled","true"));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("preset","unrecognized"));
        assertFalse(UnifiedSettingsBridge.validAppearanceValue("foreign_setting",null));
        for (Integer ms : new Integer[]{null, 0, 100, 120, 150, 250, 500, 1000, 2000}) {
            assertTrue("Expected valid cadence: " + ms,
                    UnifiedSettingsBridge.validAppearanceValue("override_capture_interval_ms", ms));
        }
        for (Object invalid : new Object[]{-1, 1, 99, 2001, "250"}) {
            assertFalse("Expected invalid cadence: " + invalid,
                    UnifiedSettingsBridge.validAppearanceValue("override_capture_interval_ms", invalid));
        }
    }

    @Test public void nativeChildRoutesDoNotExposeASecondSettingsHome() {
        for (String page : Set.of("theme", "extensions", "developer", "ui-order", "backup", "about")) {
            assertTrue(UnifiedSettingsBridge.isNativeChildPage(page));
        }
        for (String page : Set.of("home", "general", "glass", "layout", "unknown")) {
            assertFalse(UnifiedSettingsBridge.isNativeChildPage(page));
        }
        assertFalse(UnifiedSettingsBridge.isNativeChildPage(null));
    }

    @Test public void backupAllowlistIncludesExistingLayoutStore() {
        assertTrue(StorageBackupHelper.isAllowedBackupPrefName("SpotifyPlusLayout", Set.of()));
        assertFalse(StorageBackupHelper.isAllowedBackupPrefName("../SpotifyPlusLayout", Set.of()));
    }

    @Test public void contextRevisionChangesOnRevisionBumpOrConfigurationChange() {
        String base = UnifiedSettingsBridge.contextRevisionKey(412, 1.0f);
        assertEquals(base, UnifiedSettingsBridge.contextRevisionKey(412, 1.0f));
        assertNotEquals(base, UnifiedSettingsBridge.contextRevisionKey(800, 1.0f));
        assertNotEquals(base, UnifiedSettingsBridge.contextRevisionKey(412, 1.3f));

        UnifiedSettingsBridge.bumpContextRevision();
        assertNotEquals(base, UnifiedSettingsBridge.contextRevisionKey(412, 1.0f));
    }
}
