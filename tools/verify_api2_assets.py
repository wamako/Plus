#!/usr/bin/env python3
"""Check the actual bundled runtime and nested extension APK, not just the outer module."""
import io,json,struct,sys,zipfile,argparse,hashlib,re
from verify_module_apk import validate_dex

def validate_storage_classes(classes):
    assert "Lcom/lenerd/spotifyplus/module/hooks/StorageHook;" in classes, "Missing API-2 storage handler"
    assert "Lcom/lenerd46/spotifyplus/api2/Api2Runtime;" in classes, "Missing API-2 bootstrap"


def validate_api_advertisement(sdk, manifest):
    assert re.search(rb'exports\.CURRENT_SCRIPT_API\s*=\s*2\s*;', manifest), 'Packaged loader does not support API 2'
    assert re.search(rb'version:\s*script_manifest_\d+\.CURRENT_SCRIPT_API\b', sdk), 'Public API version must use the loader constant'


LYRICS_SDK_ROUTES = {
    b'cancelWordTiming': b'lyrics.cancelTiming',
    b'lookupWordTiming': b'lyrics.wordTiming',
    b'chooseLyricsSource': b'lyrics.chooseSource',
    b'showGeniusLyrics': b'lyrics.genius',
    b'alignLocalLyrics': b'lyrics.alignLocal',
    b'setLyricsTrackLiked': b'lyrics.setLiked',
}


def validate_lyrics_sdk(sdk, host_runtime):
    for method, route in LYRICS_SDK_ROUTES.items():
        assert re.search(rb'\b' + method + rb'\s*:', sdk) and route in sdk, (
            'Missing packaged Beautiful Lyrics SDK routing: ' + method.decode()
        )
    assert b"'lyrics.providerChanged'" in host_runtime, 'Missing Beautiful Lyrics provider refresh event'
    assert b"'lyrics.offsetChanged'" in host_runtime, 'Missing Beautiful Lyrics offset event'


def needed_libraries(data):
    """Read ELF64 DT_NEEDED through program headers, including stripped binaries."""
    assert data[:6] == b'\x7fELF\x02\x01', 'Expected little-endian ELF64'
    offset=struct.unpack_from('<Q',data,32)[0]
    size,count=struct.unpack_from('<HH',data,54)
    segments=[struct.unpack_from('<IIQQQQQQ',data,offset+i*size) for i in range(count)]
    dynamic=next(p for p in segments if p[0]==2)
    entries=[struct.unpack_from('<qQ',data,i) for i in range(dynamic[2],dynamic[2]+dynamic[5],16)]
    strings=next(value for tag,value in entries if tag==5)
    segment=next(p for p in segments if p[0]==1 and p[3]<=strings<p[3]+p[5])
    base=segment[2]+strings-segment[3]
    return [data[base+value:data.index(b'\0',base+value)].decode() for tag,value in entries if tag==1]

def validate_load_order(binaries, order):
    loaded=set()
    for name in order:
        for dependency in needed_libraries(binaries[name]):
            if dependency in binaries:
                assert dependency in loaded, f'{name} requires {dependency} before loading'
        loaded.add(name)

