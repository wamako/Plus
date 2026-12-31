import React, { useEffect, useState } from 'react';
import { SpotifyPlus } from 'spotifyplus';
import { Pressable, ScrollView, Text, View } from 'spotifyplus/react';
import { ExtensionSettingItemRenderer } from './settings-components';

import {
    compositeOver, ensureReadableText, readableForeground, settingsColors, updateSettingsPalette, type SettingsPalette,
} from './settings-palette';
export { settingsColors } from './settings-palette';

type Values = Record<string, string | number | boolean | null>;
type Layout = Values & { schema_version: number; density: string; width: string; editable?: boolean };
type Window = { width: number; fontScale: number; rev?: string; palette?: SettingsPalette };
type Result = { token: string; ok: boolean; message: string };
const storage = SpotifyPlus.Platform.Storage;
const prefix = '@unified/';
const layoutDefaults: Layout = { schema_version: 1, density: 'comfortable', width: 'adaptive' };
const appearanceKeys = [
    'preset','glass_style','enabled','headers','player','menus','cards','amoled_enabled','contrast_mode',
    'reduced_transparency_mode','reduced_motion_mode','override_blur_level','override_glass_intensity',
    'override_scrim_opacity','override_capture_interval_ms','override_artwork_gradients','override_background_motion','intensity',
];
let sequence = 0;

function read<T>(key: string): T | null {
    try { return storage.get<T>(prefix + key); } catch { return null; }
}

function write(key: string, request: object): Result {
    const token = Date.now() + '-' + (++sequence);
    try {
        storage.set(prefix + key, { ...request, token });
        const result = read<Result>('result');
        if (result?.token === token) return result;
    } catch { /* Report failure rather than claiming a write. */ }
    return { token, ok: false, message: 'Settings service unavailable. Reopen Settings.' };
}

const windowListeners = new Set<(next?: Window) => void>();
let lastContextRev: string | null = null;

function samePalette(a?: SettingsPalette, b?: SettingsPalette): boolean {
    if (a === b) return true;
    if (!a || !b) return false;
    return a.background === b.background
        && a.surface === b.surface
        && a.pressed === b.pressed
        && a.border === b.border
        && a.text === b.text
        && a.secondary === b.secondary
        && a.accent === b.accent;
}

function sameWindow(a: Window, b: Window): boolean {
    return a.width === b.width
        && a.fontScale === b.fontScale
        && a.rev === b.rev
        && samePalette(a.palette, b.palette);
}

export function refreshSettingsWindow() {
    const next = read<Window>('context');
    if (next) {
        lastContextRev = next.rev ?? null;
        if (next.palette) updateSettingsPalette(next.palette);
    }
    for (const listener of windowListeners) {
        try { listener(next ?? undefined); } catch { /* ignore listener errors */ }
    }
}

export function useSettingsWindow(): Window {
    const [window, setWindow] = useState<Window>(() => {
        const initial = read<Window>('context');
        if (initial) {
            lastContextRev = initial.rev ?? null;
            return initial;
        }
        return { width: 360, fontScale: 1 };
    });
    updateSettingsPalette(window.palette);
    useEffect(() => {
        const applyWindow = (provided?: Window) => {
            const next = provided ?? read<Window>('context');
            if (!next) return;
            lastContextRev = next.rev ?? null;
            updateSettingsPalette(next.palette);
            setWindow(previous => sameWindow(previous, next) ? previous : next);
        };
        const checkRevision = () => {
            const rev = read<{ rev?: string }>('context-rev')?.rev;
            if (rev !== undefined && rev === lastContextRev) return;
            applyWindow();
        };
        windowListeners.add(applyWindow);
        const timer = setInterval(checkRevision, 5000);
        return () => {
            windowListeners.delete(applyWindow);
            clearInterval(timer);
        };
    }, []);
    return window;
}

export function openNativeEditor(page: 'general' | 'lyrics' | 'experimental' | 'theme' | 'home'): boolean {
    // Native settings are invoked through their existing handlers. Close this surface only after
    // the host confirms it can route the request.
    const result = write('open', { page });
    if (result.ok) SpotifyPlus.Surfaces.close();
    return result.ok;
}

