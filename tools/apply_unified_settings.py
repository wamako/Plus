#!/usr/bin/env python3
"""Patch API-2's built-in settings source; generated assets remain reproducible."""
from pathlib import Path
import shutil
from apply_upstream_updates import change

HERE = Path(__file__).resolve().parent

def patch_marketplace(app: Path) -> None:
    change(app, '<View style={{ flex: 1, backgroundColor: Colors.background }}>',
           '<View tag="plus:page" style={{ flex: 1, backgroundColor: Colors.background }}>')
    change(app, '<SafeAreaView style={{ backgroundColor: Colors.surface }}>',
           '<SafeAreaView tag="plus:header" style={{ backgroundColor: Colors.surface }}>')
    change(app, '<Pressable onPress={onPress} onPressIn={pressIn}',
           '<Pressable tag="plus:card" onPress={onPress} onPressIn={pressIn}')
    change(app, "<Pressable accessibilityLabel='View updates'",
           """<Pressable tag="plus:card" accessibilityLabel='View updates'""")


def patch_settings_cards(folder: Path) -> None:
    components = folder/'settings-components.tsx'
    signature = 'export const ExtensionSettingItemRenderer = ({ item, onChange }: ExtensionSettingItemRendererProps) => {'
    change(components, signature, signature + """
    const control = <SettingControl item={item} onChange={onChange} />;
    if (item.type === 'divider' || item.type === 'header' || item.type === 'radio') return control;
    return <View tag="plus:card" style={{ marginHorizontal: 10, marginVertical: 3, borderRadius: 20,
        backgroundColor: settingsColors.surface }}>{control}</View>;
};

const SettingControl = ({ item, onChange }: ExtensionSettingItemRendererProps) => {""")
    option = "const OptionRow = ({ option, selected, disabled, multiple, onPress }: OptionRowProps) => (\n    <Pressable"
    change(components, option, option + ' tag="plus:card"')
    change(components, "selected ? '#29352d' : '#252525'", "selected ? settingsColors.pressed : settingsColors.surface")
    app = folder/'app.tsx'
    for anchor in ('<View key={extension.id} style={{ padding: 12, marginBottom: 12',
                   '<View style={{ backgroundColor: settingsColors.surface, borderRadius: 8, padding: 10',
                   '<View style={{ backgroundColor: settingsColors.surface, borderRadius: 12, padding: 16',
                   '<Pressable onPress={() => onValueChange(!value)}',
                   '<Pressable onPress={onPress} style={{ minHeight: 56'):
        change(app, anchor, anchor.replace(' ', ' tag="plus:card" ', 1))
    theme_page = folder/'theme-page.tsx'
    if "<Pressable accessibilityLabel='Custom colors'" in theme_page.read_text(encoding='utf-8'):
        change(theme_page, "<Pressable accessibilityLabel='Custom colors'",
               """<Pressable tag="plus:card" accessibilityLabel='Custom colors'""")
    change(folder/'backup-page.tsx', '<View style={{ padding: 14, borderRadius: 12, backgroundColor: settingsColors.surface',
           '<View tag="plus:card" style={{ padding: 14, borderRadius: 12, backgroundColor: settingsColors.surface')

