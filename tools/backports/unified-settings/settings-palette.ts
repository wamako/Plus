/** Shared Settings-only colors; populated from the native appearance profile when available. */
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
