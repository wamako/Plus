export type ThemeStyle = 'light' | 'dark' | 'neutral';

const WHITE = '#FFFFFF';
const NEAR_BLACK = '#0A0C0E';

const clamp = (value: number, min: number, max: number) => Math.max(min, Math.min(max, value));

function hexToRgb(value: string): [number, number, number] {
    const clean = value.startsWith('#') ? value.slice(1) : value;
    return [
        parseInt(clean.slice(0, 2), 16),
        parseInt(clean.slice(2, 4), 16),
        parseInt(clean.slice(4, 6), 16),
    ];
}

function rgbToHex(r: number, g: number, b: number): string {
    return '#' + [r, g, b]
        .map(v => Math.round(clamp(v, 0, 255)).toString(16).padStart(2, '0'))
        .join('')
        .toUpperCase();
}

function rgbToHsl(value: string): [number, number, number] {
    const [r8, g8, b8] = hexToRgb(value);
    const r = r8 / 255, g = g8 / 255, b = b8 / 255;
    const max = Math.max(r, g, b), min = Math.min(r, g, b), delta = max - min;
    const l = (max + min) / 2;
    if (delta <= 1e-6) return [0, 0, l];
    const s = delta / (1 - Math.abs(2 * l - 1));
    let h = max === r ? ((g - b) / delta) % 6 : max === g ? (b - r) / delta + 2 : (r - g) / delta + 4;
    h = (h * 60 + 360) % 360;
    return [h, clamp(s, 0, 1), clamp(l, 0, 1)];
}

function hslToHex(hue: number, saturation: number, lightness: number): string {
    const h = ((hue % 360) + 360) % 360;
    const s = clamp(saturation, 0, 1);
    const l = clamp(lightness, 0, 1);
    const c = (1 - Math.abs(2 * l - 1)) * s;
    const x = c * (1 - Math.abs(((h / 60) % 2) - 1));
    const m = l - c / 2;
    const [r, g, b] = h < 60 ? [c, x, 0]
        : h < 120 ? [x, c, 0]
        : h < 180 ? [0, c, x]
        : h < 240 ? [0, x, c]
        : h < 300 ? [x, 0, c]
        : [c, 0, x];
    return rgbToHex((r + m) * 255, (g + m) * 255, (b + m) * 255);
}

function luminance(value: string): number {
    const channels = hexToRgb(value).map(v => v / 255);
    const weights = [0.2126, 0.7152, 0.0722];
    return channels.reduce((sum, ch, idx) => {
        const lin = ch <= 0.04045 ? ch / 12.92 : ((ch + 0.055) / 1.055) ** 2.4;
        return sum + weights[idx] * lin;
    }, 0);
}