def patch_app(app: Path) -> None:
    change(app, "import { Image, Pressable, SafeAreaView, ScrollView, Text, View }", "import { Image, Pressable, SafeAreaView, ScrollView, Text, TextInput, View }")
    change(app, "import { BackupPage } from './backup-page';", "import { BackupPage } from './backup-page';\nimport { AppearancePage, LayoutPage, NativeSettingsPage, settingsColors, useSettingsWindow } from './unified-settings';")
    change(app, "type Page = 'home' | 'extensions' | 'developer' | 'about' | 'ui-order' | 'theme' | 'backup';", "type Page = 'home' | 'extensions' | 'developer' | 'about' | 'ui-order' | 'theme' | 'backup' | 'glass' | 'layout' | 'general' | 'lyrics' | 'experimental' | 'native-theme';")
    change(app, "    const [page, setPage] = useState<Page>('home');", """    const [page, setPage] = useState<Page>('home');
    const [query, setQuery] = useState('');
    const [searching, setSearching] = useState(false);
    const window = useSettingsWindow();
    const wide = window.width >= 760 && window.fontScale < 1.3;""")
    change(app, "        if (page === 'theme') return 'Theme';", """        if (page === 'theme') return 'Theme';
        if (page === 'glass') return 'Appearance & Glass';
        if (page === 'layout') return 'Layout';
        if (page === 'general') return 'General';
        if (page === 'lyrics') return 'Beautiful Lyrics';
        if (page === 'experimental') return 'Experimental';
        if (page === 'native-theme') return 'Native theme settings';""")
    change(app, "            setPage('home');\n        }\n    };", "            setPage('home');\n            setQuery('');\n            setSearching(false);\n        }\n    };")
    old_menu = """                {page === 'home' && (
                    <ScrollView style={{ flex: 1 }} contentContainerStyle={{ paddingTop: 12, paddingBottom: 32 }}>
                        <SettingsCategory icon={ICONS.theme} title='Theme' subtitle='Colors • Surfaces • Artwork gradients' onPress={() => setPage('theme')} />
                        <SettingsCategory icon={ICONS.extensions} title='Extensions' subtitle='Extension settings' onPress={() => setPage('extensions')} />
                        <SettingsCategory icon={ICONS.order} title='UI extension order' subtitle='Visual hierarchy of extensions with UI changes' onPress={() => setPage('ui-order')} />
                        <SettingsCategory icon={ICONS.developer} title='Developer' subtitle='Developer mode • Local extensions' onPress={() => setPage('developer')} />
                        <SettingsCategory icon={ICONS.extensions} title='Backup & Restore' subtitle='Export settings, ratings, bookmarks & theme' onPress={() => setPage('backup')} />
                        <SettingsCategory icon={ICONS.about} title='About' subtitle='Version • GitHub' onPress={() => setPage('about')} />
                    </ScrollView>
                )}"""
    new_menu = """                {searching && <TextInput accessibilityLabel='Search settings' placeholder='Search settings' value={query}
                    onChangeText={setQuery} style={{ margin:12, padding:12, minHeight:48, borderRadius:12,
                        color:settingsColors.text, backgroundColor:settingsColors.surface }} />}
                <View style={{ flex:1, flexDirection: wide ? 'row' : 'column' }}>
                {(page === 'home' || wide) && <ScrollView style={{ flex: wide ? 0 : 1, width: wide ? 302 : '100%' }}
                    contentContainerStyle={{ padding:12, paddingBottom:24 }}>
                    <Text style={{color:settingsColors.text,fontSize:24,fontWeight:'700',marginBottom:10}}>Spotify Plus</Text>
                    {SETTINGS_GROUPS.map(group => {
                        const rows = group.items.filter(item => (item.title+' '+item.subtitle).toLowerCase().includes(query.toLowerCase()));
                        if (!rows.length) return null;
                        return <View key={group.title} style={{marginBottom:16}}>
                            <Text style={{color:settingsColors.secondary,fontSize:13,fontWeight:'600',marginBottom:6}}>{group.title}</Text>
                            <View style={{backgroundColor:settingsColors.surface,borderRadius:16,borderWidth:1,borderColor:settingsColors.border}}>
                                {rows.map(item => <SettingsCategory key={item.page} icon={item.icon} title={item.title}
                                    subtitle={item.subtitle} active={page===item.page} onPress={()=>{setPage(item.page);setQuery('');setSearching(false)}} />)}
                            </View>
                        </View>;
                    })}
                </ScrollView>}
                {(page !== 'home' || wide) && <View style={{flex:1, minWidth:0}}>
                {page === 'home' && <Text style={{color:settingsColors.secondary,padding:24}}>Choose a settings category.</Text>}
                {page === 'glass' && <AppearancePage window={window} />}
                {page === 'layout' && <LayoutPage window={window} />}
                {page === 'general' && <NativeSettingsPage page='general' />}
                {page === 'lyrics' && <NativeSettingsPage page='lyrics' />}
                {page === 'experimental' && <NativeSettingsPage page='experimental' />}
                {page === 'native-theme' && <NativeSettingsPage page='theme' />}"""
    change(app, old_menu, new_menu)
    change(app, "                {page === 'ui-order' && <UIOrderPage />}\n            </SafeAreaView>", "                {page === 'ui-order' && <UIOrderPage />}\n                </View>}\n                </View>\n            </SafeAreaView>")
    change(app, "{page === 'theme' && <ThemePage />}", "{page === 'theme' && <ThemePage />}")
    change(app, "<Header title={title} showBack={page !== 'home'} onBack={goBack} />",
           "<Header title={wide?'Settings':title} showBack={page !== 'home'} onBack={goBack} onSearch={()=>{if(!wide)setPage('home');setSearching(value=>!value);setQuery('')}} />")
    change(app, "    onBack: () => void;\n}", "    onBack: () => void;\n    onSearch: () => void;\n}")
    change(app, "const Header = ({ title, showBack, onBack }: HeaderProps)", "const Header = ({ title, showBack, onBack, onSearch }: HeaderProps)")
    change(app, "<Pressable style={{ width: 36, height: 44, alignItems: 'center', justifyContent: 'center' }}>\n                    <Text style={{ color: '#ffffff', fontSize: 28, lineHeight: 32 }}>⌕</Text>",
           "<Pressable accessibilityLabel='Search settings' onPress={onSearch} style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}>\n                    <Text style={{ color: '#ffffff', fontSize: 28, lineHeight: 32 }}>⌕</Text>")
    change(app, "    onPress: () => void;\n}\n\nconst SettingsCategory", "    onPress: () => void;\n    active?: boolean;\n}\n\nconst SettingsCategory")
    change(app, "({ icon, title, subtitle, onPress }: SettingsCategoryProps)", "({ icon, title, subtitle, onPress, active }: SettingsCategoryProps)")
    change(app, "marginHorizontal: 6, marginVertical: 2, paddingHorizontal: 10, paddingVertical: 10, borderRadius: 10, backgroundColor: pressed ? PRESSED_BACKGROUND : 'transparent'",
           "minHeight: 56, marginHorizontal: 4, marginVertical: 2, paddingHorizontal: 10, paddingVertical: 10, borderRadius: 12, backgroundColor: active || pressed ? settingsColors.pressed : 'transparent'")
    change(app, "const readDeveloperMode =", """const SETTINGS_GROUPS: Array<{title:string;items:Array<{page:Page;title:string;subtitle:string;icon:ImageSource}>}> = [
    {title:'Appearance',items:[
        {page:'theme',title:'Theme',subtitle:'Colors • Surfaces • Artwork gradients',icon:ICONS.theme},
        {page:'glass',title:'Appearance & Glass',subtitle:'Presets • Overrides • Accessibility',icon:ICONS.theme},
        {page:'layout',title:'Layout',subtitle:'Spacing • Content width',icon:ICONS.order},
    ]},
    {title:'Plus features',items:[
        {page:'general',title:'General',subtitle:'Updates • Last.fm • Sleep timers',icon:ICONS.extensions},
        {page:'lyrics',title:'Beautiful Lyrics',subtitle:'Visuals • Providers • Accessibility',icon:ICONS.info ?? ICONS.about},
        {page:'experimental',title:'Experimental',subtitle:'Artwork • Backgrounds',icon:ICONS.developer},
    ]},
    {title:'Extensions',items:[
        {page:'extensions',title:'Extensions',subtitle:'Extension settings',icon:ICONS.extensions},
        {page:'ui-order',title:'UI extension order',subtitle:'Visual hierarchy of extensions',icon:ICONS.order},
        {page:'developer',title:'Developer',subtitle:'Developer mode • Local extensions',icon:ICONS.developer},
    ]},
    {title:'Data & information',items:[
        {page:'backup',title:'Backup & Restore',subtitle:'Settings • Ratings • Bookmarks • Theme • Layout',icon:ICONS.extensions},
        {page:'about',title:'About',subtitle:'Version • GitHub',icon:ICONS.about},
    ]},
];

const readDeveloperMode =""".replace("ICONS.info ?? ICONS.about","ICONS.about"))