function Button({ label, onPress, primary = false, disabled = false }: {
    label: string; onPress: () => void; primary?: boolean; disabled?: boolean;
}) {
    const pressedPrimary = compositeOver(settingsColors.accent, 0.82, settingsColors.background);
    return <Pressable accessibilityLabel={label} disabled={disabled} onPress={onPress}
        style={({pressed}) => {
            const bg = primary
                ? (pressed ? pressedPrimary : settingsColors.accent)
                : (pressed ? settingsColors.pressed : settingsColors.surface);
            return {
                minHeight: 48, minWidth: 48, paddingHorizontal: 14, paddingVertical: 10,
                borderRadius: 24, borderWidth: 1, borderColor: primary ? settingsColors.accent : settingsColors.border,
                backgroundColor: bg, opacity: disabled ? 0.45 : 1,
                alignItems: 'center', justifyContent: 'center', flex: 1,
            };
        }}>
        {({pressed}) => {
            const bg = primary
                ? (pressed ? pressedPrimary : settingsColors.accent)
                : (pressed ? settingsColors.pressed : settingsColors.surface);
            const fg = primary
                ? readableForeground(bg)
                : ensureReadableText(settingsColors.text, bg, 4.5);
            return <Text style={{ color: fg, fontSize: 14, fontWeight: '700', textAlign: 'center' }}>{label}</Text>;
        }}
    </Pressable>;
}

export function NativeSettingsPage({ page }: { page: 'general' | 'lyrics' | 'experimental' | 'theme' | 'home' }) {
    const [message, setMessage] = useState('');
    const titles = { general:'General', lyrics:'Beautiful Lyrics', experimental:'Experimental', theme:'Native theme settings', home:'Native Plus settings' };
    return <ScrollView style={{flex:1}} contentContainerStyle={{padding:16,gap:12}}>
        <Text style={{color:settingsColors.text,fontSize:24,fontWeight:'700'}}>{titles[page]}</Text>
        <Text style={{color:settingsColors.secondary,fontSize:14}}>Open the existing Plus editor. All existing values and live callbacks are retained.</Text>
        <Button primary label={'Open '+titles[page]} onPress={() => {
            if (!openNativeEditor(page)) setMessage('Native settings unavailable. Open Spotify Plus Settings from the drawer.');
        }} />
        {!!message && <Text style={{color:'#ffb4b4'}}>{message}</Text>}
    </ScrollView>;
}

const heading = (label: string) => <Text style={{color:settingsColors.text,fontSize:18,fontWeight:'700',marginTop:12,marginBottom:8}}>{label}</Text>;

function Choice({label,detail,selected,onPress,illustration}: {label:string;detail:string;selected:boolean;onPress:()=>void;illustration?:number}) {
    return <Pressable accessibilityLabel={label+(selected?', selected':'')} onPress={onPress}
        style={{ minHeight:64, flex:1, padding:12, borderRadius:14, borderWidth:1,
            borderColor:selected?'#71dca0':settingsColors.border,
            backgroundColor:selected?'#294438':settingsColors.surface, gap:5 }}>
        {illustration!==undefined&&<View style={{height:34,padding:5,borderRadius:7,borderWidth:1,
            borderColor:settingsColors.border,backgroundColor:'#18251f',justifyContent:'center',gap:illustration}}>
            {[1,2,3].map(line=><View key={line} style={{height:2,borderRadius:2,backgroundColor:'#97b9a7'}}/>)}
        </View>}
        <Text style={{color:settingsColors.text,fontSize:15,fontWeight:'700'}}>{selected?'●  ':'○  '}{label}</Text>
        <Text style={{color:settingsColors.secondary,fontSize:12}}>{detail}</Text>
    </Pressable>;
}

function Footer({dirty,editable,status,onApply,onDiscard,onReset,wide}:{
    dirty:boolean;editable:boolean;status:string;onApply:()=>void;onDiscard:()=>void;onReset:()=>void;wide:boolean;
}) {
    return <View style={{padding:12,backgroundColor:settingsColors.surface,borderRadius:14,gap:8}}>
        <Text style={{color:settingsColors.secondary,fontSize:13}}>{status || (dirty?'Unsaved preview':'Saved settings')}</Text>
        <View style={{flexDirection:wide?'row':'column',gap:8}}>
            <Button label="Reset" disabled={!editable} onPress={onReset}/>
            <Button label="Discard" disabled={!dirty} onPress={onDiscard}/>
            <Button label="Apply" primary disabled={!dirty||!editable} onPress={onApply}/>
        </View>
    </View>;
}

function useDraft<T extends Values>(key: string) {
    const [saved,setSaved]=useState<T|null>(()=>read<T>(key));
    const [draft,setDraft]=useState<T|null>(saved);
    const [status,setStatus]=useState('');
    const dirty=!!draft&&!!saved&&[...new Set([...Object.keys(draft),...Object.keys(saved)])].some(key=>(draft[key]??null)!==(saved[key]??null));
    const update=(field:string,value:Values[string])=>{setDraft(previous=>previous?{...previous,[field]:value}:previous);setStatus('')};
    const discard=()=>{setDraft(saved);setStatus('')};
    const reload=()=>{const result=read<T>(key);setSaved(result);setDraft(result)};
    const apply=(patch?:Values)=>{
        if (!saved||!draft) return;
        const result=write(key,{expected:saved,draft,patch});
        setStatus(result.message);
        if (result.ok) {
            reload();
            if (key === 'appearance' || key === 'layout') refreshSettingsWindow();
        }
    };
    return {saved,draft,dirty,update,discard,reload,apply,status,setDraft,setStatus};
}

