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
}