def patch_api2_theme_hooks(source: Path) -> None:
    """Unify API-2 ArtworkTheme and ThemeHook with ArtworkColorExtractor, ThemePaletteGenerator, GlassThemeTint, ArtworkUrlResolver, and UnifiedThemeStore."""
    artwork_path = source / 'app/src/main/java/com/lenerd/spotifyplus/module/hooks/ArtworkTheme.java'
    if artwork_path.is_file():
        artwork_text = artwork_path.read_text(encoding='utf-8')
        if 'ArtworkColorExtractor.extract(' not in artwork_text:
            old_dom = """    static int dominantColor(int[] pixels) {
        long red = 0, green = 0, blue = 0;
        int counted = 0;
        int[] opaque = new int[pixels.length];
        for (int pixel : pixels) {
            if ((pixel >>> 24) < 128) continue;
            opaque[counted++] = pixel | 0xff000000;
            red += (pixel >>> 16) & 255;
            green += (pixel >>> 8) & 255;
            blue += pixel & 255;
        }
        if (counted == 0) return 0xff808080;
        int average = rgb(red / (double) counted, green / (double) counted, blue / (double) counted);
        Map<Integer, Integer> clusters = QuantizerCelebi.quantize(Arrays.copyOf(opaque, counted), 128);
        List<Integer> ranked = Score.score(clusters, 1, average, true);
        return ranked.isEmpty() ? average : ranked.get(0);
    }"""
            new_dom = """    static int dominantColor(int[] pixels) {
        return com.lenerd46.spotifyplus.theme.ArtworkColorExtractor.extract(pixels);
    }"""
            change(artwork_path, old_dom, new_dom)
        artwork_text = artwork_path.read_text(encoding='utf-8')
        if 'ThemePaletteGenerator.generate(' not in artwork_text:
            old_gen = """    static Map<String, Integer> generate(int seed, Style style) {
        float[] hsl = hsl(seed);
        if (style == Style.LIGHT) return light(hsl[0], hsl[1]);
        float lightness = style == Style.NEUTRAL ? hsl[2] : Math.max(0.05f, Math.min(hsl[2] * 0.6f, 0.25f));
        Map<String, Integer> colors = around(hsl[0], hsl[1], lightness);
        if (style == Style.NEUTRAL) colors.put("background", 0xff000000 | seed);
        return colors;
    }"""
            new_gen = """    static Map<String, Integer> generate(int seed, Style style) {
        com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style mapped =
                com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.parse(style == null ? "neutral" : style.id());
        return com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.generate(seed, mapped);
    }"""
            change(artwork_path, old_gen, new_gen)

    theme_path = source / 'app/src/main/java/com/lenerd/spotifyplus/module/hooks/ThemeHook.java'
    if not theme_path.is_file():
        return
    theme_text = theme_path.read_text(encoding='utf-8')
    if 'UNIFIED_THEME_SYNC_V4' not in theme_text and 'UNIFIED_THEME_SYNC_V1' in theme_text:
        change(
            theme_path,
            '        String key = url != null ? url : ("color:" + fallbackColor);',
            '        // UNIFIED_THEME_SYNC_V4\n        String key = (url != null ? url : ("color:" + fallbackColor)) + "|" + autoThemeStyle.id();',
        )
        theme_text = theme_path.read_text(encoding='utf-8')
    if 'UNIFIED_THEME_SYNC_V3' not in theme_text:
        change(
            theme_path,
            '            for (View root : roots) root.invalidate();',
            '            // UNIFIED_THEME_SYNC_V3\n            for (View root : roots) {\n                root.requestLayout();\n                root.invalidate();\n            }',
        )
        change(
            theme_path,
            '    public static void onPlayerState(Object state) {\n        ThemeHook instance = installed;\n        if (instance != null) instance.updateArtwork(state);\n    }',
            '    public static void onPlayerState(Object state) {\n        ThemeHook instance = installed;\n        if (instance != null) instance.updateArtwork(state);\n    }\n\n    public static void forceRefresh() {\n        ThemeHook instance = installed;\n        if (instance == null || !instance.supported) return;\n        Runnable task = () -> {\n            try { instance.applyPalette(instance.active, true); }\n            catch (ReflectiveOperationException | RuntimeException error) { instance.logError(error); }\n        };\n        if (Looper.myLooper() == Looper.getMainLooper()) task.run();\n        else new Handler(Looper.getMainLooper()).post(task);\n    }',
        )
        theme_text = theme_path.read_text(encoding='utf-8')
    if 'UNIFIED_THEME_SYNC_V2' in theme_text:
        return

    # Upgrade translucent floating mini-player / bottom-nav pill tinting (applies cleanly on both pristine and V1-patched ThemeHook).
    old_bg_source = """    private PackedSource backgroundSource(long value) {
        if (value == 16L || !isSrgbOrUnspecified(value)) return new PackedSource(value, null);
        int color = (int) (value >>> 32);
        if ((color >>> 24) != 255) return new PackedSource(value, null);
        String role = switch (color & 0xffffff) {
            case 0x121212 -> "background";
            case 0x181818 -> "backgroundHighlight";
            case 0x1f1f1f, 0x242424, 0x282828 -> "surface";
            case 0x2a2a2a, 0x333333 -> "surfaceHighlight";
            case 0x535353 -> "surfacePress";
            default -> null;
        };"""
    new_bg_source = """    // UNIFIED_THEME_SYNC_V2
    private PackedSource backgroundSource(long value) {
        if (value == 16L || !isSrgbOrUnspecified(value)) return new PackedSource(value, null);
        int color = (int) (value >>> 32);
        int alpha = color >>> 24;
        if (alpha != 255) {
            return com.lenerd46.spotifyplus.theme.GlassThemeTint.isNativeTranslucentPill(color)
                    ? new PackedSource(value, "glassPill")
                    : new PackedSource(value, null);
        }
        String role = switch (color & 0xffffff) {
            case 0x121212 -> "background";
            case 0x141414, 0x161616, 0x181818, 0x1a1a1a -> "backgroundHighlight";
            case 0x1e1e1e, 0x1f1f1f, 0x212121, 0x222222, 0x242424, 0x262626, 0x282828, 0x292929 -> "surface";
            case 0x2a2a2a, 0x2c2c2c, 0x2e2e2e, 0x303030, 0x333333 -> "surfaceHighlight";
            case 0x535353 -> "surfacePress";
            default -> null;
        };"""
    change(theme_path, old_bg_source, new_bg_source)

    old_packed_color = '    private long packedColor(PackedSource source) { return active.enabled && source.role != null ? replaceSrgb(source.original, active.color(source.role)) : source.original; }'
    new_packed_color = '''    private long packedColor(PackedSource source) {
        if (!active.enabled || source.role == null) return source.original;
        if ("glassPill".equals(source.role)) {
            boolean opaque = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig().reducedTransparency();
            int tinted = com.lenerd46.spotifyplus.theme.GlassThemeTint.tintNativeTranslucentPill((int) (source.original >>> 32), active.color("surface"), opaque);
            return pack(tinted);
        }
        return replaceSrgb(source.original, active.color(source.role));
    }'''
    change(theme_path, old_packed_color, new_packed_color)

    old_neutral_surface = """        int neutralSurface(int original) {
            if (!enabled) return original;
            if (original >>> 24 != 255) return original;
            for (String role : new String[] { "background", "backgroundHighlight", "backgroundPress", "surface", "surfaceHighlight", "surfacePress", "frame", "accent", "accentHighlight", "accentPress" }) if (original == color(role)) return original;
            return switch (original & 0xffffff) {
                case 0x121212 -> color("background");
                case 0x181818 -> color("backgroundHighlight");
                case 0x1f1f1f, 0x242424, 0x282828 -> color("surface");
                case 0x2a2a2a, 0x333333 -> color("surfaceHighlight");
                case 0x535353 -> color("surfacePress");
                default -> original;
            };
        }"""
    new_neutral_surface = """        int neutralSurface(int original) {
            if (!enabled) return original;
            if (original >>> 24 != 255) {
                boolean opaque = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig().reducedTransparency();
                return com.lenerd46.spotifyplus.theme.GlassThemeTint.tintNativeTranslucentPill(original, color("surface"), opaque);
            }
            for (String role : new String[] { "background", "backgroundHighlight", "backgroundPress", "surface", "surfaceHighlight", "surfacePress", "frame", "accent", "accentHighlight", "accentPress" }) if (original == color(role)) return original;
            return switch (original & 0xffffff) {
                case 0x121212 -> color("background");
                case 0x141414, 0x161616, 0x181818, 0x1a1a1a -> color("backgroundHighlight");
                case 0x1e1e1e, 0x1f1f1f, 0x212121, 0x222222, 0x242424, 0x262626, 0x282828, 0x292929 -> color("surface");
                case 0x2a2a2a, 0x2c2c2c, 0x2e2e2e, 0x303030, 0x333333 -> color("surfaceHighlight");
                case 0x535353 -> color("surfacePress");
                default -> original;
            };
        }"""
    change(theme_path, old_neutral_surface, new_neutral_surface)

    if 'UNIFIED_THEME_SYNC_V1' in theme_text:
        return

    # 1. Replace light lavender DEFAULT_COLORS with rich dark default colors.
    old_defaults = """    private static final Map<String, Integer> DEFAULT_COLORS = Map.ofEntries(
        Map.entry("background", 0xfff3ebff), Map.entry("backgroundHighlight", 0xffe9dcfa), Map.entry("backgroundPress", 0xffe0cef5),
        Map.entry("surface", 0xffebe0fa), Map.entry("surfaceHighlight", 0xffe1d1f5), Map.entry("surfacePress", 0xffd7c3ee), Map.entry("frame", 0xffe5d6f5),
        Map.entry("text", 0xff271a38), Map.entry("textSubdued", 0xff655373), Map.entry("essential", 0xff39264e), Map.entry("essentialSubdued", 0xff806d90),
        Map.entry("accent", 0xffc7a1ef), Map.entry("accentHighlight", 0xffd6baf6), Map.entry("accentPress", 0xffb78adc), Map.entry("accentText", 0xff6735a0), Map.entry("onAccent", 0xff2b183d),
        Map.entry("decorative", 0xffb99fce), Map.entry("negative", 0xffa3213a), Map.entry("warning", 0xff855500), Map.entry("positive", 0xff20683a), Map.entry("announcement", 0xff275da8), Map.entry("onArtwork", 0xffffffff)
    );"""
    new_defaults = """    // UNIFIED_THEME_SYNC_V1
    private static final Map<String, Integer> DEFAULT_COLORS = com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.defaultDarkColors();"""
    change(theme_path, old_defaults, new_defaults)

    # 2. Add unified override/seed/cancellation state fields and default style NEUTRAL.
    old_fields = """    private volatile boolean autoTheme;
    private volatile boolean autoThemeFade = true;
    private volatile ArtworkTheme.Style autoThemeStyle = ArtworkTheme.Style.LIGHT;
    private volatile Integer autoSeed;
    private volatile String artworkUrl;
    private volatile int fadeToken;
    private static final long FADE_MILLIS = 1000;
    private AtomicFile autoSeedFile;
    private final java.util.concurrent.ExecutorService artworkLoader = java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, "SpotifyPlusAutoTheme"));"""
    new_fields = """    private volatile boolean autoTheme;
    private volatile boolean autoThemeFade = true;
    private volatile ArtworkTheme.Style autoThemeStyle = ArtworkTheme.Style.NEUTRAL;
    private volatile boolean manualOverrides;
    private volatile Map<String, Integer> overrideSlots = Collections.emptyMap();
    private volatile int seedColor = com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.DEFAULT_SEED;
    private volatile ArtworkTheme.Style generatorStyle = ArtworkTheme.Style.NEUTRAL;
    private volatile Integer autoSeed;
    private volatile String artworkUrl;
    private volatile int fadeToken;
    private static final long FADE_MILLIS = 1000;
    private AtomicFile autoSeedFile;
    private final java.util.concurrent.atomic.AtomicInteger artworkRequestGen = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection> activeArtworkConnection = new java.util.concurrent.atomic.AtomicReference<>();
    private final android.util.LruCache<String, Integer> artworkColorCache = new android.util.LruCache<>(64);
    private final java.util.concurrent.ExecutorService artworkLoader = java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, "SpotifyPlusAutoTheme"));"""
    change(theme_path, old_fields, new_fields)

    # 3. Migrate and load from UnifiedThemeStore in init(), and inform legacy ThemeHook of ownership.
    old_init = """        try {
            JSONObject configuration = new JSONObject(new String(configurationFile.readFully(), StandardCharsets.UTF_8));
            active = saved = readPalette(configuration, active);
            autoTheme = configuration.optBoolean("autoTheme", false);
            autoThemeFade = configuration.optBoolean("autoThemeFade", true);
            autoThemeStyle = ArtworkTheme.Style.parse(configuration.optString("autoThemeStyle", "light"));
        } catch (FileNotFoundException ignored) {
        } catch (Exception error) {
            failures.add("Configuration could not be read; theme disabled: " + error.getMessage());
            active = saved = new Palette(false, DEFAULT_COLORS, 0.18);
        }
        // Start from the last song's colors so the app opens themed before the current artwork has loaded.
        try {
            autoSeed = parseColor(new JSONObject(new String(autoSeedFile.readFully(), StandardCharsets.UTF_8)).getString("seed"));
        } catch (FileNotFoundException ignored) {
        } catch (Exception error) {
            log("Auto theme seed could not be read: " + error.getMessage());
        }
        active = target();
        super.init(loader, bridge);"""
    new_init = """        try {
            android.content.Context ctx = currentActivity != null ? currentActivity : com.lenerd46.spotifyplus.References.currentActivity;
            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State unified = ctx != null
                    ? com.lenerd46.spotifyplus.theme.UnifiedThemeStore.loadAndMigrate(ctx)
                    : com.lenerd46.spotifyplus.theme.UnifiedThemeStore.migrate(null, com.lenerd46.spotifyplus.theme.UnifiedThemeStore.readJsonFile(configurationFile.getBaseFile()));
            active = saved = new Palette(unified.enabled, unified.colors, unified.artworkBlend);
            autoTheme = unified.autoTheme;
            autoThemeFade = unified.autoThemeFade;
            autoThemeStyle = ArtworkTheme.Style.parse(unified.autoThemeStyle.id());
            manualOverrides = unified.manualOverrides;
            overrideSlots = unified.overrideSlots;
            seedColor = unified.seedColor;
            generatorStyle = ArtworkTheme.Style.parse(unified.generatorStyle.id());
        } catch (Exception error) {
            failures.add("Configuration could not be read; theme disabled: " + error.getMessage());
            active = saved = new Palette(false, DEFAULT_COLORS, 0.18);
        }
        // Start from the last song's colors so the app opens themed before the current artwork has loaded.
        try {
            autoSeed = parseColor(new JSONObject(new String(autoSeedFile.readFully(), StandardCharsets.UTF_8)).getString("seed"));
        } catch (FileNotFoundException ignored) {
        } catch (Exception error) {
            log("Auto theme seed could not be read: " + error.getMessage());
        }
        active = target();
        super.init(loader, bridge);
        com.lenerd46.spotifyplus.hooks.ThemeHook.setApi2ThemeOwnerActive(supported);
        syncNativeThemeHook(active);"""
    change(theme_path, old_init, new_init)

    # 4. Accept extended unified keys in readPalette.
    old_read_keys = 'if (!List.of("enabled", "colors", "artworkBlend", "autoTheme", "autoThemeFade", "autoThemeStyle").contains(key)) throw new IllegalArgumentException("Unknown theme option: " + key);'
    new_read_keys = 'if (!List.of("enabled", "colors", "artworkBlend", "autoTheme", "autoThemeFade", "autoThemeStyle", "manualOverrides", "overrideSlots", "seedColor", "generatorStyle").contains(key)) throw new IllegalArgumentException("Unknown theme option: " + key);'
    change(theme_path, old_read_keys, new_read_keys)

    # 5. Sync live palette updates to legacy/native ThemeHook + ThemeResourcesHook + NativeSettingsMenu.
    old_apply_log = 'if (report) log("Theme applied live: " + snapshot.size() + " cached objects, " + invalidated + " Compose scopes, " + roots.size() + " windows");'
    new_apply_log = '''if (report) {
                syncNativeThemeHook(next);
                log("Theme applied live: " + snapshot.size() + " cached objects, " + invalidated + " Compose scopes, " + roots.size() + " windows");
            }'''
    change(theme_path, old_apply_log, new_apply_log)

    # 6. Respect manual override slots in target(), improve artwork resolution, rapid-skip cancellation, caching, and bidirectional store sync.
    old_target_to_end = """    /** The palette that should be showing: the saved theme, with its colors replaced by the artwork theme when auto theme is on. */
    private Palette target() {
        Palette base = saved;
        Integer seed = autoSeed;
        if (!autoTheme || seed == null) return base;
        return new Palette(base.enabled, ArtworkTheme.generate(seed, autoThemeStyle), base.artworkBlend);
    }"""
    new_target = """    private void syncNativeThemeHook(Palette palette) {
        try {
            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style style =
                    com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.parse(autoThemeStyle.id());
            com.lenerd46.spotifyplus.hooks.ThemeHook.syncLivePalette(palette.enabled, palette.colors, style);
        } catch (Throwable ignored) {}
    }

    private com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State toUnifiedState(Palette palette) {
        return new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                palette.enabled,
                autoTheme,
                com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.parse(autoThemeStyle.id()),
                autoThemeFade,
                seedColor,
                com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.parse(generatorStyle.id()),
                manualOverrides,
                palette.artworkBlend,
                palette.colors,
                overrideSlots
        );
    }

    /** The palette that should be showing: the saved theme, with its colors replaced by the artwork theme when auto theme is on. */
    private Palette target() {
        Palette base = saved;
        Integer seed = autoSeed;
        if (!autoTheme || seed == null) {
            if (manualOverrides && !overrideSlots.isEmpty()) {
                Map<String, Integer> merged = new LinkedHashMap<>(base.colors);
                merged.putAll(overrideSlots);
                return new Palette(base.enabled, merged, base.artworkBlend);
            }
            return base;
        }
        Map<String, Integer> generated = new LinkedHashMap<>(ArtworkTheme.generate(seed, autoThemeStyle));
        if (manualOverrides && !overrideSlots.isEmpty()) {
            generated.putAll(overrideSlots);
        }
        return new Palette(base.enabled, generated, base.artworkBlend);
    }"""
    change(theme_path, old_target_to_end, new_target)

    old_update_artwork = """    private void updateArtwork(Object state) {
        if (!supported || !autoTheme || state == null) return;
        String[] artwork;
        try { artwork = artwork(state); }
        catch (ReflectiveOperationException | RuntimeException error) { logError(error); return; }
        if (artwork == null || artwork[0].equals(artworkUrl)) return;
        String url = artwork[0], fallback = artwork[1];
        artworkUrl = url;
        artworkLoader.execute(() -> {
            Integer color = null;
            try { color = ArtworkTheme.dominantColor(artworkPixels(url)); }
            catch (IOException | RuntimeException error) { log("Auto theme could not load artwork " + url + ": " + error.getMessage()); }
            if (color == null && fallback != null) {
                try { color = parseColor(fallback.startsWith("#") ? fallback : "#" + fallback); }
                catch (IllegalArgumentException ignored) {}
            }
            if (color == null || !url.equals(artworkUrl) || !autoTheme) return;
            int seed = color;
            saveSeed(seed);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (!url.equals(artworkUrl) || !autoTheme) return;
                autoSeed = seed;
                try {
                    Palette next = target();
                    if (active.sameAs(next)) return;
                    if (autoThemeFade) fadeTo(next);
                    else {
                        fadeToken++;
                        applyPalette(next);
                    }
                } catch (ReflectiveOperationException | RuntimeException error) {
                    logError(error);
                }
            });
        });
    }

    /** Returns the current track's artwork URL and Spotify's own extracted color, or null when nothing with artwork is playing. */
    private static String[] artwork(Object state) throws ReflectiveOperationException {
        Object track = Optionals.get(invoke(state, "track"));
        if (track == null || !(invoke(track, "metadata") instanceof Map<?, ?> metadata)) return null;
        for (String key : new String[] { "image_url", "image_large_url", "image_xlarge_url", "image_small_url" }) {
            if (!(metadata.get(key) instanceof String image) || image.isEmpty()) continue;
            String url = image.startsWith("spotify:image:") ? "https://i.scdn.co/image/" + image.substring("spotify:image:".length()) : image;
            if (!url.startsWith("https://") && !url.startsWith("http://")) continue;
            return new String[] { url, metadata.get("extracted_color") instanceof String color && !color.isEmpty() ? color : null };
        }
        return null;
    }"""
    new_update_artwork = """    private void abortInFlightArtwork() {
        java.net.HttpURLConnection conn = activeArtworkConnection.getAndSet(null);
        if (conn != null) {
            try { conn.disconnect(); } catch (Throwable ignored) {}
        }
    }

    private void applyExtractedSeed(int generation, String expectedKey, int seed) {
        saveSeed(seed);
        new Handler(Looper.getMainLooper()).post(() -> {
            if (generation != artworkRequestGen.get() || !expectedKey.equals(artworkUrl) || !autoTheme || !saved.enabled) return;
            autoSeed = seed;
            try {
                Palette next = target();
                if (active.sameAs(next)) return;
                if (autoThemeFade) fadeTo(next);
                else {
                    fadeToken++;
                    applyPalette(next);
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                logError(error);
            }
        });
    }

    private void updateArtwork(Object state) {
        if (!supported || !autoTheme || !saved.enabled || state == null) return;
        com.lenerd46.spotifyplus.theme.ArtworkUrlResolver.ResolvedArtwork resolved;
        try { resolved = resolveArtwork(state); }
        catch (ReflectiveOperationException | RuntimeException error) { logError(error); return; }
        if (resolved == null) return;
        String url = resolved.url();
        Integer fallbackColor = resolved.fallbackColor();
        // UNIFIED_THEME_SYNC_V4
        String key = (url != null ? url : ("color:" + fallbackColor)) + "|" + autoThemeStyle.id();
        if (key.equals(artworkUrl)) return;
        artworkUrl = key;
        int generation = artworkRequestGen.incrementAndGet();
        abortInFlightArtwork();

        if (url == null) {
            if (fallbackColor != null) applyExtractedSeed(generation, key, fallbackColor);
            return;
        }
        Integer cached = artworkColorCache.get(url);
        if (cached != null) {
            applyExtractedSeed(generation, key, cached);
            return;
        }
        artworkLoader.execute(() -> {
            if (generation != artworkRequestGen.get()) return;
            Integer color = null;
            try {
                int[] pixels = artworkPixels(url, generation);
                if (pixels != null && generation == artworkRequestGen.get()) {
                    color = ArtworkTheme.dominantColor(pixels);
                }
            } catch (IOException | RuntimeException error) {
                if (generation == artworkRequestGen.get()) log("Auto theme could not load artwork " + url + ": " + error.getMessage());
            }
            if (generation != artworkRequestGen.get()) return;
            if (color == null) color = fallbackColor;
            if (color == null) {
                if (key.equals(artworkUrl)) artworkUrl = null;
                return;
            }
            artworkColorCache.put(url, color);
            applyExtractedSeed(generation, key, color);
        });
    }

    /** Resolves current track or podcast episode artwork URL and fallback extracted color. */
    private static com.lenerd46.spotifyplus.theme.ArtworkUrlResolver.ResolvedArtwork resolveArtwork(Object state) throws ReflectiveOperationException {
        Object track = Optionals.get(invoke(state, "track"));
        if (track == null || !(invoke(track, "metadata") instanceof Map<?, ?> metadata)) return null;
        return com.lenerd46.spotifyplus.theme.ArtworkUrlResolver.resolve(metadata);
    }"""
    change(theme_path, old_update_artwork, new_update_artwork)

    old_pixels = """    private static int[] artworkPixels(String url) throws IOException {
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(10_000);
        byte[] bytes;
        try (java.io.InputStream input = connection.getInputStream(); java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[16 * 1024];
            for (int read; (read = input.read(buffer)) != -1;) output.write(buffer, 0, read);
            bytes = output.toByteArray();
        } finally {
            connection.disconnect();
        }"""
    new_pixels = """    private int[] artworkPixels(String url, int generation) throws IOException {
        if (generation != artworkRequestGen.get()) return null;
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        activeArtworkConnection.set(connection);
        connection.setConnectTimeout(6_000);
        connection.setReadTimeout(8_000);
        connection.setInstanceFollowRedirects(true);
        byte[] bytes;
        try (java.io.InputStream input = connection.getInputStream(); java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[16 * 1024];
            for (int read; (read = input.read(buffer)) != -1;) {
                if (generation != artworkRequestGen.get()) return null;
                output.write(buffer, 0, read);
            }
            bytes = output.toByteArray();
        } finally {
            activeArtworkConnection.compareAndSet(connection, null);
            connection.disconnect();
        }"""
    change(theme_path, old_pixels, new_pixels)

    old_with_auto = """    private JSONObject withAuto(JSONObject configuration) throws Exception {
        return configuration.put("autoTheme", autoTheme).put("autoThemeFade", autoThemeFade).put("autoThemeStyle", autoThemeStyle.id());
    }

    public static synchronized JSONObject configuration(String command, JSONObject input) throws Exception {
        ThemeHook instance = installed;
        if (instance == null) throw new IllegalStateException("Theme hook has not initialized");
        if (command.equals("set") || command.equals("reset")) {
            boolean reset = command.equals("reset");
            Palette next = reset ? new Palette(false, DEFAULT_COLORS, 0.18) : readPalette(input, instance.saved);
            boolean nextAuto = !reset && (input.has("autoTheme") ? input.getBoolean("autoTheme") : instance.autoTheme);
            boolean nextFade = reset || (input.has("autoThemeFade") ? input.getBoolean("autoThemeFade") : instance.autoThemeFade);
            ArtworkTheme.Style nextStyle = reset ? ArtworkTheme.Style.LIGHT : input.has("autoThemeStyle") ? ArtworkTheme.Style.parse(input.getString("autoThemeStyle")) : instance.autoThemeStyle;
            File parent = instance.configurationFile.getBaseFile().getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Could not create theme configuration directory");
            FileOutputStream output = null;
            try {
                output = instance.configurationFile.startWrite();
                output.write(json(next).put("autoTheme", nextAuto).put("autoThemeFade", nextFade).put("autoThemeStyle", nextStyle.id()).toString(4).getBytes(StandardCharsets.UTF_8));
                instance.configurationFile.finishWrite(output);
                instance.saved = next;
            } catch (Exception error) {
                instance.configurationFile.failWrite(output);
                throw error;
            }
            boolean enabledAuto = nextAuto && !instance.autoTheme;
            instance.autoTheme = nextAuto;
            instance.autoThemeFade = nextFade;
            instance.autoThemeStyle = nextStyle;
            instance.applySaved();
            if (enabledAuto) {
                // Re-read the current song so turning auto theme on picks up its artwork right away.
                instance.artworkUrl = null;
                instance.updateArtwork(com.lenerd.spotifyplus.module.Utils.playerState);
            }
        } else if (!command.equals("get")) throw new IllegalArgumentException("Unknown theme command: " + command);
        return new JSONObject().put("active", instance.withAuto(json(instance.active))).put("saved", instance.withAuto(json(instance.saved))).put("restartRequired", !instance.active.sameAs(instance.target())).put("supported", instance.supported).put("supportedVersion", JSONObject.NULL).put("compatibility", "fingerprints").put("installedHooks", instance.targets.size()).put("failures", new org.json.JSONArray(instance.failures));
    }"""
    new_with_auto = """    private JSONObject withAuto(JSONObject configuration) throws Exception {
        JSONObject overridesJson = new JSONObject();
        for (Map.Entry<String, Integer> entry : overrideSlots.entrySet()) {
            overridesJson.put(entry.getKey(), String.format(Locale.ROOT, "#%06X", entry.getValue() & 0xffffff));
        }
        return configuration
                .put("autoTheme", autoTheme)
                .put("autoThemeFade", autoThemeFade)
                .put("autoThemeStyle", autoThemeStyle.id())
                .put("manualOverrides", manualOverrides)
                .put("overrideSlots", overridesJson)
                .put("seedColor", String.format(Locale.ROOT, "#%06X", seedColor & 0xffffff))
                .put("generatorStyle", generatorStyle.id());
    }

    public static synchronized JSONObject configuration(String command, JSONObject input) throws Exception {
        ThemeHook instance = installed;
        if (instance == null) throw new IllegalStateException("Theme hook has not initialized");
        if (command.equals("set") || command.equals("reset")) {
            boolean reset = command.equals("reset");
            Palette next = reset ? new Palette(false, DEFAULT_COLORS, 0.18) : readPalette(input, instance.saved);
            boolean nextAuto = !reset && (input.has("autoTheme") ? input.getBoolean("autoTheme") : instance.autoTheme);
            boolean nextFade = reset || (input.has("autoThemeFade") ? input.getBoolean("autoThemeFade") : instance.autoThemeFade);
            ArtworkTheme.Style nextStyle = reset ? ArtworkTheme.Style.NEUTRAL : input.has("autoThemeStyle") ? ArtworkTheme.Style.parse(input.getString("autoThemeStyle")) : instance.autoThemeStyle;
            boolean nextManual = !reset && (input.has("manualOverrides") ? input.getBoolean("manualOverrides") : instance.manualOverrides);
            Map<String, Integer> nextOverrides = new LinkedHashMap<>();
            if (!reset) {
                if (input.has("overrideSlots")) {
                    JSONObject obj = input.optJSONObject("overrideSlots");
                    if (obj != null) {
                        for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
                            String k = keys.next();
                            if (DEFAULT_COLORS.containsKey(k)) nextOverrides.put(k, parseColor(obj.getString(k)));
                        }
                    }
                } else if (nextManual) {
                    nextOverrides.putAll(instance.overrideSlots);
                }
            }
            if (!nextManual) nextOverrides.clear();
            int nextSeed = reset ? com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.DEFAULT_SEED
                    : input.has("seedColor") ? parseColor(input.getString("seedColor")) : instance.seedColor;
            ArtworkTheme.Style nextGenStyle = reset ? ArtworkTheme.Style.NEUTRAL
                    : input.has("generatorStyle") ? ArtworkTheme.Style.parse(input.getString("generatorStyle")) : instance.generatorStyle;

            // Turning Auto Theme ON activates custom theming cleanly.
            boolean turningAutoOn = nextAuto && !instance.autoTheme;
            if (turningAutoOn && !next.enabled) {
                next = new Palette(true, next.colors, next.artworkBlend);
            }

            boolean styleChanged = nextStyle != instance.autoThemeStyle;
            boolean enabledTurnedOn = next.enabled && !instance.saved.enabled;
            boolean overridesCleared = instance.manualOverrides && !nextManual;

            instance.saved = next;
            instance.autoTheme = nextAuto;
            instance.autoThemeFade = nextFade;
            instance.autoThemeStyle = nextStyle;
            instance.manualOverrides = nextManual;
            instance.overrideSlots = Collections.unmodifiableMap(nextOverrides);
            instance.seedColor = nextSeed;
            instance.generatorStyle = nextGenStyle;

            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State unifiedState = instance.toUnifiedState(next);
            File parent = instance.configurationFile.getBaseFile().getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Could not create theme configuration directory");
            FileOutputStream output = null;
            try {
                output = instance.configurationFile.startWrite();
                output.write(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.toApi2Json(unifiedState).toString(4).getBytes(StandardCharsets.UTF_8));
                instance.configurationFile.finishWrite(output);
            } catch (Exception error) {
                instance.configurationFile.failWrite(output);
                throw error;
            }

            android.content.Context ctx = currentActivity != null ? currentActivity : com.lenerd46.spotifyplus.References.currentActivity;
            if (ctx != null) {
                com.lenerd46.spotifyplus.theme.UnifiedThemeStore.writeToPrefs(
                        ctx.getSharedPreferences(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.PREFS_NAME, android.content.Context.MODE_PRIVATE),
                        unifiedState
                );
            }
            instance.applySaved();
            com.lenerd46.spotifyplus.hooks.ThemeHook.syncFromUnified(unifiedState, instance.active.colors);
            if (nextAuto && next.enabled && (turningAutoOn || styleChanged || enabledTurnedOn || overridesCleared || instance.autoSeed == null)) {
                instance.artworkUrl = null;
                Object playerState = com.lenerd.spotifyplus.module.Utils.playerState != null
                        ? com.lenerd.spotifyplus.module.Utils.playerState
                        : com.lenerd46.spotifyplus.References.playerState.get();
                if (playerState != null) instance.updateArtwork(playerState);
            }
        } else if (!command.equals("get")) throw new IllegalArgumentException("Unknown theme command: " + command);
        return new JSONObject().put("active", instance.withAuto(json(instance.active))).put("saved", instance.withAuto(json(instance.saved))).put("restartRequired", !instance.active.sameAs(instance.target())).put("supported", instance.supported).put("supportedVersion", JSONObject.NULL).put("compatibility", "fingerprints").put("installedHooks", instance.targets.size()).put("failures", new org.json.JSONArray(instance.failures));
    }"""
    change(theme_path, old_with_auto, new_with_auto)