function contrast(first: string, second: string): number {
    const a = luminance(first), b = luminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

function blend(first: string, second: string, amount: number): string {
    const [r1, g1, b1] = hexToRgb(first);
    const [r2, g2, b2] = hexToRgb(second);
    return rgbToHex(r1 + (r2 - r1) * amount, g1 + (g2 - g1) * amount, b1 + (b2 - b1) * amount);
}

function ensureContrast(foreground: string, background: string, target: string, minimum: number): string {
    if (contrast(foreground, background) >= minimum) return foreground;
    for (let step = 1; step <= 100; step++) {
        const candidate = blend(foreground, target, step / 100);
        if (contrast(candidate, background) >= minimum) return candidate;
    }
    return target;
}

function ensureOnMultiple(foreground: string, backgrounds: string[], minimum: number): string {
    let current = foreground;
    for (const bg of backgrounds) {
        current = ensureContrast(current, bg, WHITE, minimum);
    }
    return current;
}

function clampDarkSurface(color: string, minWhiteContrast: number): string {
    if (contrast(WHITE, color) >= minWhiteContrast) return color;
    for (let step = 1; step <= 100; step++) {
        const candidate = blend(color, '#000000', step / 100);
        if (contrast(WHITE, candidate) >= minWhiteContrast) return candidate;
    }
    return '#121212';
}

function colorAtLuminance(
    hue: number,
    saturation: number,
    targetLuminance: number,
    maxLuminance: number,
    minWhiteContrast: number,
): string {
    const clampedTarget = Math.min(targetLuminance, maxLuminance);
    let lo = 0.01, hi = 0.80;
    let best = hslToHex(hue, saturation, lo);
    for (let i = 0; i < 24; i++) {
        const mid = (lo + hi) * 0.5;
        const candidate = hslToHex(hue, saturation, mid);
        const lum = luminance(candidate);
        if (lum <= clampedTarget && contrast(WHITE, candidate) >= minWhiteContrast) {
            best = candidate;
            lo = mid;
        } else {
            hi = mid;
        }
    }
    if (contrast(WHITE, best) < minWhiteContrast) {
        best = clampDarkSurface(best, minWhiteContrast);
    }
    return best;
}

function colorAtLuminanceUnbounded(hue: number, saturation: number, targetLuminance: number): string {
    let lo = 0.02, hi = 0.94;
    let best = hslToHex(hue, saturation, 0.5);
    let bestDiff = Number.POSITIVE_INFINITY;
    for (let i = 0; i < 22; i++) {
        const mid = (lo + hi) * 0.5;
        const candidate = hslToHex(hue, saturation, mid);
        const lum = luminance(candidate);
        const diff = Math.abs(lum - targetLuminance);
        if (diff < bestDiff) {
            bestDiff = diff;
            best = candidate;
        }
        if (lum < targetLuminance) lo = mid;
        else hi = mid;
    }
    return best;
}

/**
 * Generates rich dark-tinted artwork surfaces with crisp white primary text and verified WCAG
 * contrast across Dark, Neutral, and Light styles (mirroring ThemePaletteGenerator.java).
 */
export function generateTheme(seed: string, style: ThemeStyle): Record<string, string> {
    if (!/^#[0-9a-f]{6}$/i.test(seed)) throw new Error('Choose a valid color using #RRGGBB.');
    if (!['light', 'dark', 'neutral'].includes(style)) throw new Error('Choose light, dark, or neutral.');

    const [hue, seedSat] = rgbToHsl(seed);
    const chromatic = seedSat >= 0.08;
    const tint = chromatic ? clamp((seedSat - 0.06) / 0.16, 0.15, 1) : 0;
    const boosted = chromatic ? Math.pow(seedSat, 0.45) : 0;

    let bgSat: number, cardSat: number;
    let bgLum: number, bgHiLum: number, bgPressLum: number, frameLum: number;
    let surfLum: number, surfHiLum: number, surfPressLum: number;
    let maxSurfaceLum: number, primaryMinRatio: number;

    if (style === 'dark') {
        bgSat = chromatic ? clamp(Math.max(boosted * 0.82, 0.56), 0.56, 0.78) * tint : 0;
        cardSat = chromatic ? clamp(Math.max(boosted * 0.96, 0.70), 0.70, 0.90) * tint : 0;
        bgLum = 0.012; bgHiLum = 0.028; bgPressLum = 0.006; frameLum = 0.019;
        surfLum = 0.030; surfHiLum = 0.036; surfPressLum = 0.022;
        maxSurfaceLum = 0.0368;
        primaryMinRatio = 12.0;
    } else if (style === 'light') {
        bgSat = chromatic ? clamp(Math.max(boosted * 1.14, 0.92), 0.90, 1.00) * tint : 0;
        cardSat = chromatic ? clamp(Math.max(boosted * 1.20, 0.96), 0.94, 1.00) * tint : 0;
        bgLum = 0.128; bgHiLum = 0.158; bgPressLum = 0.104; frameLum = 0.144;
        surfLum = 0.164; surfHiLum = 0.178; surfPressLum = 0.140;
        maxSurfaceLum = 0.181;
        primaryMinRatio = 4.5;
    } else {
        bgSat = chromatic ? clamp(Math.max(boosted * 1.06, 0.86), 0.84, 0.98) * tint : 0;
        cardSat = chromatic ? clamp(Math.max(boosted * 1.12, 0.92), 0.90, 1.00) * tint : 0;
        bgLum = 0.052; bgHiLum = 0.079; bgPressLum = 0.038; frameLum = 0.066;
        surfLum = 0.084; surfHiLum = 0.096; surfPressLum = 0.068;
        maxSurfaceLum = 0.098;
        primaryMinRatio = 7.0;
    }

    const background = colorAtLuminance(hue, bgSat, bgLum, maxSurfaceLum, primaryMinRatio);
    const backgroundHighlight = colorAtLuminance(hue, cardSat, bgHiLum, maxSurfaceLum, primaryMinRatio);
    const backgroundPress = colorAtLuminance(hue, bgSat, bgPressLum, maxSurfaceLum, primaryMinRatio);
    const frame = colorAtLuminance(hue, cardSat, frameLum, maxSurfaceLum, primaryMinRatio);
    const surface = colorAtLuminance(hue, cardSat, surfLum, maxSurfaceLum, primaryMinRatio);
    const surfaceHighlight = colorAtLuminance(hue, cardSat, surfHiLum, maxSurfaceLum, primaryMinRatio);
    const surfacePress = colorAtLuminance(hue, cardSat, surfPressLum, maxSurfaceLum, primaryMinRatio);

    const subduedSat = chromatic
        ? clamp(cardSat * (style === 'light' ? 0.14 : 0.24), 0.06, style === 'light' ? 0.14 : 0.22)
        : 0;
    const subduedBase = hslToHex(hue, subduedSat, style === 'light' ? 0.95 : 0.84);
    const iconSubduedBase = hslToHex(hue, subduedSat, style === 'light' ? 0.94 : 0.80);
    const worstPrimarySurface = style === 'light' ? surface : surfaceHighlight;

    let textSubdued = ensureOnMultiple(subduedBase, [background, surface, worstPrimarySurface], 4.55);
    let essentialSubdued = ensureOnMultiple(iconSubduedBase, [background, surface, worstPrimarySurface], 4.55);
    if (style === 'light') {
        textSubdued = ensureContrast(textSubdued, surfaceHighlight, WHITE, 3.85);
        essentialSubdued = ensureContrast(essentialSubdued, surfaceHighlight, WHITE, 3.85);
    }

    let accent: string;
    if (chromatic) {
        const accentSat = clamp(Math.max(boosted * 1.15, 0.88), 0.85, 1.00);
        accent = colorAtLuminanceUnbounded(hue, accentSat, style === 'light' ? 0.58 : 0.50);
        accent = ensureContrast(accent, surface, WHITE, 3.4);
    } else {
        accent = '#EFF3F6';
    }
    const onAccent = contrast(NEAR_BLACK, accent) >= contrast(WHITE, accent) ? NEAR_BLACK : WHITE;
    const accentHighlight = blend(accent, WHITE, 0.14);
    const accentPress = blend(accent, NEAR_BLACK, 0.18);
    const accentText = ensureOnMultiple(
        chromatic ? blend(accent, WHITE, style === 'light' ? 0.38 : 0.14) : WHITE,
        [background, surface],
        4.55,
    );

    const decorative = colorAtLuminanceUnbounded(hue, cardSat * 0.65, style === 'light' ? 0.36 : 0.24);
    const negative = ensureOnMultiple('#FF7A88', [background, surface], 4.5);
    const warning = ensureOnMultiple('#FFBD4A', [background, surface], 4.5);
    const positive = ensureOnMultiple('#47E680', [background, surface], 4.5);
    const announcement = ensureOnMultiple('#7CB8FF', [background, surface], 4.5);

    return {
        background,
        backgroundHighlight,
        backgroundPress,
        surface,
        surfaceHighlight,
        surfacePress,
        frame,
        text: WHITE,
        textSubdued,
        essential: WHITE,
        essentialSubdued,
        accent,
        accentHighlight,
        accentPress,
        accentText,
        onAccent,
        decorative,
        negative,
        warning,
        positive,
        announcement,
        onArtwork: WHITE,
    };
}
