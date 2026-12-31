package com.lenerd46.spotifyplus.features;
import org.junit.Test;
import static org.junit.Assert.*;
public class GlassTargetsTest {
    @Test public void scriptedSurfacesOptInWithoutDecoratingPreviewsOrPageBackgrounds() {
        assertEquals("headers", GlassTargets.taggedCategory("plus:header"));
        assertEquals("cards", GlassTargets.taggedCategory("plus:card"));
        assertEquals("cards", GlassTargets.taggedCategory("plus:action"));
        for (Object tag : new Object[]{null, 1, "plus:page", "plus:field", "theme-preview", "card"})
            assertNull(GlassTargets.taggedCategory(tag));
    }
    @Test public void settingsPageBlocksTouchesWithoutBecomingAGlassCard() {
        assertNull(GlassTargets.category("CircularRevealCoordinatorLayout","settings_root",true));
        assertEquals("cards",GlassTargets.category("LinearLayout","settings_theme",true));
        assertEquals("headers",GlassTargets.category("MaterialToolbar","theme_toolbar",true));
    }
    @Test public void restrictsBlurToContainersAndKeepsMediaCardsStatic() {
        for (String id : new String[]{"context_menu_button","toolbar_context_menu_button",
                "home_hubs_context_menu_item_dismiss","bottom_sheet_handle","side_drawer_main_layout_config"})
            assertNull(id,GlassTargets.category("android.view.View",id,true));
        for (String id : new String[]{"design_bottom_sheet","bottom_sheet_content","feedback_menu_content"})
            assertEquals("menus",GlassTargets.category("android.widget.FrameLayout",id,false));
        for (String id : new String[]{"search_playlist_card","search_album_card","search_show_card"})
            assertEquals("cards",GlassTargets.category("android.widget.LinearLayout",id,false));
        assertNull(GlassTargets.category("android.widget.ImageView","search_album_card",true));
        assertNull(GlassTargets.category("androidx.compose.ui.platform.ComposeView","bottom_sheet_content",true));
        assertTrue(GlassTargets.filterChip("com.spotify.encoreconsumermobile.elements.chipbutton.ChipButtonView",""));
        assertTrue(GlassTargets.filterChip("android.widget.Button","library_filter_type_chip"));
        assertFalse(GlassTargets.filterChip("android.widget.ImageView","chip_icon_view"));
    }
    @Test public void identifiesNativeSurfacesWithoutTouchingArtworkOrText(){
        assertEquals("player",GlassTargets.category("android.widget.FrameLayout","now_playing_bar",false));
        assertEquals("headers",GlassTargets.category("com.google.android.material.appbar.AppBarLayout","",false));
        assertEquals("menus",GlassTargets.category("android.widget.LinearLayout","context_menu_root",false));
        assertEquals("player",GlassTargets.category("android.widget.FrameLayout","navigation_bar",false));
        assertNull(GlassTargets.category("android.widget.FrameLayout","navigation_bar_window_insets_space",false));
        assertNull(GlassTargets.category("android.widget.FrameLayout","now_playing_bar_anchor_item",false));
        assertNull(GlassTargets.category("android.widget.ImageView","cover_art",true));
        assertNull(GlassTargets.category("android.widget.TextView","title",false));
    }
    @Test public void syncOffsetChipTagUsesRimOnlyChipPathAndNeverOpaqueCard() {
        assertTrue(GlassTargets.taggedChip("plus:chip"));
        assertFalse(GlassTargets.taggedChip("plus:action"));
        assertFalse(GlassTargets.taggedChip(null));
        assertNull(GlassTargets.taggedCategory("plus:chip"));
    }
    @Test public void navigationAndFilterChipHelpersAreCaseInsensitiveAndNullSafe() {
        for (String id : new String[]{"Navigation_Bar","BOTTOM_NAVIGATION_CONTAINER","Bottom_Nav","TAB_BAR","Bottom_Bar"}) {
            assertTrue(id, GlassTargets.navigation(id));
        }
        assertFalse(GlassTargets.navigation(null));
        assertFalse(GlassTargets.navigation(""));
        assertFalse(GlassTargets.navigation("navigation_bar_window_insets_space"));
        assertTrue(GlassTargets.filterChip("android.widget.Button","LIBRARY_FILTER_TYPE_CHIP"));
        assertTrue(GlassTargets.filterChip("android.widget.Button","Filter_Chip"));
        assertFalse(GlassTargets.filterChip(null,null));
    }
    @Test public void zeroAllocCategoryMatchingIsLocaleInvariantAndNullSafe() {
        java.util.Locale previous = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr"));
            assertEquals("player", GlassTargets.category("FrameLayout", "MINI_PLAYER_CONTAINER", false));
            assertEquals("player", GlassTargets.category("FrameLayout", "NAVIGATION_BAR", false));
            assertEquals("cards", GlassTargets.category("com.google.android.material.card.MaterialCardView", "", true));
            assertEquals("headers", GlassTargets.category("com.google.android.material.appbar.AppBarLayout", "", false));
            assertNull(GlassTargets.category("androidx.compose.ui.platform.ComposeView", "SETTINGS_THEME", true));
            assertNull(GlassTargets.category("android.widget.ImageView", "SEARCH_ALBUM_CARD", true));
            assertNull(GlassTargets.category(null, null, false));
            assertNull(GlassTargets.category("", "", true));
            assertFalse(GlassTargets.filterChip("com.spotify.chipbuttonview", ""));
            assertTrue(GlassTargets.filterChip("com.spotify.ChipButtonView", ""));
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }
    @Test public void resourceScopeCacheIsolatesScopesAndCachesNegativeLookups() {
        var cache = new GlassStyle.ResourceScopeCache<Object>();
        Object hostResources = new Object();
        Object moduleResources = new Object();
        int[] calls = {0};

        assertEquals("", cache.resolve(hostResources, -1, (r, id) -> { calls[0]++; return "no_id"; }));
        assertEquals("", cache.resolve(null, 42, (r, id) -> { calls[0]++; return "null_scope"; }));
        assertEquals(0, calls[0]);

        assertEquals("now_playing_bar", cache.resolve(hostResources, 42, (r, id) -> { calls[0]++; return "now_playing_bar"; }));
        assertEquals("now_playing_bar", cache.resolve(hostResources, 42, (r, id) -> { calls[0]++; return "should_not_run"; }));
        assertEquals(1, calls[0]);

        assertEquals("settings_theme", cache.resolve(moduleResources, 42, (r, id) -> { calls[0]++; return "settings_theme"; }));
        assertEquals(2, calls[0]);
        assertEquals("now_playing_bar", cache.resolve(hostResources, 42, (r, id) -> { calls[0]++; return "wrong"; }));
        assertEquals(2, calls[0]);

        assertEquals("", cache.resolve(hostResources, 99, (r, id) -> { calls[0]++; return null; }));
        assertEquals("", cache.resolve(hostResources, 99, (r, id) -> { calls[0]++; return "should_not_retry"; }));
        assertEquals(3, calls[0]);
    }
    @Test public void compositeCardSwitchTagsMapToCardsAndPlainSwitchTagsStayUnthemed() {
        assertEquals("cards", GlassTargets.taggedCategory("plus:card:switch:on"));
        assertEquals("cards", GlassTargets.taggedCategory("plus:card:switch:off"));
        assertNull(GlassTargets.taggedCategory("plus:switch:on"));
        assertNull(GlassTargets.taggedCategory("plus:switch:off"));
    }
    @Test public void extensionStyleSwitchSemanticsTrackStateTransitionsWithoutDuplicateLegacyEvents() {
        ExtensionStyle.SwitchSemantics mount = ExtensionStyle.resolveSwitchSemantics(null, false);
        assertEquals(android.widget.Switch.class.getName(), mount.className());
        assertTrue(mount.checkable());
        assertFalse(mount.checked());
        assertEquals("Off", mount.stateDescription());
        assertFalse(mount.notifyLegacyStateChange());

        ExtensionStyle.SwitchSemantics toggledOn = ExtensionStyle.resolveSwitchSemantics(false, true);
        assertTrue(toggledOn.checked());
        assertEquals("On", toggledOn.stateDescription());
        assertTrue(toggledOn.notifyLegacyStateChange());

        ExtensionStyle.SwitchSemantics repeatedOn = ExtensionStyle.resolveSwitchSemantics(true, true);
        assertTrue(repeatedOn.checked());
        assertEquals("On", repeatedOn.stateDescription());
        assertFalse(repeatedOn.notifyLegacyStateChange());
    }
    @Test public void extensionStyleSuppressesPrematureClickEventOnlyWhenNotDispatching() {
        int clicked = android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED;
        int focused = android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED;
        assertTrue(ExtensionStyle.shouldSuppressPrematureClickEvent(false, clicked));
        assertFalse(ExtensionStyle.shouldSuppressPrematureClickEvent(true, clicked));
        assertFalse(ExtensionStyle.shouldSuppressPrematureClickEvent(false, focused));
    }
}
