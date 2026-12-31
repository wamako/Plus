package com.lenerd46.spotifyplus.theme;

import com.lenerd46.spotifyplus.features.AppearanceProfiles;

/**
 * Pure state-transition helpers for single-owner bottom navigation fades ([01])
 * and Home shortcut card tint/text restoration ([04]).
 */
public final class ThemeChromeState {
    private ThemeChromeState() {}

    /**
     * Resolves the single bottom color passed to Spotify's bottom navigation gradient view.
     * Preserves zero alpha from scroll/hide transitions, works both with and without a custom theme,
     * and restores the exact host color on opt-out.
     */
    public static int resolveNavigationBottomColor(
            int hostColor,
            boolean paletteEnabled,
            boolean animatedBackground,
            int baseBackground,
            int animatedFadeBase,
            AppearanceProfiles.ResolvedAppearanceConfig config
    ) {
        int hostAlpha = hostColor >>> 24;
        if (hostAlpha == 0) return hostColor;
        if (animatedBackground) {
            int fade = config.navigationFade(animatedFadeBase);
            int alpha = Math.min(hostAlpha, fade >>> 24);
            return (alpha << 24) | (fade & 0x00FFFFFF);
        }
        if (paletteEnabled) {
            int themed = (hostAlpha << 24) | (baseBackground & 0x00FFFFFF);
            return config.navigationFade(themed);
        }
        return config.navigationFade(hostColor);
    }

    /**
     * Returns true only when the host view lacks a working bottom-color setter AND
     * a plus-owned fade is currently active for a non-transparent host state.
     */
    public static boolean shouldUseFallbackNavigationDrawable(
            boolean hasHostSetter,
            Integer hostBottomColor,
            boolean paletteEnabled,
            boolean animatedBackground,
            AppearanceProfiles.ResolvedAppearanceConfig config
    ) {
        if (hasHostSetter) return false;
        if (hostBottomColor != null && (hostBottomColor >>> 24) == 0) return false;
        boolean liveGlassFade = config.wantsGlass("player", true) && config.captureEnabled()
                && !config.classic() && !config.paletteModified() && config.scrimAlpha() < 255;
        return animatedBackground || paletteEnabled || liveGlassFade;
    }

    /**
     * Tracks original vs module-applied values (such as ColorStateList tints) on views that may be
     * recycled by RecyclerView. Preserves the host's original value across repeated module updates
     * and refuses to overwrite a newer host binding on opt-out.
     */
    public static final class SlotRestore<T> {
        private T original;
        private T lastApplied;
        private boolean applied;

        public void recordBeforeApply(T current, T nextApplied) {
            if (!applied || current != lastApplied) {
                original = current;
            }
            lastApplied = nextApplied;
            applied = true;
        }

        public boolean isApplied() {
            return applied;
        }

        public T original() {
            return original;
        }

        public boolean shouldRestore(T current) {
            return applied && current == lastApplied;
        }

        /**
         * Ends module ownership and returns the saved original value if {@code current} is still
         * the value this module applied; returns {@code null} if the host already rebound a newer value.
         */
        public T consumeRestore(T current) {
            boolean restore = shouldRestore(current);
            T saved = restore ? original : null;
            applied = false;
            lastApplied = null;
            return saved;
        }
    }
}
