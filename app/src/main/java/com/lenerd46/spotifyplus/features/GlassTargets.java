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
    static boolean navigation(String id) {
        return id.equals("bottom_navigation") || id.equals("bottom_navigation_container")
                || id.equals("navigation_bar") || id.equals("navigation_bar_container")
                || id.equals("bottom_nav") || id.equals("bottom_bar") || id.equals("tab_bar");
    }
    public static String category(String className,String resourceName,boolean clickable){
        String id=resourceName.toLowerCase(Locale.ROOT),name=className.toLowerCase(Locale.ROOT);
        if(id.equals("settings_root"))return null;
        if(id.equals("now_playing_bar")||id.equals("now_playing_bar_layout")||id.equals("now_playing_bar_container")
                ||id.equals("floating_now_playing_bar")||id.equals("nowplaying_bar")
                ||id.contains("miniplayer")||id.contains("mini_player")
                ||navigation(id))return "player";
        if(id.contains("context_menu")||id.contains("contextmenu")||id.contains("side_drawer")||id.contains("sidedrawer"))return "menus";
        if(name.endsWith("appbarlayout")||id.equals("app_bar")||id.equals("toolbar")||id.equals("toolbar_wrapper")||id.endsWith("_toolbar"))return "headers";
        if(clickable&&(id.startsWith("settings_")||id.endsWith("_card")||name.endsWith("materialcardview")))return "cards";
        return null;
    }
}