function previewDimensions(density:string,width:string,device:number,fontScale:number) {
    const pane=width==='full'||fontScale>=1.3?device:device>=840?720:device>=600?600:device;
    return {pane,padding:density==='compact'?12:density==='spacious'?24:18,
        gap:density==='compact'?4:density==='spacious'?16:8,target:density==='spacious'?64:48};
}

export function LayoutPage({window}: {window:Window}) {
    const model=useDraft<Layout>('layout');
    const [device,setDevice]=useState(window.width>=840?1000:window.width>=600?800:390);
    const d=model.draft;
    if (!d) return <NativeSettingsPage page="home"/>;
    const sample=previewDimensions(d.density,d.width,device,window.fontScale);
    const horizontal=window.width>=420&&window.fontScale<1.3;
    return <ScrollView style={{flex:1}} contentContainerStyle={{padding:16,gap:12}}>
        <Text style={{color:settingsColors.text,fontSize:24,fontWeight:'700'}}>Layout</Text>
        <Text style={{color:settingsColors.secondary,fontSize:14}}>Personalize spacing and content width across Plus-owned pages.</Text>
        {heading('Control spacing')}
        <View style={{flexDirection:horizontal?'row':'column',gap:8}}>
            {([['compact','Compact','More content'],['comfortable','Comfortable','Everyday · Default'],['spacious','Spacious','Extra room']]).map(([value,label,detail])=>
                <Choice key={value} label={label} detail={detail} illustration={value==="compact"?3:value==="spacious"?7:5} selected={d.density===value} onPress={()=>model.update('density',value)}/>)}
        </View>
        {heading('Content width')}
        <Choice label="Adaptive" detail="Centered on wider windows · Default" selected={d.width==='adaptive'} onPress={()=>model.update('width','adaptive')}/>
        <Choice label="Full width" detail="Use available safe width" selected={d.width==='full'} onPress={()=>model.update('width','full')}/>
        <View style={{padding:12,borderRadius:16,borderWidth:1,borderColor:settingsColors.border,backgroundColor:settingsColors.surface,gap:10}}>
            {heading('Live preview')}
            <View style={{flexDirection:horizontal?'row':'column',gap:6}}>
                {([[390,'Phone'],[800,'Landscape'],[1000,'Tablet']] as const).map(([value,label])=>
                    <Choice key={value} label={label} detail={value+' dp'} selected={device===value} onPress={()=>setDevice(value)}/>)}
            </View>
            <View style={{borderRadius:12,backgroundColor:'#101a15',padding:8,alignItems:'center'}}>
                <View style={{width:Math.round(sample.pane/device*100)+'%' as any,padding:sample.padding,gap:sample.gap}}>
                    {['Extensions','Listening Stats','Shuffle+','Marketplace'].map(label=>
                        <View key={label} style={{minHeight:sample.target,padding:8,borderRadius:10,backgroundColor:'#2a3a30',justifyContent:'center'}}>
                            <Text style={{color:settingsColors.text,fontSize:14}}>{label}</Text>
                        </View>)}
                </View>
                <Text style={{color:settingsColors.secondary,fontSize:13}}>{sample.pane} / {device} dp</Text>
            </View>
            <Text style={{color:settingsColors.secondary,fontSize:13}}>Applies to supported Plus pages. Spotify navigation keeps its layout.</Text>
        </View>
        <Footer wide={horizontal} dirty={model.dirty} editable={d.editable!==false}
            status={d.editable===false?'Layout settings were saved by a newer version.':model.status}
            onApply={()=>model.apply()} onDiscard={model.discard} onReset={()=>model.setDraft({...layoutDefaults,editable:d.editable!==false})}/>
    </ScrollView>;
}

type Option = {label:string; value:string};
const inherited: Option={label:'Inherited',value:'inherit'};
const follow:Option={label:'Follow system',value:'system'};
const options=(...labels:string[])=>labels.map(label=>({label,value:label.toLowerCase()}));
const numbered=(labels:string[],values:number[])=>[inherited,...labels.map((label,index)=>({label,value:String(values[index])}))];

