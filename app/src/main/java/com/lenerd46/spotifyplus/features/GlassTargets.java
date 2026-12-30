package com.lenerd46.spotifyplus.features;
import java.util.Locale;
public final class GlassTargets {
    private GlassTargets(){}
    // Script views use the host's Resources, so module resource IDs are unreliable here.
    public static String taggedCategory(Object tag) {
        if ("plus:header".equals(tag)) return "headers";
        if ("plus:card".equals(tag) || "plus:action".equals(tag)) return "cards";
        return null;
    }
    static boolean taggedChip(Object tag) {
        return "plus:chip".equals(tag);
    }
    static boolean navigation(String id) {
        if (id == null || id.isEmpty()) return false;
        String lower = id.toLowerCase(Locale.ROOT);
        return lower.equals("bottom_navigation") || lower.equals("bottom_navigation_container")
                || lower.equals("navigation_bar") || lower.equals("navigation_bar_container")
                || lower.equals("bottom_nav") || lower.equals("bottom_bar") || lower.equals("tab_bar");
    }
    static boolean filterChip(String type, String id) {
        String lowerId = id == null ? "" : id.toLowerCase(Locale.ROOT);
        return (type != null && type.endsWith(".ChipButtonView")) || lowerId.equals("filter_chip")
                || lowerId.equals("library_filter_type_chip") || lowerId.equals("podcast_topic_chip");
    }

    private static boolean sheet(String id) {
        return switch (id) {
            case "context_menu", "contextmenu", "context_menu_root", "context_menu_container",
                 "side_drawer", "sidedrawer", "side_drawer_container", "side_drawer_root",
                 "bottom_sheet_root", "bottom_sheet_content", "design_bottom_sheet",
                 "feedback_menu_content", "expanded_menu" -> true;
            default -> false;
        };
    }

    public static String category(String className,String resourceName,boolean clickable){
        String id=resourceName.toLowerCase(Locale.ROOT),name=className.toLowerCase(Locale.ROOT);
        if(id.equals("settings_root"))return null;
        if(id.equals("now_playing_bar")||id.equals("now_playing_bar_layout")||id.equals("now_playing_bar_container")
                ||id.equals("floating_now_playing_bar")||id.equals("nowplaying_bar")
                ||id.contains("miniplayer")||id.contains("mini_player")
                ||navigation(id))return "player";
        if (name.endsWith("composeview") || name.endsWith("imageview")) return null;
        if (sheet(id)) return "menus";
        if (name.endsWith("appbarlayout") || id.equals("app_bar") || id.equals("browse_app_bar")
                || id.equals("app_bar_layout") || id.equals("toolbar") || id.equals("toolbar_wrapper")
                || id.endsWith("_toolbar")) return "headers";
        if (id.equals("search_album_card") || id.equals("search_playlist_card")
                || id.equals("search_audiobook_card") || id.equals("search_podcast_episode_card")
                || id.equals("search_show_card") || (id.equals("card_root") && clickable)) return "cards";
        if(clickable&&(id.startsWith("settings_")||id.endsWith("_card")||name.endsWith("materialcardview")))return "cards";
        return null;
    }
}
