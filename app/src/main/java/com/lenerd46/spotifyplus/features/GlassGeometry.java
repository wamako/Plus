package com.lenerd46.spotifyplus.features;

/**
 * Shared density-aware geometry and diffusion calibration rules used consistently across
 * {@link GlassStyle}, {@link GlassPreview}, {@link SharedGlassBackdrop}, and {@link GlassLens}.
 */
final class GlassGeometry {
    private GlassGeometry() {}

    /**
     * Resolves horizontal dock margin in dp. Preserves the modern 18 dp stepped silhouette wherever
     * tabs keep comfortable width, reducing smoothly when compact widths, 5-tab layouts, or large
     * font scales need space so every tab stays at least 48 dp wide whenever physically possible.
     */
    static int dockHorizontalInsetDp(int availableWidthDp, int tabCount, float fontScale, boolean classic) {
        int tabs = Math.max(1, tabCount);
        if (classic) return availableWidthDp <= 0 ? 12
                : Math.max(0, Math.min(12, (availableWidthDp - 48 * tabs) / 2));
        if (availableWidthDp <= 0) return 18;
        float scale = Math.max(1.0f, fontScale);
        float comfortablePerTab = 64f * Math.min(1.25f, scale);
        for (int candidate : new int[]{18, 12, 8}) {
            if ((availableWidthDp - 2f * candidate) / tabs >= comfortablePerTab) return candidate;
        }
        if ((availableWidthDp - 24f) / tabs >= 56f) return 12;
        for (int candidate : new int[]{8, 4, 0}) {
            if ((availableWidthDp - 2f * candidate) / tabs >= 48f) return candidate;
        }
        return 0;
    }

    /** Density-scaled specular rim stroke width in pixels. */
    static float strokeWidthPx(float density, boolean cardSurface, boolean playerSurface, boolean highContrast) {
        float d = Math.max(1f, density);
        if (cardSurface) {
            return Math.max(1f, (highContrast ? 1.5f : 0.85f) * d);
        }
        if (playerSurface) {
            return Math.max(highContrast ? 2f : 1f, (highContrast ? 2.0f : 1.0f) * d);
        }
        return Math.max(highContrast ? 2f : 1f, (highContrast ? 2.0f : 1.25f) * d);
    }

    /** Half-stroke inset so the outer stroke edge sits flush inside bounds at every screen density. */
    static float insetPx(float strokeWidthPx) {
        return Math.max(0.5f, strokeWidthPx * 0.5f);
    }

    /** Shared corner-radius clamp for drawables, previews, and the AGSL lens shader. */
    static float clampedCornerRadius(float requestedRadius, int width, int height, float insetPx) {
        float maxRadius = Math.min(width, height) * 0.5f - insetPx;
        return Math.max(0f, Math.min(requestedRadius, maxRadius));
    }

    /** Fractional GPU Gaussian sigma used by SharedGlassBackdrop for the downsampled strip. */
    static float gpuBlurSigma(int radius) {
        if (radius <= 0) return 0f;
        return radius == 1 ? 0.45f : radius == 2 ? 1.1f : radius == 3 ? 1.85f : (float) radius;
    }

    /** Calibrated box-blur radius for the 192x48 preview buffer to mirror SharedGlassBackdrop's sigma progression. */
    static int previewBlurRadius(int radius) {
        if (radius <= 0) return 0;
        return switch (radius) {
            case 1 -> 1;
            case 2 -> 1;
            case 3 -> 2;
            default -> 3;
        };
    }

    /** Calibrated box-blur pass count for the 192x48 preview buffer. */
    static int previewBlurPasses(int radius, int configuredPasses) {
        if (radius <= 0 || configuredPasses <= 0) return 0;
        return switch (radius) {
            case 1 -> 1;
            case 2 -> 2;
            case 3 -> Math.min(2, configuredPasses);
            default -> Math.min(3, Math.max(2, configuredPasses));
        };
    }

    /** Human-friendly preview subtitle copy (moves raw radius/ms timings to diagnostics). */
    static String previewStatus(AppearanceProfiles.ResolvedAppearanceConfig config) {
        if (!config.glassEnabled()) return "Glass disabled";
        if (!config.player()) return "Player glass disabled";
        if (config.reducedTransparency()) return "Opaque surfaces";
        if (config.powerSave()) return "Battery Saver · Flat glass";
        if (!config.captureEnabled()) return "Flat glass";
        String level = switch (config.radius()) {
            case 0 -> "Off";
            case 1 -> "Crisp";
            case 2 -> "Low";
            case 3 -> "Medium";
            default -> "High";
        };
        return "Live blur · " + level;
    }
}
