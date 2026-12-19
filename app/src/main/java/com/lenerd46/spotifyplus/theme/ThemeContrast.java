package com.lenerd46.spotifyplus.theme;

/** WCAG relative luminance and contrast for opaque ARGB colors. */
public final class ThemeContrast {
    private static final double[] LINEAR = new double[256];
    static {
        for (int channel=0;channel<LINEAR.length;channel++) {
            double value=channel/255.0;
            LINEAR[channel]=value<=.04045?value/12.92:Math.pow((value+.055)/1.055,2.4);
        }
    }
    private ThemeContrast() {}

    public static double luminance(int color) {
        return .2126 * linear((color >>> 16) & 255)
                + .7152 * linear((color >>> 8) & 255) + .0722 * linear(color & 255);
    }

    private static double linear(int channel) {
        return LINEAR[channel];
    }

    public static double ratio(int first, int second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    public static int blend(int first, int second, float amount) {
        int result = 0;
        for (int shift = 0; shift <= 24; shift += 8) {
            int a = (first >>> shift) & 255, b = (second >>> shift) & 255;
            result |= Math.round(a + (b - a) * amount) << shift;
        }
        return result;
    }

    public static int bestText(int background) {
        return ratio(0xffffffff, background) >= ratio(0xff000000, background)
                ? 0xffffffff : 0xff000000;
    }

    public static int ensure(int foreground, int background, int target, double minimum) {
        if (ratio(foreground, background) >= minimum) return foreground;
        if (ratio(target, background) < minimum) target = bestText(background);
        for (int step = 1; step <= 100; step++) {
            int candidate = blend(foreground, target, step / 100f);
            if (ratio(candidate, background) >= minimum) return candidate;
        }
        return target;
    }

    /** Composite the given ARGB source over an opaque destination. */
    public static int over(int source, int destination) {
        return blend(destination | 0xff000000, source | 0xff000000, (source >>> 24)/255f);
    }

    public static int readableScrim(int backdrop, int scrimColor, int tint, int floor, double minimum) {
        int low=Math.max(0,Math.min(255,floor)), high=255;
        if (ratio(0xffffffff,over(tint,over((scrimColor&0xffffff)|(low<<24),backdrop)))>=minimum) return low;
        while (low<high) {
            int alpha=(low+high)/2;
            int composited=over(tint,over((scrimColor&0xffffff)|(alpha<<24),backdrop));
            if (ratio(0xffffffff,composited)>=minimum) high=alpha;
            else low=alpha+1;
        }
        return low;
    }

    public static int scrimAlpha(int color, int floor, double minimum) {
        return readableScrim(color,0xff000000,0, floor,minimum);
    }
}