def apply(source: Path) -> None:
    settings = source / 'scripts/settings/src'
    for name in ('unified-settings.tsx','settings-palette.ts','theme-generator.ts','theme-page.tsx'):
        shutil.copy2(HERE / 'backports/unified-settings' / name, settings / name)
    patch_api2_theme_hooks(source)
    app = settings / 'app.tsx'
    if not any(marker in app.read_text(encoding='utf-8') for marker in ('SETTINGS_GROUPS:', 'NATIVE_CHILD_APP')):
        patch_app(app)

    text=app.read_text(encoding='utf-8')
    text=text.replace("AppearancePage, LayoutPage, NativeSettingsPage, settingsColors, useSettingsWindow", "AppearancePage, LayoutPage, NativeSettingsPage, openNativeEditor, settingsColors, useSettingsWindow")
    old="onPress={()=>{setPage(item.page);setQuery('');setSearching(false)}}"
    new="""onPress={()=>{
                                    if ((item.page==='general'||item.page==='lyrics'||item.page==='experimental') && openNativeEditor(item.page)) return;
                                    setPage(item.page);setQuery('');setSearching(false)
                                }}"""
    if old in text: text=text.replace(old,new)
    text=text.replace("onPress={()=>setPage('native-theme')}", "onPress={()=>{if(!openNativeEditor('theme'))setPage('native-theme')}}")
    # Only native Settings owns categories and navigation. The API-2 renderer supplies
    # the existing data-driven controls inside a native child host.
    if 'NATIVE_CHILD_APP' not in text:
        start = text.index('const SETTINGS_GROUPS:')
        end = text.index('const readDeveloperMode', start)
        text = text[:start] + text[end:]
        start = text.index('const App = () => {')
        end = text.index('const UIOrderPage =', start)
        text = text[:start] + """// NATIVE_CHILD_APP: the Android settings root owns navigation and the toolbar.
const App = () => {
    const [page] = useState(() => {
        try {
            return SpotifyPlus.Platform.Storage.get<{page: string}>('@unified/native-child')?.page ?? 'extensions';
        } catch { return 'extensions'; }
    });
    useSettingsWindow();
    const [developerMode, setDeveloperModeState] = useState(readDeveloperMode);
    const [localFolder, setLocalFolder] = useState<string | undefined>(readFolderName);
    const [devExtensions, setDevExtensions] = useState<DevExtension[]>(readLocalExtensions);
    useEffect(() => {
        const handleBack = (event: AndroidBackButtonEvent) => {
            event.preventDefault();
            SpotifyPlus.Surfaces.close();
        };
        SpotifyPlus.on('android.backPressed', handleBack);
        return () => SpotifyPlus.off('android.backPressed', handleBack);
    }, []);
    const refreshLocalExtensions = () => {
        setLocalFolder(readFolderName());
        setDevExtensions(Elevated?.refreshLocalExtensions?.() ?? readLocalExtensions());
    };
    const setDeveloperMode = (value: boolean) => {
        Elevated?.setDeveloperMode?.(value);
        setDeveloperModeState(value);
        if (value) refreshLocalExtensions();
        else setDevExtensions([]);
    };
    const chooseLocalFolder = () => {
        if (!Elevated?.pickLocalExtensionsFolder?.()) return;
        setTimeout(refreshLocalExtensions, 1200);
        setTimeout(refreshLocalExtensions, 3000);
    };
    return <View style={{flex:1, backgroundColor:settingsColors.background}}>
        {page === 'theme' ? <ThemePage /> : page === 'backup' ? <BackupPage /> :
            page === 'developer' ? <DeveloperPage developerMode={developerMode} setDeveloperMode={setDeveloperMode}
                localFolder={localFolder} chooseLocalFolder={chooseLocalFolder} refreshLocalExtensions={refreshLocalExtensions}
                devExtensions={developerMode ? devExtensions : []} /> :
            page === 'ui-order' ? <UIOrderPage /> : page === 'about' ? <AboutPage /> : <ExtensionsPage />}
    </View>;
};

""" + text[end:]
    text = text.replace("page === 'ui-order' ? <UIOrderPage /> : <ExtensionsPage />", "page === 'ui-order' ? <UIOrderPage /> : page === 'about' ? <AboutPage /> : <ExtensionsPage />")
    app.write_text(text,encoding='utf-8')
    # Shared palette for existing Settings chrome, preserving actual draft color values.
    for name in ('app.tsx','settings-components.tsx','backup-page.tsx','theme-page.tsx'):
        p = settings / name
        text = p.read_text(encoding='utf-8')
        if name != 'app.tsx' and "from './settings-palette'" not in text:
            text = "import { settingsColors } from './settings-palette';\n" + text
        colors = {'#121212':'background','#141b1b':'background','#282828':'surface','#202b27':'surface',
                  '#1f1f1f':'surface','#202020':'surface','#292929':'pressed','#2a4136':'pressed','#333333':'border','#40534a':'border'}
        for old,new in colors.items():
            text = text.replace("backgroundColor: '"+old+"'", "backgroundColor: settingsColors."+new)
            text = text.replace("borderColor: '"+old+"'", "borderColor: settingsColors."+new)
        text=text.replace("color: '#ffffff'", "color: settingsColors.text")
        text=text.replace("color: '#b3b3b3'", "color: settingsColors.secondary")
        if name=='settings-components.tsx':
            text=text.replace("PRESSED_BACKGROUND = '#000000'", "PRESSED_BACKGROUND = '#2a4136'")
            text=text.replace("minHeight: 44,", "minHeight: 48,").replace("minWidth: 44,", "minWidth: 48,")
        p.write_text(text,encoding='utf-8')
    patch_settings_cards(app.parent)
    hook=source / 'app/src/main/java/com/lenerd/spotifyplus/module/hooks/StorageHook.java'
    for kind,signature in (('get','private String handleGet(String scriptId, String key)'),('set','private void handleSet(String scriptId, String key, Object value)')):
        anchor=signature+' {\n        try {\n            if(currentActivity == null) return'+(' null' if kind=='get' else '')+';'
        if kind=='get':
            body=""" 
            if (key != null && key.startsWith("@unified/")) {
                if (!"com.lenerd.settings".equals(scriptId)) return null;
                Object result = Class.forName("com.lenerd46.spotifyplus.api2.UnifiedSettingsBridge")
                        .getMethod("get", android.app.Activity.class, String.class, String.class)
                        .invoke(null,currentActivity,scriptId,key);
                return result == null ? null : String.valueOf(result);
            }"""
        else:
            body="""
            if (key != null && key.startsWith("@unified/")) {
                if ("com.lenerd.settings".equals(scriptId))
                    Class.forName("com.lenerd46.spotifyplus.api2.UnifiedSettingsBridge")
                        .getMethod("set", android.app.Activity.class, String.class, String.class, Object.class)
                        .invoke(null,currentActivity,scriptId,key,value);
                return;
            }"""
        change(hook,anchor,anchor+body)

