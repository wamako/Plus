package com.lenerd46.spotifyplus.features;

public final class GlassTargets {
    private GlassTargets() {}

    private static char toLowerAscii(char c) {
        return (c >= 'A' && c <= 'Z') ? (char) (c + ('a' - 'A')) : c;
    }

    private static boolean eqAscii(String s, String lower) {
        int len = lower.length();
        if (s == null || s.length() != len) return false;
        for (int i = 0; i < len; i++) {
            if (toLowerAscii(s.charAt(i)) != lower.charAt(i)) return false;
        }
        return true;
    }

    private static boolean startsWithAscii(String s, String lowerPrefix) {
        int len = lowerPrefix.length();
        if (s == null || s.length() < len) return false;
        for (int i = 0; i < len; i++) {
            if (toLowerAscii(s.charAt(i)) != lowerPrefix.charAt(i)) return false;
        }
        return true;
    }

    private static boolean endsWithAscii(String s, String lowerSuffix) {
        int sLen = s == null ? -1 : s.length();
        int len = lowerSuffix.length();
        if (sLen < len) return false;
        int offset = sLen - len;
        for (int i = 0; i < len; i++) {
            if (toLowerAscii(s.charAt(offset + i)) != lowerSuffix.charAt(i)) return false;
        }
        return true;
    }

    private static boolean containsAscii(String s, String lowerNeedle) {
        if (s == null) return false;
        int nLen = lowerNeedle.length();
        int max = s.length() - nLen;
        outer:
        for (int i = 0; i <= max; i++) {
            for (int j = 0; j < nLen; j++) {
                if (toLowerAscii(s.charAt(i + j)) != lowerNeedle.charAt(j)) continue outer;
            }
            return true;
        }
        return false;
    }

    // Script views use the host's Resources, so module resource IDs are unreliable here.
    public static String taggedCategory(Object tag) {
        if ("plus:header".equals(tag)) return "headers";
        if ("plus:card".equals(tag) || "plus:action".equals(tag)) return "cards";
        if (tag instanceof String s && s.startsWith("plus:card:")) return "cards";
        return null;
    }

    static boolean taggedChip(Object tag) {
        return "plus:chip".equals(tag);
    }

    static boolean navigation(String id) {
        if (id == null || id.isEmpty()) return false;
        return eqAscii(id, "bottom_navigation") || eqAscii(id, "bottom_navigation_container")
                || eqAscii(id, "navigation_bar") || eqAscii(id, "navigation_bar_container")
                || eqAscii(id, "bottom_nav") || eqAscii(id, "bottom_bar") || eqAscii(id, "tab_bar");
    }

    static boolean filterChip(String type, String id) {
        return (type != null && type.endsWith(".ChipButtonView"))
                || (id != null && !id.isEmpty() && (eqAscii(id, "filter_chip")
                || eqAscii(id, "library_filter_type_chip") || eqAscii(id, "podcast_topic_chip")));
    }

    private static boolean sheet(String id) {
        return eqAscii(id, "context_menu") || eqAscii(id, "contextmenu")
                || eqAscii(id, "context_menu_root") || eqAscii(id, "context_menu_container")
                || eqAscii(id, "side_drawer") || eqAscii(id, "sidedrawer")
                || eqAscii(id, "side_drawer_container") || eqAscii(id, "side_drawer_root")
                || eqAscii(id, "bottom_sheet_root") || eqAscii(id, "bottom_sheet_content")
                || eqAscii(id, "design_bottom_sheet") || eqAscii(id, "feedback_menu_content")
                || eqAscii(id, "expanded_menu");
    }

    public static String category(String className, String resourceName, boolean clickable) {
        boolean hasId = resourceName != null && !resourceName.isEmpty();
        if (hasId) {
            if (eqAscii(resourceName, "settings_root")) return null;
            if (eqAscii(resourceName, "now_playing_bar")
                    || eqAscii(resourceName, "now_playing_bar_layout")
                    || eqAscii(resourceName, "now_playing_bar_container")
                    || eqAscii(resourceName, "floating_now_playing_bar")
                    || eqAscii(resourceName, "nowplaying_bar")
                    || containsAscii(resourceName, "miniplayer")
                    || containsAscii(resourceName, "mini_player")
                    || navigation(resourceName)) {
                return "player";
            }
        }
        if (endsWithAscii(className, "composeview") || endsWithAscii(className, "imageview")) return null;
        if (hasId && sheet(resourceName)) return "menus";
        if (endsWithAscii(className, "appbarlayout")
                || (hasId && (eqAscii(resourceName, "app_bar")
                || eqAscii(resourceName, "browse_app_bar")
                || eqAscii(resourceName, "app_bar_layout")
                || eqAscii(resourceName, "toolbar")
                || eqAscii(resourceName, "toolbar_wrapper")
                || endsWithAscii(resourceName, "_toolbar")))) {
            return "headers";
        }
        if (hasId && (eqAscii(resourceName, "search_album_card")
                || eqAscii(resourceName, "search_playlist_card")
                || eqAscii(resourceName, "search_audiobook_card")
                || eqAscii(resourceName, "search_podcast_episode_card")
                || eqAscii(resourceName, "search_show_card")
                || (eqAscii(resourceName, "card_root") && clickable))) {
            return "cards";
        }
        if (clickable && ((hasId && (startsWithAscii(resourceName, "settings_")
                || endsWithAscii(resourceName, "_card")))
                || endsWithAscii(className, "materialcardview"))) {
            return "cards";
        }
        return null;
    }
}
