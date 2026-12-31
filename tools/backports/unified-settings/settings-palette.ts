/** Shared Settings-only colors and WCAG sRGB contrast helpers; populated from the native appearance profile when available. */
export const settingsColors = {
    background: '#141b1b', surface: '#202b27', pressed: '#2a4136',
    border: '#40534a', text: '#f5f7f5', secondary: '#bfcac5', accent: '#1ed760',
};
export type SettingsPalette = typeof settingsColors;
export function updateSettingsPalette(palette?: Partial<SettingsPalette>) {
    if (!palette) return;
    for (const key of Object.keys(settingsColors) as Array<keyof SettingsPalette>) {
        const value=palette[key];
        if (typeof value==='string' && /^#[0-9a-f]{6}$/i.test(value)) settingsColors[key]=value;
    }
}

const HEX_COLOR = /^#[0-9a-f]{6}$/i;

function parseHexRgb(hex: string): [number, number, number] {
    const clean = HEX_COLOR.test(hex) ? hex.slice(1) : '141b1b';
    return [
        parseInt(clean.slice(0, 2), 16),
        parseInt(clean.slice(2, 4), 16),
        parseInt(clean.slice(4, 6), 16),
    ];
}

function formatHexRgb(r: number, g: number, b: number): string {
    const clamp = (v: number) => Math.max(0, Math.min(255, Math.round(v)));
    return '#' + [r, g, b].map(v => clamp(v).toString(16).padStart(2, '0')).join('').toUpperCase();
}

function relativeLuminance(hex: string): number {
    const [r, g, b] = parseHexRgb(hex).map(v => {
        const s = v / 255;
        return s <= 0.04045 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

/** Exact WCAG 2.1 sRGB contrast ratio between two opaque #RRGGBB colors. */
export function contrastRatio(first: string, second: string): number {
    const a = relativeLuminance(first);
    const b = relativeLuminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

/** Composites an opaque foreground at alpha (0..1) over an opaque background. */
export function compositeOver(foreground: string, alpha: number, background: string): string {
    const t = Math.max(0, Math.min(1, alpha));
    const [fr, fg, fb] = parseHexRgb(foreground);
    const [br, bg, bb] = parseHexRgb(background);
    return formatHexRgb(br + (fr - br) * t, bg + (fg - bg) * t, bb + (fb - bb) * t);
}

/** Picks the higher-contrast foreground (dark vs light) for the actual button or chip fill, guaranteed >= 4.5:1 for all sRGB fills. */
export function readableForeground(background: string, dark = '#07170E', light = '#FFFFFF'): string {
    const darkRatio = contrastRatio(dark, background);
    const lightRatio = contrastRatio(light, background);
    const preferred = darkRatio >= lightRatio ? dark : light;
    if (Math.max(darkRatio, lightRatio) >= 4.5) return preferred;
    return contrastRatio('#000000', background) >= contrastRatio('#FFFFFF', background) ? '#000000' : '#FFFFFF';
}

/** Ensures preferred text meets minimum WCAG contrast over background by blending toward the best readable polarity. */
export function ensureReadableText(preferred: string, background: string, minimum = 4.5): string {
    if (contrastRatio(preferred, background) >= minimum) return preferred;
    const target = readableForeground(background, '#07170E', '#FFFFFF');
    const [pr, pg, pb] = parseHexRgb(preferred);
    const [tr, tg, tb] = parseHexRgb(target);
    for (let step = 1; step <= 100; step++) {
        const t = step / 100;
        const candidate = formatHexRgb(pr + (tr - pr) * t, pg + (tg - pg) * t, pb + (tb - pb) * t);
        if (contrastRatio(candidate, background) >= minimum) return candidate;
    }
    return target;
}

export type ThemeDraftLike = {
    enabled: boolean;
    autoTheme?: boolean;
    autoThemeStyle?: string;
    autoThemeFade?: boolean;
    seedColor?: string;
    generatorStyle?: string;
    artworkBlend?: number;
    manualOverrides?: boolean;
    overrideSlots?: Record<string, string>;
    colors: Record<string, string>;
};

/**
 * Applies a Complete Control color edit: when `accent` changes, recalculates `onAccent`
 * automatically unless the user explicitly pinned `onAccent` in `overrideSlots`.
 */
export function applyCompleteControlColorEdit<T extends ThemeDraftLike>(
    previous: T,
    role: string,
    value: string,
): T {
    const nextOverrides: Record<string, string> = { ...(previous.overrideSlots ?? {}), [role]: value };
    const nextColors: Record<string, string> = { ...previous.colors, [role]: value };
    if (role === 'accent' && !previous.overrideSlots?.onAccent) {
        nextColors.onAccent = readableForeground(value, '#0A0C0E', '#FFFFFF');
    }
    return {
        ...previous,
        enabled: true,
        manualOverrides: true,
        overrideSlots: nextOverrides,
        colors: nextColors,
    };
}

/** Clears an explicit `onAccent` pin and immediately derives a readable `onAccent` from the current `accent`. */
export function unpinOnAccent<T extends ThemeDraftLike>(previous: T): T {
    const remaining: Record<string, string> = { ...(previous.overrideSlots ?? {}) };
    delete remaining.onAccent;
    const accent = previous.colors.accent ?? '#1ED760';
    return {
        ...previous,
        manualOverrides: Object.keys(remaining).length > 0,
        overrideSlots: remaining,
        colors: {
            ...previous.colors,
            onAccent: readableForeground(accent, '#0A0C0E', '#FFFFFF'),
        },
    };
}

/**
 * Clears all slot pins (`overrideSlots`) while keeping the current custom palette colors intact
 * for manual mode, and derives a readable `onAccent` foreground from the current `accent`.
 */
export function clearPinnedOverrides<T extends ThemeDraftLike>(previous: T): T {
    const accent = previous.colors.accent ?? '#1ED760';
    return {
        ...previous,
        manualOverrides: false,
        overrideSlots: {},
        colors: {
            ...previous.colors,
            onAccent: readableForeground(accent, '#0A0C0E', '#FFFFFF'),
        },
    };
}

export type GeneratorInputs = {
    seedColor: string;
    generatorStyle: string;
};

export function baselineGeneratorInputs(source?: ThemeDraftLike): GeneratorInputs {
    return {
        seedColor: source?.seedColor ?? source?.colors.accent ?? '#1ED760',
        generatorStyle: source?.generatorStyle ?? 'neutral',
    };
}

export function hasGeneratorInputsDiverged(current: GeneratorInputs, baseline: GeneratorInputs): boolean {
    return current.seedColor.trim().toUpperCase() !== baseline.seedColor.trim().toUpperCase()
        || current.generatorStyle !== baseline.generatorStyle;
}

/** Reverts visible generator inputs back to the current draft's baseline without touching unrelated draft edits. */
export function revertGeneratorInputs(baseline: GeneratorInputs): GeneratorInputs {
    return {
        seedColor: baseline.seedColor,
        generatorStyle: baseline.generatorStyle,
    };
}

export type DerivedThemeNotices = {
    dirty: boolean;
    generatorInputsDiverged: boolean;
    canApply: boolean;
    canDiscard: boolean;
    generatorNotice: string;
    footerNotice: string;
};

/**
 * Derives button availability and status notices directly from current state so:
 * - editing generator inputs after generation or alongside another toggle blocks Apply until Generate or Revert inputs;
 * - stale generator success copy is replaced immediately when inputs diverge;
 * - toggling an option twice back to the saved state clears "Changes pending" automatically.
 */
export function deriveThemeNotices(params: {
    draft?: ThemeDraftLike;
    saved?: ThemeDraftLike;
    currentInputs: GeneratorInputs;
    baselineInputs: GeneratorInputs;
    lastOutcome?: { kind: 'none' } | { kind: 'generated' } | { kind: 'applied'; message: string };
    hasError?: boolean;
}): DerivedThemeNotices {
    const dirty = isThemeDraftDirty(params.draft, params.saved);
    const savedBaseline = baselineGeneratorInputs(params.saved);
    const generatorInputsDiverged = hasGeneratorInputsDiverged(params.currentInputs, params.baselineInputs);
    const inputsDifferFromSaved = hasGeneratorInputsDiverged(params.currentInputs, savedBaseline);
    const canApply = dirty && !generatorInputsDiverged;
    const canDiscard = dirty || generatorInputsDiverged || inputsDifferFromSaved;
    const outcome = params.lastOutcome ?? { kind: 'none' };

    if (params.hasError) {
        return {
            dirty,
            generatorInputsDiverged,
            canApply,
            canDiscard,
            generatorNotice: '',
            footerNotice: '',
        };
    }

    if (generatorInputsDiverged) {
        const message = dirty
            ? 'Generator inputs changed. Select Generate theme to update the preview, or Revert inputs to apply your other changes.'
            : 'Generator inputs changed. Select Generate theme before Apply theme becomes available.';
        return {
            dirty,
            generatorInputsDiverged,
            canApply,
            canDiscard,
            generatorNotice: '',
            footerNotice: message,
        };
    }

    if (dirty) {
        if (outcome.kind === 'generated') {
            return {
                dirty,
                generatorInputsDiverged,
                canApply,
                canDiscard,
                generatorNotice: 'Preview updated. Tap Apply theme to save.',
                footerNotice: '',
            };
        }
        return {
            dirty,
            generatorInputsDiverged,
            canApply,
            canDiscard,
            generatorNotice: '',
            footerNotice: 'Changes pending. Tap Apply theme to save.',
        };
    }

    return {
        dirty,
        generatorInputsDiverged,
        canApply,
        canDiscard,
        generatorNotice: '',
        footerNotice: outcome.kind === 'applied' ? outcome.message : '',
    };
}

/**
 * Resolves paired outer/inner focus ring colors so a focused button always maintains >= 3:1
 * (in practice >= 4.5:1) contrast against BOTH the surrounding page background (via the outer
 * 2dp ring across a 2dp background gap) AND the actual rendered button fill (via the inner stroke).
 */
export function focusIndicatorColors(buttonFill: string, pageBackground: string, preferredOuter = '#F5F7F5'): {
    outerRing: string;
    innerRing: string;
} {
    return {
        outerRing: ensureReadableText(preferredOuter, pageBackground, 4.5),
        innerRing: readableForeground(buttonFill, '#07170E', '#FFFFFF'),
    };
}

/** Returns true when a theme draft differs from the last saved configuration. */
export function isThemeDraftDirty(draft?: ThemeDraftLike, saved?: ThemeDraftLike): boolean {
    if (!draft || !saved) return false;
    if ((draft.seedColor ?? '').toUpperCase() !== (saved.seedColor ?? '').toUpperCase()
        || (draft.generatorStyle ?? 'neutral') !== (saved.generatorStyle ?? 'neutral')
        || (draft.artworkBlend ?? 0.18) !== (saved.artworkBlend ?? 0.18)
        || draft.enabled !== saved.enabled
        || !!draft.autoTheme !== !!saved.autoTheme
        || (draft.autoThemeStyle ?? 'neutral') !== (saved.autoThemeStyle ?? 'neutral')
        || (draft.autoThemeFade ?? true) !== (saved.autoThemeFade ?? true)
        || !!draft.manualOverrides !== !!saved.manualOverrides) {
        return true;
    }
    const draftOverrides = draft.overrideSlots ?? {};
    const savedOverrides = saved.overrideSlots ?? {};
    const overrideKeys = new Set([...Object.keys(draftOverrides), ...Object.keys(savedOverrides)]);
    for (const key of overrideKeys) {
        if ((draftOverrides[key] ?? '').toUpperCase() !== (savedOverrides[key] ?? '').toUpperCase()) return true;
    }
    const colorKeys = new Set([...Object.keys(draft.colors), ...Object.keys(saved.colors)]);
    for (const key of colorKeys) {
        if ((draft.colors[key] ?? '').toUpperCase() !== (saved.colors[key] ?? '').toUpperCase()) return true;
    }
    return false;
}