export function AppearancePage({window}: {window:Window}) {
    const model=useDraft<Values>('appearance');
    const d=model.draft;
    if (!d) return <NativeSettingsPage page="home"/>;
    const horizontal=window.width>=420&&window.fontScale<1.3;
    const toggle=(key:string,label:string,fallback:boolean)=> <ExtensionSettingItemRenderer key={key}
        item={{type:'toggle',id:key,label,value:typeof d[key]==='boolean'?d[key] as boolean:fallback}}
        onChange={setting=>{if(setting.type==='toggle')model.update(key,setting.value)}}/>;
    const select=(key:string,label:string,choices:Option[],fallback:string,numeric=false)=><ExtensionSettingItemRenderer key={key}
        item={{type:'radio',id:key,label,value:d[key]==null?fallback:String(d[key]),options:choices}}
        onChange={setting=>{if(setting.type==='radio')model.update(key,setting.value==='inherit'?null:numeric?Number(setting.value):setting.value)}}/>;
    const slider=(key:string,label:string,max:number)=> <View key={key}>
        <ExtensionSettingItemRenderer item={{type:'toggle',id:key+'-custom',label:label+' override',value:typeof d[key]==='number'}}
            onChange={setting=>{if(setting.type==='toggle')model.update(key,setting.value?Math.round(max/2):null)}}/>
        {typeof d[key]==='number'&&<ExtensionSettingItemRenderer
            item={{type:'slider',id:key,label,value:d[key] as number,min:0,max,step:1}}
            onChange={setting=>{if(setting.type==='slider')model.update(key,setting.value)}}/>}
    </View>;    const apply=()=>{
        const patch:Values={};
        for(const key of appearanceKeys) if (d[key]!==model.saved?.[key]) patch[key]=d[key]??null;
        model.apply(patch);
    };
    return <ScrollView style={{flex:1}} contentContainerStyle={{padding:16,gap:10}}>
        <Text style={{color:settingsColors.text,fontSize:24,fontWeight:'700'}}>Appearance &amp; Glass</Text>
        <Text style={{color:settingsColors.secondary,fontSize:14}}>Fine-tune surface depth, visual effects and accessibility.</Text>
        {heading('Appearance preset')}
        <View style={{flexDirection:horizontal?'row':'column',gap:8}}>
            {([['performance','Performance','Flat glass'],['balanced','Balanced','Everyday quality'],['quality','Quality','Richer effects']]).map(([value,label,detail])=>
                <Choice key={value} label={label} detail={detail} selected={(d.preset??'balanced')===value} onPress={()=>model.update('preset',value)}/>)}
        </View>
        <View style={{padding:16,borderRadius:16,backgroundColor:'#263c32',borderWidth:1,borderColor:settingsColors.border}}>
            <Text style={{color:settingsColors.text,fontSize:18,fontWeight:'700'}}>Surface preview</Text>
            <Text style={{color:settingsColors.secondary,marginTop:6}}>{String(d.preset??'balanced')} · {d.enabled?'Glass enabled':'Glass disabled'}</Text>
            <View style={{padding:14,marginTop:12,borderRadius:12,backgroundColor:d.enabled?'#537268':'#29362f'}}>
                <Text style={{color:settingsColors.text,fontWeight:'600'}}>Now playing</Text>
                <Text style={{color:settingsColors.text,fontSize:12}}>Illustrative surface sample</Text>
            </View>
        </View>
        {heading('Surfaces')}
        {toggle('enabled','Enable glass styling',false)}
        {toggle('headers','Headers and toolbars',true)}
        {toggle('player','Mini-player and navigation',true)}
        {toggle('menus','Menus and drawer surfaces',true)}
        {toggle('cards','Cards and settings rows',true)}
        {heading('Independent overrides')}
        {select('override_blur_level','Blur level',numbered(['Off','Low','Medium','High'],[0,1,2,3]),'inherit',true)}
        {slider('override_glass_intensity','Glass intensity',100)}
        {slider('override_scrim_opacity','Scrim opacity',255)}
        {select('override_capture_interval_ms','Capture cadence',numbered(['Off','500 ms','250 ms','120 ms'],[0,500,250,120]),'inherit',true)}
        {select('override_artwork_gradients','Artwork gradients',numbered(['Off','On'],[0,1]),'inherit',true)}
        {select('override_background_motion','Background motion',numbered(['Off','On'],[0,1]),'inherit',true)}
        {heading('Accessibility')}
        {toggle('amoled_enabled','AMOLED black',false)}
        {select('contrast_mode','Contrast',[follow,...options('Normal','High')],'system')}
        {select('reduced_transparency_mode','Reduced transparency',[follow,...options('On','Off')],'system')}
        {select('reduced_motion_mode','Reduced motion',[follow,...options('On','Off')],'system')}
        <Button label="Reset overrides to preset" onPress={()=>model.setDraft({...d,...Object.fromEntries(appearanceKeys.filter(k=>k.startsWith('override_')).map(k=>[k,null]))})}/>
        <Footer wide={horizontal} dirty={model.dirty} editable={true} status={model.status}
            onApply={apply} onDiscard={model.discard} onReset={()=>model.setDraft(Object.fromEntries(appearanceKeys.map(k=>[k,null])))}/>
    </ScrollView>;
}



