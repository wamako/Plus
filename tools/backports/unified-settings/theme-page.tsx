import { settingsColors } from './settings-palette';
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

export const ThemePage = () => {
    const [initial] = useState(() => {
        try { return { state: SpotifyPlus.Theme.get(), error: '' }; }
        catch (error) { return { state: null, error: String(error) }; }
    });
    const initialSaved = initial.state?.saved as UnifiedThemeConfiguration | undefined;
    const [state, setState] = useState<ThemeState | null>(initial.state);
    const [draft, setDraft] = useState<UnifiedThemeConfiguration | undefined>(initialSaved);
    const [error, setError] = useState(initial.error);
    const [notice, setNotice] = useState('');
    const [colorsOpen, setColorsOpen] = useState(false);
    const [generatorOpen, setGeneratorOpen] = useState(false);
    const [seedColor, setSeedColor] = useState(initialSaved?.seedColor ?? initialSaved?.colors.accent ?? '#1ED760');
    const [generatorStyle, setGeneratorStyle] = useState<ThemeStyle>(initialSaved?.generatorStyle ?? 'neutral');

    const persist = (next: UnifiedThemeConfiguration, appliedMessage = 'Applied.') => {
        setNotice('');
        try {
            const result = SpotifyPlus.Theme.set(next as BaseThemeConfiguration);
            const savedNext = result.saved as UnifiedThemeConfiguration;
            refreshSettingsWindow();
            setState(result);
            setDraft(savedNext);
            setError('');
            setNotice(!result.supported ? 'Saved. The theme will apply when its hooks are available.' : result.failures.length ? '' : appliedMessage);
        } catch (err) {
            setError(String(err));
        }
    };

    const hasManualOverrides = !!(draft?.manualOverrides || (draft?.overrideSlots && Object.keys(draft.overrideSlots).length > 0));

    const resetManualOverrides = () => {
        if (!draft) return;
        const next: UnifiedThemeConfiguration = {
            ...draft,
            manualOverrides: false,
            overrideSlots: {},
        };
        setDraft(next);
        persist(next, draft.autoTheme ? 'Manual overrides cleared. Matching current song.' : 'Manual overrides cleared.');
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
            setError('');
            setNotice('Preview updated. Tap Apply theme to save.');
        } catch (err) {
            setNotice('');
            setError(String(err));
        }
    };

    const save = () => {
        if (!draft) return;
        persist(draft);
    };

    const reset = () => {
        setDraft(state?.saved as UnifiedThemeConfiguration | undefined);
        setError('');
        setNotice('');
    };

    return (
        <ScrollView style={{ flex: 1 }} contentContainerStyle={{ paddingBottom: 32 }}>
            {state && !state.supported && <Text style={{ color: '#ffd179', paddingHorizontal: 16 }}>Spotify’s theme hooks could not be resolved for this build. Your colors can be saved and applied when the hooks are available.</Text>}
            {!!state?.failures.length && <Text style={{ color: '#ffd179', paddingHorizontal: 16 }}>Some parts of the theme could not be applied: {state.failures.join('; ')}</Text>}
            {draft && <>
                <ExtensionSettingItemRenderer
                    item={{ type: 'toggle', id: 'theme-enabled', label: 'Enable custom theme', description: 'Apply custom or automatic artwork-tinted surfaces across Spotify.', value: draft.enabled }}
                    onChange={setting => {
                        if (setting.type !== 'toggle') return;
                        const next: UnifiedThemeConfiguration = { ...draft, enabled: setting.value };
                        setDraft(next);
                        persist(next, setting.value ? 'Custom theme enabled.' : 'Custom theme disabled.');
                    }}
                />

                <ExtensionSettingItemRenderer
                    item={{ type: 'toggle', id: 'theme-auto', label: 'Auto theme (Match current song)', description: 'Automatically match the currently playing song or podcast episode live.', value: !!draft.autoTheme }}
                    onChange={setting => {
                        if (setting.type !== 'toggle') return;
                        const next: UnifiedThemeConfiguration = {
                            ...draft,
                            autoTheme: setting.value,
                            enabled: setting.value ? true : draft.enabled,
                        };
                        setDraft(next);
                        persist(next, setting.value ? 'Auto theme enabled.' : 'Auto theme disabled.');
                    }}
                />

                {draft.autoTheme && <>
                    <ExtensionSettingItemRenderer
                        item={{ type: 'radio', id: 'theme-auto-style', label: 'Auto theme style', value: draft.autoThemeStyle ?? 'neutral', options: AUTO_STYLES }}
                        onChange={setting => {
                            if (setting.type !== 'radio') return;
                            const next: UnifiedThemeConfiguration = {
                                ...draft,
                                enabled: true,
                                autoThemeStyle: setting.value as ThemeStyle,
                            };
                            setDraft(next);
                            persist(next, 'Auto theme style updated.');
                        }}
                    />
                    <ExtensionSettingItemRenderer
                        item={{ type: 'toggle', id: 'theme-auto-fade', label: 'Fade between songs', description: 'Smoothly cross-fade artwork colors whenever the track or episode changes.', value: draft.autoThemeFade ?? true }}
                        onChange={setting => {
                            if (setting.type !== 'toggle') return;
                            const next: UnifiedThemeConfiguration = { ...draft, autoThemeFade: setting.value };
                            setDraft(next);
                            persist(next, setting.value ? 'Song fade enabled.' : 'Song fade disabled.');
                        }}
                    />
                    {hasManualOverrides && (
                        <View tag="plus:card" style={{ marginHorizontal: 10, marginVertical: 6, padding: 14, borderRadius: 20, backgroundColor: settingsColors.surface }}>
                            <Text style={{ color: settingsColors.text, fontSize: 15, fontWeight: '600' }}>Manual hex overrides active</Text>
                            <Text style={{ color: settingsColors.secondary, fontSize: 13, marginTop: 4 }}>
                                Slots edited in Complete Control stay pinned while Auto theme is on. Reset them to let Auto theme control every slot.
                            </Text>
                            <Pressable
                                accessibilityLabel='Reset manual overrides'
                                onPress={resetManualOverrides}
                                style={({ pressed }) => ({
                                    marginTop: 10, paddingVertical: 10, paddingHorizontal: 16, borderRadius: 20,
                                    borderWidth: 1, borderColor: settingsColors.border,
                                    backgroundColor: pressed ? settingsColors.pressed : settingsColors.background,
                                    alignSelf: 'flex-start',
                                })}
                            >
                                <Text style={{ color: settingsColors.text, fontSize: 14, fontWeight: '700' }}>Reset manual overrides</Text>
                            </Pressable>
                        </View>
                    )}
                </>}

                <ExtensionSettingItemRenderer
                    item={{ type: 'button', id: 'theme-generator', label: 'Generate from a color', description: 'Pick one base color and style to build a rich dark-tinted theme.', buttonLabel: generatorOpen ? 'Hide generator' : 'Choose a color' }}
                    onChange={() => setGeneratorOpen(open => !open)}
                />

                {generatorOpen && <>
                    <ExtensionSettingItemRenderer
                        item={{ type: 'color', id: 'theme-seed', label: 'Base color', value: seedColor, alpha: false }}
                        onChange={setting => { if (setting.type === 'color') setSeedColor(setting.value); }}
                    />
                    <ExtensionSettingItemRenderer
                        item={{ type: 'radio', id: 'theme-generator-style', label: 'Generated theme style', value: generatorStyle, options: GENERATED_STYLES }}
                        onChange={setting => { if (setting.type === 'radio') setGeneratorStyle(setting.value as ThemeStyle); }}
                    />
                    <ExtensionSettingItemRenderer
                        item={{ type: 'button', id: 'theme-generate', label: 'Generate theme', description: 'Builds a high-contrast dark-tinted palette into the preview below.' }}
                        onChange={generate}
                    />
                    <View accessibilityLabel='Theme preview' style={{ marginHorizontal: 16, marginVertical: 8, padding: 16, borderRadius: 16, backgroundColor: draft.colors.background }}>
                        <Text style={{ color: draft.colors.text, fontSize: 18, fontWeight: '700' }}>Theme preview</Text>
                        <Text style={{ color: draft.colors.textSubdued, marginTop: 6 }}>Crisp white text on rich tinted surfaces</Text>
                        <View style={{ backgroundColor: draft.colors.surface, padding: 12, marginTop: 12, borderRadius: 12 }}>
                            <Text style={{ color: draft.colors.text }}>Cards, search pills and menus</Text>
                            <Text style={{ color: draft.colors.textSubdued, fontSize: 12, marginTop: 2 }}>Secondary metadata &amp; descriptions</Text>
                            <View style={{ backgroundColor: draft.colors.accent, paddingVertical: 8, paddingHorizontal: 14, marginTop: 10, borderRadius: 24, alignSelf: 'flex-start' }}>
                                <Text style={{ color: draft.colors.onAccent, fontWeight: '700' }}>Accent</Text>
                            </View>
                        </View>
                    </View>
                </>}

                <Pressable
                    tag="plus:card"
                    accessibilityLabel='Complete Control'
                    onPress={() => setColorsOpen(open => !open)}
                    style={({ pressed }) => ({
                        flexDirection: 'row', alignItems: 'center', marginHorizontal: 10, marginVertical: 6,
                        paddingHorizontal: 14, paddingVertical: 14, borderRadius: 20,
                        backgroundColor: pressed ? PRESSED_BACKGROUND : settingsColors.surface,
                    })}
                >
                    <View style={{ flex: 1 }}>
                        <Text style={{ color: settingsColors.text, fontSize: 16, fontWeight: '600' }}>Complete Control</Text>
                        <Text style={{ color: settingsColors.secondary, fontSize: 13, marginTop: 4 }}>
                            {Object.keys(draft.colors).length} per-slot hex overrides{hasManualOverrides ? ' • Manual overrides active' : ' • Tap to expand'}
                        </Text>
                    </View>
                    <Image source={colorsOpen ? ICONS.collapse : ICONS.expand} tintColor={settingsColors.secondary} style={{ width: 24, height: 24 }} />
                </Pressable>

                {colorsOpen && <>
                    {hasManualOverrides && (
                        <ExtensionSettingItemRenderer
                            item={{ type: 'button', id: 'theme-reset-overrides', label: 'Manual overrides', description: 'Clear all per-slot hex overrides.', buttonLabel: 'Reset manual overrides' }}
                            onChange={resetManualOverrides}
                        />
                    )}
                    {Object.entries(draft.colors).map(([role, value]) => (
                        <ExtensionSettingItemRenderer
                            key={role}
                            item={{ type: 'color', id: role, label: LABELS[role] ?? role, value, alpha: false }}
                            onChange={setting => {
                                if (setting.type !== 'color') return;
                                setDraft(previous => previous ? {
                                    ...previous,
                                    enabled: true,
                                    manualOverrides: true,
                                    overrideSlots: { ...(previous.overrideSlots ?? {}), [role]: setting.value },
                                    colors: { ...previous.colors, [role]: setting.value },
                                } : previous);
                            }}
                        />
                    ))}
                </>}

                <View style={{ flexDirection: 'row', padding: 16, alignItems: 'center' }}>
                    <Pressable onPress={save} style={{ paddingVertical: 12, paddingHorizontal: 20, backgroundColor: settingsColors.accent, borderRadius: 24, marginRight: 12 }}>
                        <Text style={{ color: '#07170e', fontWeight: '700' }}>Apply theme</Text>
                    </Pressable>
                    <Pressable onPress={reset} style={{ paddingVertical: 12, paddingHorizontal: 14 }}>
                        <Text style={{ color: settingsColors.text, fontWeight: '600' }}>Reset</Text>
                    </Pressable>
                </View>
            </>}

            {!!notice && <Text style={{ color: settingsColors.accent, paddingHorizontal: 16, fontWeight: '600' }}>{notice}</Text>}
            {!!error && <Text style={{ color: '#ff8b9e', padding: 16 }}>{error}</Text>}
        </ScrollView>
    );
};
