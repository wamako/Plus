package com.lenerd46.spotifyplus.theme;

public final class AlbumGradientColors {
    public static int[] stops(int artwork, int background, boolean animated) {

        return new int[]{artwork, animated ? artwork & 0x00FFFFFF : background};
    }

    public static int[] stops(int artwork, int background, boolean animated,
                              com.lenerd46.spotifyplus.features.AppearanceProfiles.ResolvedAppearanceConfig config) {
        if (config.amoled()) background=0xff000000;
        if (!config.artworkGradients()) return new int[]{background,background};
        int end = animated && !config.amoled() ? artwork & 0x00ffffff : background;
        if(config.highContrast() && (artwork>>>24)!=0)
            artwork=ThemeContrast.blend(artwork,0xff000000,ThemeContrast.scrimAlpha(artwork,0,7)/255f);
        if (config.preset() == com.lenerd46.spotifyplus.features.AppearanceProfiles.Preset.QUALITY)
            return new int[]{artwork, ThemeContrast.blend(artwork, end, .45f), end};
        return new int[]{artwork,end};
    }

    public static boolean matchesBaseFade(int start, int end, int resourceStart, int resourceEnd) {
        return (start == resourceStart || start == 0x00181818 || start == 0x00121212)
                && (end == resourceEnd || end == 0xFF121212);
    }
    private AlbumGradientColors() {}
}
