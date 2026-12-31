import {
    applyCompleteControlColorEdit,
    baselineGeneratorInputs,
    clearPinnedOverrides,
    compositeOver,
    contrastRatio,
    deriveThemeNotices,
    ensureReadableText,
    focusIndicatorColors,
    readableForeground,
    revertGeneratorInputs,
    settingsColors,
    unpinOnAccent,
} from './settings-palette';
import { refreshSettingsWindow } from './unified-settings';
import React, { useState } from 'react';
import { SpotifyPlus } from 'spotifyplus';
import { Image, Pressable, ScrollView, Text, View } from 'spotifyplus/react';
import { ExtensionSettingItemRenderer, PRESSED_BACKGROUND } from './settings-components';
import { generateTheme, type ThemeStyle } from './theme-generator';

type ThemeState = ReturnType<typeof SpotifyPlus.Theme.get>;
type BaseThemeConfiguration = ThemeState['saved'];
type UnifiedThemeConfiguration = BaseThemeConfiguration & {
    manualOverrides?: boolean;
    overrideSlots?: Record<string, string>;
    seedColor?: string;
    generatorStyle?: ThemeStyle;
};
type LastOutcome = { kind: 'none' } | { kind: 'generated' } | { kind: 'applied'; message: string };

const ICONS = {
    expand: SpotifyPlus.Assets.image('assets/expand-more.svg'),
    collapse: SpotifyPlus.Assets.image('assets/expand-less.svg'),
};

const AUTO_STYLES = [
    { value: 'dark', label: 'Dark', description: 'Deepest obsidian artwork tint with crisp white text' },
    { value: 'neutral', label: 'Neutral', description: 'Balanced, richly saturated dark artwork surfaces with crisp white text' },
    { value: 'light', label: 'Light', description: 'Lifted vibrant artwork tint keeping crisp white text readable' },
];

const GENERATED_STYLES = [
    { value: 'dark', label: 'Dark', description: 'Deepest obsidian tint of your color with crisp white text' },
    { value: 'neutral', label: 'Neutral', description: 'Rich dark-tinted surface matching your color' },
    { value: 'light', label: 'Light', description: 'Lifted vibrant tint keeping white text high-contrast' },
];

const LABELS: Record<string, string> = {
    background: 'Page background', backgroundHighlight: 'Background highlight', backgroundPress: 'Background when pressed',
    surface: 'Cards and menus', surfaceHighlight: 'Card highlight', surfacePress: 'Card when pressed', frame: 'App frame',
    text: 'Primary text', textSubdued: 'Secondary text', essential: 'Icons', essentialSubdued: 'Secondary icons',
    accent: 'Accent buttons', accentHighlight: 'Accent highlight', accentPress: 'Accent when pressed', accentText: 'Accent text and icons', onAccent: 'Text on accent buttons',
    decorative: 'Borders and decoration', negative: 'Error text', warning: 'Warning text', positive: 'Success text', announcement: 'Information text', onArtwork: 'Text over artist artwork',
};

function ActionPillButton({
    label,
    accessibilityLabel,
    primary = false,
    disabled = false,
    containerBackground,
    onPress,
}: {
    label: string;
    accessibilityLabel?: string;
    primary?: boolean;
    disabled?: boolean;
    containerBackground: string;
    onPress: () => void;
}) {
    const pressedPrimary = compositeOver(settingsColors.accent, 0.82, containerBackground);
    return (
        <Pressable
            accessibilityLabel={accessibilityLabel ?? label}
            disabled={disabled}
            onPress={onPress}
            style={({ pressed, focused }) => {
                const fill = primary
                    ? (pressed ? pressedPrimary : settingsColors.accent)
                    : (pressed ? settingsColors.pressed : settingsColors.surface);
                const rings = focusIndicatorColors(fill, containerBackground, settingsColors.text);
                return {
                    minHeight: 48,
                    minWidth: 48,
                    maxWidth: '100%',
                    padding: 2,
                    borderRadius: 26,
                    borderWidth: 2,
                    borderColor: focused ? rings.outerRing : 'transparent',
                    opacity: disabled ? 0.45 : 1,
                    alignSelf: 'flex-start',
                };
            }}
        >
            {({ pressed, focused }) => {
                const fill = primary
                    ? (pressed ? pressedPrimary : settingsColors.accent)
                    : (pressed ? settingsColors.pressed : settingsColors.surface);
                const rings = focusIndicatorColors(fill, containerBackground, settingsColors.text);
                const textColor = primary
                    ? readableForeground(fill)
                    : ensureReadableText(settingsColors.text, fill, 4.5);
                return (
                    <View style={{
                        minHeight: 40,
                        maxWidth: '100%',
                        paddingVertical: 10,
                        paddingHorizontal: primary ? 18 : 14,
                        borderRadius: 22,
                        borderWidth: 2,
                        borderColor: focused ? rings.innerRing : (primary ? 'transparent' : settingsColors.border),
                        backgroundColor: fill,
                        alignItems: 'center',
                        justifyContent: 'center',
                    }}>
                        <Text style={{
                            color: textColor,
                            fontSize: 15,
                            fontWeight: primary ? '700' : '600',
                            flexShrink: 1,
                            textAlign: 'center',
                        }}>{label}</Text>
                    </View>
                );
            }}
        </Pressable>
    );
}

