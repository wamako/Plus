package com.lenerd46.spotifyplus.theme;

/**
 * Extracts a vivid, representative accent/seed color from album or podcast artwork pixels.
 * Prefers high-chroma accents over large dark/gray areas while enforcing a minimum sampled
 * pixel share so tiny noise specks or badges on monochrome covers do not falsely tint them.
 */
public final class ArtworkColorExtractor {
    private static final int HUE_BUCKETS = 36; // 10-degree hue bins
    private static final int SAT_BUCKETS = 4;
    private static final int VAL_BUCKETS = 4;
    private static final int BUCKET_COUNT = HUE_BUCKETS * SAT_BUCKETS * VAL_BUCKETS;

    /** Minimum sampled hue-family pixel share required for a chromatic swatch to override a monochrome cover. */
    public static final double MIN_CHROMATIC_SHARE = 0.018; // 1.8%

    private ArtworkColorExtractor() {}

    public static int extract(int[] pixels) {
        if (pixels == null || pixels.length == 0) return 0xFF121212;

        int[] bucketPop = new int[BUCKET_COUNT];
        long[] bucketR = new long[BUCKET_COUNT];
        long[] bucketG = new long[BUCKET_COUNT];
        long[] bucketB = new long[BUCKET_COUNT];
        int[] huePop = new int[HUE_BUCKETS];

        long totalR = 0;
        long totalG = 0;
        long totalB = 0;
        int totalOpaque = 0;

        for (int pixel : pixels) {
            if ((pixel >>> 24) < 128) continue;
            int r = (pixel >>> 16) & 255;
            int g = (pixel >>> 8) & 255;
            int b = pixel & 255;
            totalOpaque++;
            totalR += r;
            totalG += g;
            totalB += b;

            int max = Math.max(r, Math.max(g, b));
            int min = Math.min(r, Math.min(g, b));
            int delta = max - min;
            float chroma = delta / 255f;
            float value = max / 255f;
            float sat = max == 0 ? 0f : (delta / (float) max);

            // Exclude near-black, low-chroma gray, and blown-out white glare from chromatic candidates.
            if (chroma < 0.14f || sat < 0.22f || value < 0.14f) continue;
            if (value > 0.96f && sat < 0.12f) continue;

            float hue = rgbHue(r, g, b, max, delta);
            int hBin = Math.min(HUE_BUCKETS - 1, (int) (hue / 360f * HUE_BUCKETS));
            int sBin = Math.min(SAT_BUCKETS - 1, (int) (sat * SAT_BUCKETS));
            int vBin = Math.min(VAL_BUCKETS - 1, (int) (value * VAL_BUCKETS));
            int idx = (hBin * SAT_BUCKETS + sBin) * VAL_BUCKETS + vBin;

            huePop[hBin]++;
            bucketPop[idx]++;
            bucketR[idx] += r;
            bucketG[idx] += g;
            bucketB[idx] += b;
        }

        if (totalOpaque == 0) return 0xFF121212;

        // Compute circular 3-bin (30-degree) hue-family populations so coherent color gradients stay grouped.
        int[] familyPop = new int[HUE_BUCKETS];
        for (int h = 0; h < HUE_BUCKETS; h++) {
            int prev = (h + HUE_BUCKETS - 1) % HUE_BUCKETS;
            int next = (h + 1) % HUE_BUCKETS;
            familyPop[h] = huePop[prev] + huePop[h] + huePop[next];
        }

        int bestBucket = -1;
        double bestScore = Double.NEGATIVE_INFINITY;

        for (int h = 0; h < HUE_BUCKETS; h++) {
            double familyShare = familyPop[h] / (double) totalOpaque;
            if (familyShare < MIN_CHROMATIC_SHARE) continue;

            for (int s = 0; s < SAT_BUCKETS; s++) {
                for (int v = 0; v < VAL_BUCKETS; v++) {
                    int idx = (h * SAT_BUCKETS + s) * VAL_BUCKETS + v;
                    int pop = bucketPop[idx];
                    if (pop == 0) continue;

                    int avgR = (int) (bucketR[idx] / pop);
                    int avgG = (int) (bucketG[idx] / pop);
                    int avgB = (int) (bucketB[idx] / pop);

                    int max = Math.max(avgR, Math.max(avgG, avgB));
                    int min = Math.min(avgR, Math.min(avgG, avgB));
                    double avgChroma = (max - min) / 255.0;
                    double avgVal = max / 255.0;
                    double avgSat = max == 0 ? 0.0 : (max - min) / (double) max;

                    if (avgChroma < 0.14 || avgSat < 0.22) continue;

                    // Combine sublinear area share with superlinear chroma/saturation so vivid
                    // accents beat large dark/gray areas without letting tiny specks win.
                    double bucketShare = pop / (double) totalOpaque;
                    double effectiveShare = Math.max(bucketShare, familyShare * 0.55);
                    double areaWeight = Math.pow(effectiveShare, 0.52);
                    double chromaWeight = Math.pow(avgChroma, 1.85) * Math.pow(avgSat, 1.25);
                    double brightnessWeight = 0.65 + 0.55 * (1.0 - Math.abs(avgVal - 0.62));
                    double score = areaWeight * chromaWeight * brightnessWeight;

                    if (score > bestScore) {
                        bestScore = score;
                        bestBucket = idx;
                    }
                }
            }
        }

        if (bestBucket >= 0) {
            int pop = bucketPop[bestBucket];
            int r = (int) (bucketR[bestBucket] / pop);
            int g = (int) (bucketG[bestBucket] / pop);
            int b = (int) (bucketB[bestBucket] / pop);
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }

        // Monochrome / grayscale cover fallback: return clean achromatic average when average chroma is tiny.
        int avgR = (int) (totalR / totalOpaque);
        int avgG = (int) (totalG / totalOpaque);
        int avgB = (int) (totalB / totalOpaque);
        int max = Math.max(avgR, Math.max(avgG, avgB));
        int min = Math.min(avgR, Math.min(avgG, avgB));
        if ((max - min) / 255f < 0.08f) {
            int gray = Math.round(0.2126f * avgR + 0.7152f * avgG + 0.0722f * avgB);
            return 0xFF000000 | (gray << 16) | (gray << 8) | gray;
        }
        return 0xFF000000 | (avgR << 16) | (avgG << 8) | avgB;
    }

    private static float rgbHue(int r, int g, int b, int max, int delta) {
        if (delta == 0) return 0f;
        float h;
        if (max == r) {
            h = 60f * (((g - b) / (float) delta) % 6f);
        } else if (max == g) {
            h = 60f * (((b - r) / (float) delta) + 2f);
        } else {
            h = 60f * (((r - g) / (float) delta) + 4f);
        }
        return h < 0f ? h + 360f : h;
    }
}
