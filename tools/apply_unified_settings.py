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
    change(folder/'theme-page.tsx', "<Pressable accessibilityLabel='Custom colors'",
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
    change(app, "{page === 'theme' && <ThemePage />}", """{page === 'theme' && <View style={{flex:1}}>
                    <SettingsCategory icon={ICONS.theme} title='Native theme settings' subtitle='Existing automatic and custom theme controls'
                        onPress={()=>setPage('native-theme')}/>
                    <ThemePage />
                </View>}""")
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


def apply(source: Path) -> None:
    settings = source / 'scripts/settings/src'
    for name in ('unified-settings.tsx','settings-palette.ts'):
        shutil.copy2(HERE / 'backports/unified-settings' / name, settings / name)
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