function ActionPillCard({
    heading,
    description,
    buttonLabel,
    accessibilityLabel,
    onPress,
}: {
    heading: string;
    description: string;
    buttonLabel: string;
    accessibilityLabel?: string;
    onPress: () => void;
}) {
    return (
        <View tag="plus:card" style={{ marginHorizontal: 10, marginVertical: 6, padding: 14, borderRadius: 20, backgroundColor: settingsColors.surface }}>
            <Text style={{ color: settingsColors.text, fontSize: 15, fontWeight: '600' }}>{heading}</Text>
            <Text style={{ color: settingsColors.secondary, fontSize: 13, marginTop: 4, marginBottom: 10 }}>{description}</Text>
            <ActionPillButton
                label={buttonLabel}
                accessibilityLabel={accessibilityLabel ?? buttonLabel}
                containerBackground={settingsColors.surface}
                onPress={onPress}
            />
        </View>
    );
}

export const ThemePage = () => {
    const [initial] = useState(() => {
        try { return { state: SpotifyPlus.Theme.get(), error: '' }; }
        catch (error) { return { state: null, error: String(error) }; }
    });
    const initialSaved = initial.state?.saved as UnifiedThemeConfiguration | undefined;
    const initialBaseline = baselineGeneratorInputs(initialSaved);
    const [state, setState] = useState<ThemeState | null>(initial.state);
    const [draft, setDraft] = useState<UnifiedThemeConfiguration | undefined>(initialSaved);
    const [error, setError] = useState(initial.error);
    const [lastOutcome, setLastOutcome] = useState<LastOutcome>({ kind: 'none' });
    const [colorsOpen, setColorsOpen] = useState(false);
    const [generatorOpen, setGeneratorOpen] = useState(false);
    const [seedColor, setSeedColor] = useState(initialBaseline.seedColor);
    const [generatorStyle, setGeneratorStyle] = useState<ThemeStyle>(initialBaseline.generatorStyle as ThemeStyle);
    const [baselineSeed, setBaselineSeed] = useState(initialBaseline.seedColor);
    const [baselineStyle, setBaselineStyle] = useState<ThemeStyle>(initialBaseline.generatorStyle as ThemeStyle);

    const persist = (next: UnifiedThemeConfiguration, appliedMessage = 'Applied.') => {
        try {
            const result = SpotifyPlus.Theme.set(next as BaseThemeConfiguration);
            const savedNext = result.saved as UnifiedThemeConfiguration;
            const nextBase = baselineGeneratorInputs(savedNext);
            refreshSettingsWindow();
            setState(result);
            setDraft(savedNext);
            setSeedColor(nextBase.seedColor);
            setGeneratorStyle(nextBase.generatorStyle as ThemeStyle);
            setBaselineSeed(nextBase.seedColor);
            setBaselineStyle(nextBase.generatorStyle as ThemeStyle);
            setError('');
            const msg = !result.supported
                ? 'Saved. The theme will apply when its hooks are available.'
                : result.failures.length ? '' : appliedMessage;
            setLastOutcome(msg ? { kind: 'applied', message: msg } : { kind: 'none' });
        } catch (err) {
            setError(String(err));
        }
    };

    const saved = state?.saved as UnifiedThemeConfiguration | undefined;
    const hasManualOverrides = !!(draft?.manualOverrides || (draft?.overrideSlots && Object.keys(draft.overrideSlots).length > 0));
    const onAccentPinned = !!(draft?.overrideSlots?.onAccent);
    const onAccentRatio = draft ? contrastRatio(draft.colors.onAccent, draft.colors.accent) : 21;
    const lowOnAccentContrast = onAccentRatio < 4.5;

    const derived = deriveThemeNotices({
        draft,
        saved,
        currentInputs: { seedColor, generatorStyle },
        baselineInputs: { seedColor: baselineSeed, generatorStyle: baselineStyle },
        lastOutcome,
        hasError: !!error,
    });

    const noticeColor = ensureReadableText(settingsColors.accent, settingsColors.background, 4.5);
    const errorColor = ensureReadableText('#FF8B9E', settingsColors.background, 4.5);
    const warningColor = ensureReadableText('#FFD179', settingsColors.background, 4.5);
    const surfaceWarningColor = ensureReadableText('#FFD179', settingsColors.surface, 4.5);

    const updateDraft = (updater: (current: UnifiedThemeConfiguration) => UnifiedThemeConfiguration) => {
        setDraft(previous => previous ? updater(previous) : previous);
        setError('');
        setLastOutcome({ kind: 'none' });
    };

    const handleClearPins = () => {
        updateDraft(current => clearPinnedOverrides(current));
    };

    const generate = () => {
        if (!draft) return;
        try {
            const colors = generateTheme(seedColor, generatorStyle);
            const next: UnifiedThemeConfiguration = {
                ...draft,
                enabled: true,
                autoTheme: false,
                seedColor,
                generatorStyle,
                manualOverrides: false,
                overrideSlots: {},
                colors: { ...draft.colors, ...colors },
            };
            setDraft(next);
            setBaselineSeed(seedColor);
            setBaselineStyle(generatorStyle);
            setError('');
            setLastOutcome({ kind: 'generated' });
        } catch (err) {
            setLastOutcome({ kind: 'none' });
            setError(String(err));
        }
    };

    const handleRevertInputs = () => {
        const reverted = revertGeneratorInputs({ seedColor: baselineSeed, generatorStyle: baselineStyle });
        setSeedColor(reverted.seedColor);
        setGeneratorStyle(reverted.generatorStyle as ThemeStyle);
        setError('');
    };

    const save = () => {
        if (!draft || !derived.canApply) return;
        persist(draft);
    };

    const reset = () => {
        const nextSaved = state?.saved as UnifiedThemeConfiguration | undefined;
        const savedBase = baselineGeneratorInputs(nextSaved);
        setDraft(nextSaved);
        setSeedColor(savedBase.seedColor);
        setGeneratorStyle(savedBase.generatorStyle as ThemeStyle);
        setBaselineSeed(savedBase.seedColor);
        setBaselineStyle(savedBase.generatorStyle as ThemeStyle);
        setError('');
        setLastOutcome({ kind: 'none' });
    };

    return (
        <ScrollView style={{ flex: 1 }} contentContainerStyle={{ paddingBottom: 32 }}>
            {state && !state.supported && <Text style={{ color: warningColor, paddingHorizontal: 16 }}>Spotify’s theme hooks could not be resolved for this build. Your colors can be saved and applied when the hooks are available.</Text>}
            {!!state?.failures.length && <Text style={{ color: warningColor, paddingHorizontal: 16 }}>Some parts of the theme could not be applied: {state.failures.join('; ')}</Text>}
            {draft && <>
                <ExtensionSettingItemRenderer
                    item={{ type: 'toggle', id: 'theme-enabled', label: 'Enable custom theme', description: 'Apply custom or automatic artwork-tinted surfaces across Spotify.', value: draft.enabled }}
                    onChange={setting => {
                        if (setting.type !== 'toggle') return;
                        updateDraft(current => ({ ...current, enabled: setting.value }));
                    }}
                />

                <ExtensionSettingItemRenderer
                    item={{ type: 'toggle', id: 'theme-auto', label: 'Auto theme (Match current song)', description: 'Automatically match the currently playing song or podcast episode live.', value: !!draft.autoTheme }}
                    onChange={setting => {
                        if (setting.type !== 'toggle') return;
                        updateDraft(current => ({
                            ...current,
                            autoTheme: setting.value,
                            enabled: setting.value ? true : current.enabled,
                        }));
                    }}
                />

                {draft.autoTheme && <>
                    <ExtensionSettingItemRenderer
                        item={{ type: 'radio', id: 'theme-auto-style', label: 'Auto theme style', value: draft.autoThemeStyle ?? 'neutral', options: AUTO_STYLES }}
                        onChange={setting => {
                            if (setting.type !== 'radio') return;
                            updateDraft(current => ({
                                ...current,
                                enabled: true,
                                autoThemeStyle: setting.value as ThemeStyle,
                            }));
                        }}
                    />
                    <ExtensionSettingItemRenderer
                        item={{ type: 'toggle', id: 'theme-auto-fade', label: 'Fade between songs', description: 'Smoothly cross-fade artwork colors whenever the track or episode changes.', value: draft.autoThemeFade ?? true }}
                        onChange={setting => {
                            if (setting.type !== 'toggle') return;
                            updateDraft(current => ({ ...current, autoThemeFade: setting.value }));
                        }}
                    />
                    {hasManualOverrides && (
                        <ActionPillCard
                            heading='Pinned slot overrides active'
                            description='Pinned Complete Control colors override Auto theme. Clear pins so Auto theme controls every slot while keeping your custom colors for manual mode.'
                            buttonLabel='Clear pinned overrides'
                            onPress={handleClearPins}
                        />
                    )}
                </>}

                <ActionPillCard
                    heading='Generate from a color'
                    description='Pick one base color and style to build a rich dark-tinted theme.'
                    buttonLabel={generatorOpen ? 'Hide generator' : 'Choose a color'}
                    onPress={() => setGeneratorOpen(open => !open)}
                />

                {generatorOpen && <>
                    <ExtensionSettingItemRenderer
                        item={{ type: 'color', id: 'theme-seed', label: 'Base color', value: seedColor, alpha: false }}
                        onChange={setting => {
                            if (setting.type === 'color') {
                                setSeedColor(setting.value);
                                setError('');
                            }
                        }}
                    />
                    <ExtensionSettingItemRenderer
                        item={{ type: 'radio', id: 'theme-generator-style', label: 'Generated theme style', value: generatorStyle, options: GENERATED_STYLES }}
                        onChange={setting => {
                            if (setting.type === 'radio') {
                                setGeneratorStyle(setting.value as ThemeStyle);
                                setError('');
                            }
                        }}
                    />
                    <ActionPillCard
                        heading='Generate theme'
                        description='Builds a high-contrast dark-tinted palette into the preview below.'
                        buttonLabel='Generate theme'
                        onPress={generate}
                    />
                    {!!derived.generatorNotice && (
                        <Text tag="plus:status" style={{ color: noticeColor, fontSize: 15, paddingHorizontal: 16, paddingBottom: 4, fontWeight: '600' }}>{derived.generatorNotice}</Text>
                    )}
                    <View accessibilityLabel='Theme preview' style={{ marginHorizontal: 16, marginVertical: 8, padding: 16, borderRadius: 16, backgroundColor: draft.colors.background }}>
                        <Text style={{ color: draft.colors.text, fontSize: 18, fontWeight: '700' }}>Theme preview</Text>
                        <Text style={{ color: draft.colors.textSubdued, fontSize: 15, marginTop: 6 }}>Crisp white text on rich tinted surfaces</Text>
                        <View style={{ backgroundColor: draft.colors.surface, padding: 12, marginTop: 12, borderRadius: 12 }}>
                            <Text style={{ color: draft.colors.text, fontSize: 15 }}>Cards, search pills and menus</Text>
                            <Text style={{ color: draft.colors.textSubdued, fontSize: 13, marginTop: 2 }}>Secondary metadata &amp; descriptions</Text>
                            <View style={{ backgroundColor: draft.colors.accent, paddingVertical: 8, paddingHorizontal: 14, marginTop: 10, borderRadius: 24, alignSelf: 'flex-start' }}>
                                <Text style={{ color: draft.colors.onAccent, fontSize: 15, fontWeight: '700' }}>Accent</Text>
                            </View>
                        </View>
                    </View>
                </>}

                <Pressable
                    tag="plus:card"
                    accessibilityLabel='Complete Control'
                    onPress={() => setColorsOpen(open => !open)}
                    style={({ pressed, focused }) => {
                        const fill = pressed ? PRESSED_BACKGROUND : settingsColors.surface;
                        const rings = focusIndicatorColors(fill, settingsColors.background, settingsColors.text);
                        return {
                            flexDirection: 'row', alignItems: 'center', marginHorizontal: 10, marginVertical: 6,
                            minHeight: 56, paddingHorizontal: 14, paddingVertical: 14, borderRadius: 20,
                            borderWidth: 2,
                            borderColor: focused ? rings.outerRing : 'transparent',
                            backgroundColor: fill,
                        };
                    }}
                >
                    <View style={{ flex: 1 }}>
                        <Text style={{ color: settingsColors.text, fontSize: 15, fontWeight: '600' }}>Complete Control</Text>
                        <Text style={{ color: settingsColors.secondary, fontSize: 13, marginTop: 4 }}>
                            {Object.keys(draft.colors).length} color slots{hasManualOverrides ? ' • Pinned overrides active' : ' • Tap to expand'}
                        </Text>
                    </View>
                    <Image source={colorsOpen ? ICONS.collapse : ICONS.expand} tintColor={settingsColors.secondary} style={{ width: 24, height: 24 }} />
                </Pressable>

                {colorsOpen && <>
                    {(lowOnAccentContrast || onAccentPinned) && (
                        <View tag="plus:card" style={{ marginHorizontal: 10, marginVertical: 6, padding: 14, borderRadius: 20, backgroundColor: settingsColors.surface }}>
                            {lowOnAccentContrast && (
                                <Text tag="plus:status" style={{ color: surfaceWarningColor, fontSize: 15, fontWeight: '600' }}>
                                    Text on accent buttons has low contrast ({onAccentRatio.toFixed(2)}:1). Recommended at least 4.5:1.
                                </Text>
                            )}
                            {onAccentPinned && (
                                <>
                                    <Text style={{ color: settingsColors.secondary, fontSize: 13, marginTop: lowOnAccentContrast ? 6 : 0, marginBottom: 10 }}>
                                        Text on accent buttons is pinned. Unpin to derive a readable label automatically from Accent buttons.
                                    </Text>
                                    <ActionPillButton
                                        label='Unpin text on accent'
                                        containerBackground={settingsColors.surface}
                                        onPress={() => updateDraft(current => unpinOnAccent(current))}
                                    />
                                </>
                            )}
                        </View>
                    )}
                    {hasManualOverrides && (
                        <ActionPillCard
                            heading='Pinned overrides'
                            description='Unpin all slots while keeping current custom colors and deriving readable text on accent.'
                            buttonLabel='Clear pinned overrides'
                            onPress={handleClearPins}
                        />
                    )}
                    {Object.entries(draft.colors).map(([role, value]) => (
                        <ExtensionSettingItemRenderer
                            key={role}
                            item={{ type: 'color', id: role, label: LABELS[role] ?? role, value, alpha: false }}
                            onChange={setting => {
                                if (setting.type !== 'color') return;
                                updateDraft(current => applyCompleteControlColorEdit(current, role, setting.value));
                            }}
                        />
                    ))}
                </>}

                {derived.generatorInputsDiverged && (
                    <View style={{ paddingHorizontal: 16, paddingTop: 12, gap: 10 }}>
                        {!!derived.footerNotice && (
                            <Text tag="plus:status" style={{ color: noticeColor, fontSize: 15, fontWeight: '600' }}>
                                {derived.footerNotice}
                            </Text>
                        )}
                        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 12 }}>
                            {!generatorOpen && (
                                <ActionPillButton
                                    label='Generate theme'
                                    containerBackground={settingsColors.background}
                                    onPress={generate}
                                />
                            )}
                            <ActionPillButton
                                label='Revert inputs'
                                containerBackground={settingsColors.background}
                                onPress={handleRevertInputs}
                            />
                        </View>
                    </View>
                )}

                <View style={{ flexDirection: 'row', flexWrap: 'wrap', padding: 16, alignItems: 'center', gap: 12 }}>
                    <ActionPillButton
                        primary
                        label='Apply theme'
                        disabled={!derived.canApply}
                        containerBackground={settingsColors.background}
                        onPress={save}
                    />
                    <ActionPillButton
                        label='Discard'
                        accessibilityLabel='Discard theme changes'
                        disabled={!derived.canDiscard}
                        containerBackground={settingsColors.background}
                        onPress={reset}
                    />
                </View>
            </>}

            {!derived.generatorInputsDiverged && !!derived.footerNotice && (
                <Text tag="plus:status" style={{ color: noticeColor, fontSize: 15, paddingHorizontal: 16, fontWeight: '600' }}>{derived.footerNotice}</Text>
            )}
            {!!error && <Text tag="plus:status" style={{ color: errorColor, fontSize: 15, padding: 16 }}>{error}</Text>}
        </ScrollView>
    );
};