def verify(path, abi='arm64-v8a'):
    assert abi in ('arm64-v8a','x86_64'), 'Unsupported module ABI'
    with zipfile.ZipFile(path) as apk:
        host_classes=set()
        for entry in apk.namelist():
            if entry.endswith('.dex') and '/' not in entry:
                host_classes.update(validate_dex(entry,apk.read(entry)))
        validate_storage_classes(host_classes)
        assert "Lcom/lenerd/spotifyplus/module/hooks/SystemHook;" in host_classes, "Missing API-2 navigation handler"
        assert "Lcom/lenerd46/spotifyplus/features/GlassBackdrop;" in host_classes, "Missing foreground-excluding glass capture"
        assert "Lcom/lenerd46/spotifyplus/api2/NativePlaylistWriter;" in host_classes, "Missing 9.1.94 playlist writer"
        for name in ["ShuffleEngine", "QueueIdentity", "NavigationIntents", "NativePlaybackCommand", "NativeQueueCommand", "CollectionOrder", "ShuffleDiagnosticsUi", "ShufflePlusBridge", "NativeLikedSongsRead", "NativeLikedSongsBridge", "NativeCreditsBridge", "NativeApiDispatch"]:
            assert "Lcom/lenerd46/spotifyplus/api2/"+name+";" in host_classes, "Missing Shuffle+ native adapter: "+name
        sdk=apk.read('assets/nodejs/loader/script-api.js')
        validate_api_advertisement(sdk, apk.read('assets/nodejs/loader/script-manifest.js'))
        validate_lyrics_sdk(sdk, apk.read('assets/nodejs/loader/host-runtime.js'))
        for name in ['ScriptImageView', 'ScriptImageLoader']:
            assert 'Lcom/lenerd/spotifyplus/module/scripting/'+name+';' in host_classes, 'Missing image backport: '+name
        assert b'createScriptScheduler' in apk.read('assets/nodejs/loader/script-loader.js'), 'Missing extension callback lifecycle protection'
        for name in [b'ShufflePlus:', b'shuffleplus.capabilities', b'shuffleplus.queue', b'shuffleplus.prepare', b'shuffleplus.apply']:
            assert name in sdk, 'Missing packaged Shuffle+ SDK routing: '+name.decode()
        for name in [b'LikedSongs:', b'liked.account', b'liked.capabilities', b'liked.read']:
            assert name in sdk, 'Missing packaged native Liked Songs routing: '+name.decode()
        for name in [b'Credits:', b'credits.capabilities', b'credits.batch', b'credits.cancel']:
            assert name in sdk, 'Missing packaged native Credits routing: '+name.decode()
        assert b'if (opened)' in sdk and b'this.runtime.closeSurface(scriptId)' in sdk, 'Missing Spotify navigation overlay dismissal'
        order=json.loads(apk.read('assets/api2-native-load-order.json'))
        assert set(order)=={'libc++_shared.so','libnode.so','libnative-lib.so'}, 'Incomplete native bootstrap'
        binaries={name:apk.read('lib/'+abi+'/'+name) for name in order}
        validate_load_order(binaries,order)
        expected_node = ('ce00e709fe6b84c5a57b48cbcba8549cf594d752d386a93a8b2c6b76fb9d021a' if abi=='arm64-v8a' else
                         '9acba7e26a1e864f13b78f1b7121773643f3f33a4c6a2fe7d4f63eb06d4d3af1')
        assert hashlib.sha256(binaries['libnode.so']).hexdigest()==expected_node, 'Unexpected pinned Node binary'
        for name in ['lib/'+abi+'/libnode.so','lib/'+abi+'/libnative-lib.so','assets/nodejs/addons/'+abi+'/spotifyplus_bridge.node']:
            data=apk.read(name)
            assert data[:5]==b'\x7fELF\x02' and struct.unpack_from('<H',data,18)[0]==(183 if abi=='arm64-v8a' else 62), f'Invalid {abi} runtime binary: {name}'
        for name in ['assets/nodejs/host.js','assets/nodejs/elevated/marketplace/index.js','assets/nodejs/elevated/settings/index.js']:
            assert len(apk.read(name))>100, f'Missing runtime entry: {name}'
        settings_bundle = apk.read('assets/nodejs/elevated/settings/index.js')
        for marker in (b'@unified/native-child', b'Extension settings', b'Backup', b'plus:card'):
            assert marker in settings_bundle, f'Missing unified settings marker: {marker}'
        marketplace = apk.read('assets/nodejs/elevated/marketplace/index.js')
        for marker in (b'plus:page', b'plus:header', b'plus:card'):
            assert marker in marketplace, f'Missing Marketplace style role: {marker}'
        for script in ('bookmarksplus', 'genres', 'listeningstats', 'playlistplus', 'sortplay', 'shuffleplus'):
            bundle = apk.read(f'assets/api2-extensions/local-suite/com.wamako.{script}/index.js')
            for marker in (b'plus:page', b'plus:header', b'plus:action'):
                assert marker in bundle, f'Missing {script} style role: {marker}'
        for name in ['marketplace','settings']:
            base='assets/nodejs/elevated/'+name+'/'
            metadata=json.loads(apk.read(base+'manifest.json'))
            assert metadata['api']==2 and len(apk.read(base+metadata['main']))>100
        prefix='assets/api2-extensions/beautiful-lyrics/'
        manifest=json.loads(apk.read(prefix+'manifest.json'))
        assert manifest['api']==2
        assert len(apk.read(prefix+manifest['main']))>100
        with zipfile.ZipFile(io.BytesIO(apk.read(prefix+manifest['native']['apk']))) as native:
            assert native.testzip() is None
            classes=set();count=0
            for name in native.namelist():
                if name.endswith('.dex') and '/' not in name:
                    found=validate_dex(name,native.read(name));assert not classes.intersection(found),'Duplicate extension classes';classes.update(found);count+=1
            assert count>0
            assert 'L'+manifest['native']['pluginClass'].replace('.','/')+';' in classes,'Missing native plugin entry point'
        print(f'PASS: {abi} API-2 storage handler, runtime, marketplace, settings, Beautiful Lyrics ({count} DEX files)')

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('path')
    parser.add_argument('--abi', choices=('arm64-v8a','x86_64'), default='arm64-v8a')
    args=parser.parse_args()
    verify(args.path,args.abi)
