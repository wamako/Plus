package com.lenerd46.spotifyplus.theme;

public final class BackdropBlur {
    public enum Profile {
        UNIFORM, HEADER, SHEET;

        // Limit work per refresh on the UI thread. Keep the existing resolution for thin strips.
        public double captureScale(int width, int height, int passes) {
            if (this == UNIFORM || passes <= 0) return 1;
            double work = (double)width * height * passes;
            return work <= 36000 ? 1 : Math.sqrt(36000 / work);
        }
    }

    /** A fractional box kernel, strongest at the top of headers and inside sheets.
     * Only the two existing downsampled capture buffers are needed. */
    public static void apply(int[] pixels, int[] scratch, int width, int height, int radius, Profile profile) {
        if (profile == Profile.UNIFORM || height < 2) {
            apply(pixels, scratch, width, height, radius);
            return;
        }
        for (int axis=0; axis<2; axis++) {
            int[] src = axis==0 ? pixels : scratch;
            int[] dst = axis==0 ? scratch : pixels;
            int stride = axis==0 ? 1 : width;
            for (int y=0; y<height; y++) {
                float t = y / (float)(height-1);
                if (profile == Profile.HEADER) t = 1f-t;
                // Maintain a low frost floor so scrolling text never becomes a sharp copy.
                float r = radius * (.35f + .65f * t*t*(3-2*t));
                int whole = (int)r;
                int fringe = Math.round((r-whole)*256);
                int weight = (2*whole+1)*256 + 2*fringe;
                for (int x=0; x<width; x++) {
                    int index = y*width+x;
                    int pos = axis==0 ? x : y;
                    int last = (axis==0 ? width : height)-1;
                    // Only the two fringe samples have fractional weight. Accumulate the
                    // interior in pairs of 16-bit lanes (at most 11 samples per channel).
                    int rb=0, ag=0;
                    for (int k=-whole; k<=whole; k++) {
                        int offset = Math.max(-pos, Math.min(last-pos,k));
                        int c = src[index+offset*stride];
                        rb += c & 0x00ff00ff;
                        ag += (c>>>8) & 0x00ff00ff;
                    }
                    int left = src[index-Math.min(pos,whole+1)*stride];
                    int right = src[index+Math.min(last-pos,whole+1)*stride];
                    int a = (ag>>>16)*256 + ((left>>>24)+(right>>>24))*fringe;
                    int red = (rb>>>16)*256 + (((left>>>16)&255)+((right>>>16)&255))*fringe;
                    int green = (ag&65535)*256 + (((left>>>8)&255)+((right>>>8)&255))*fringe;
                    int blue = (rb&65535)*256 + ((left&255)+(right&255))*fringe;
                    dst[index] = (a/weight<<24) | (red/weight<<16) | (green/weight<<8) | blue/weight;
                }
            }
        }
    }

    public static void apply(int[] pixels, int[] scratch, int width, int height, int radius) {
        pass(pixels, scratch, width, height, radius, true);
        pass(scratch, pixels, width, height, radius, false);
    }

    private static void pass(int[] input, int[] output, int width, int height, int radius, boolean horizontal) {
        int length = horizontal ? width : height;
        int lines = horizontal ? height : width;
        int step = horizontal ? 1 : width;
        int count = radius * 2 + 1;
        for (int line = 0; line < lines; line++) {
            int start = horizontal ? line * width : line;
            int alpha = 0, red = 0, green = 0, blue = 0;
            for (int k = -radius; k <= radius; k++) {
                int color = input[start + Math.max(0, Math.min(length - 1, k)) * step];
                alpha += color >>> 24;
                red += (color >>> 16) & 255;
                green += (color >>> 8) & 255;
                blue += color & 255;
            }
            for (int position = 0; position < length; position++) {
                output[start + position * step] = (alpha / count << 24) | (red / count << 16) | (green / count << 8) | blue / count;
                int outgoing = input[start + Math.max(0, position - radius) * step];
                int incoming = input[start + Math.min(length - 1, position + radius + 1) * step];
                alpha += (incoming >>> 24) - (outgoing >>> 24);
                red += ((incoming >>> 16) & 255) - ((outgoing >>> 16) & 255);
                green += ((incoming >>> 8) & 255) - ((outgoing >>> 8) & 255);
                blue += (incoming & 255) - (outgoing & 255);
            }
        }
    }

    private BackdropBlur() {}
}
