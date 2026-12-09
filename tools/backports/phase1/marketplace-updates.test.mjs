import assert from 'node:assert/strict';
import test from 'node:test';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

async function load(entry, globals = {}) {
    const result = await build({
        entryPoints: [fileURLToPath(new URL(`../../../../../../../scripts/marketplace/src/${entry}`, import.meta.url))],
        bundle: true, platform: 'node', format: 'cjs', write: false, external: ['spotifyplus', 'spotifyplus/*', 'react', 'react/*'],
    });
    const module = { exports: {} };
    vm.runInNewContext(result.outputFiles[0].text, { module, exports: module.exports, console, ...globals });
    return module.exports;
}

test('Original Spotify Plus includes every extension from the two curated repositories', async () => {
    const { getOriginalExtensions } = await load('original-collection.tsx', {
        require: name => {
            if (name === 'spotifyplus') return { SpotifyPlus: { Assets: { image: path => path } } };
            if (name === 'react' || name === 'react/jsx-runtime' || name === 'spotifyplus/react') return {};
            throw new Error(`Unexpected dependency ${name}`);
        },
    });
    const items = [
        ...Array.from({ length: 5 }, (_, index) => ({ id: `original-${index}`, repository: { owner: 'LeNerd46', name: 'spotifyplus-extensions' } })),
        { id: 'lyrics', repository: { owner: 'LENERD46', name: 'Beautiful-Lyrics-Spotify-Plus' } },
        { id: 'other-owner', repository: { owner: 'someone', name: 'spotifyplus-extensions' } },
        { id: 'other-repo', repository: { owner: 'LeNerd46', name: 'bookmarks' } },
        { id: 'similar-name', repository: { owner: 'LeNerd46', name: 'spotifyplus-extensions-copy' } },
        { id: 'no-source', githubUrl: 'https://github.com/LeNerd46/spotifyplus-extensions' },
    ];
    assert.deepEqual(Array.from(getOriginalExtensions(items), item => item.id), [...Array.from({ length: 5 }, (_, index) => `original-${index}`), 'lyrics']);
    assert.deepEqual(Array.from(getOriginalExtensions([])), []);
});

test('collection details return to the collection before Back returns home', async () => {
    const jsx = (type, props) => ({ type, props });
    const states = [];
    const effects = [];
    const ref = { current: null };
    let stateIndex = 0;
    let back;
    let closed = 0;
    const { default: App } = await load('app.tsx', {
        require: name => {
            if (name === 'react') return {
                useState: initial => {
                    const index = stateIndex++;
                    if (!(index in states)) states[index] = initial;
                    return [states[index], value => { states[index] = value; }];
                },
                useRef: () => ref,
                useEffect: effect => effects.push(effect),
            };
            if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx };
            if (name === 'spotifyplus') return { SpotifyPlus: {
                Assets: { image: path => path },
                on: (name, handler) => { if (name === 'android.backPressed') back = handler; },
                off: () => {}, Surfaces: { close: () => closed++ },
            } };
            if (name === 'spotifyplus/react' || name === 'spotifyplus/react/reanimated') return {};
            throw new Error(`Unexpected dependency ${name}`);
        },
    });
    const render = () => { stateIndex = 0; return App(); };
    const visit = (node, predicate) => {
        if (!node || typeof node !== 'object') return;
        if (Array.isArray(node)) return node.map(item => visit(item, predicate)).find(Boolean);
        return predicate(node) ? node : visit(node.props?.children, predicate);
    };
    const home = render();
    effects.at(-1)(); // Register the Android Back listener, without starting network effects.
    const card = visit(home, node => node.type?.name === 'OriginalCollectionCard');
    assert.ok(card);
    card.props.onPress();
    const page = visit(render(), node => node.type?.name === 'OriginalCollectionPage');
    assert.ok(page);
    page.props.onSelectExtension({ id: 'lyrics', name: 'Beautiful Lyrics' });
    assert.ok(visit(render(), node => node.props?.extension?.id === 'lyrics'));
    const event = { preventDefault() {} };
    back(event);
    assert.ok(visit(render(), node => node.type?.name === 'OriginalCollectionPage'));
    back(event);
    assert.ok(visit(render(), node => node.type?.name === 'OriginalCollectionCard'));
    assert.equal(closed, 0);
    back(event);
    assert.equal(closed, 1);
});

test('version comparison respects numeric parts, prereleases and build metadata', async () => {
    const { isNewerVersion } = await load('version.ts');
    for (const [available, installed, expected] of [
        ['1.10.0', '1.9.0', true], ['1.9.0', '1.10.0', false],
        ['2.0.0', '1.99.0', true], ['1.2.3.4', '1.2.3.3', true],
        ['v1.2', '1.2.0', false], ['1.0+new', '1.0+old', false],
        ['1.0', '1.0-rc.1', true], ['1.0-rc.1', '1.0', false],
        ['1.0-beta.10', '1.0-beta.2', true], ['1.0-beta.2', '1.0-beta.10', false],
        ['1.0-rc.1', '1.0-beta.9', true], ['1.0-beta.1', '1.0-beta', true],
        ['1.0-beta', '1.0-beta.1', false], ['latest', '1.0', false],
        ['1.0', undefined, false], ['1.0', 'unknown', false],
    ]) assert.equal(isNewerVersion(available, installed), expected, `${available} vs ${installed}`);
});

const reactStub = { useState: value => [value, () => {}], useEffect: () => {} };

test('an update is reported when the repository main file differs from the installed one', async () => {
    const repo = () => ({ owner: 'LeNerd24', name: 'spotifyplus-extensions', branch: 'master' });
    const installedMain = { same: 'console.log(1);', changed: 'console.log(1);', listed: 'old', broken: 'x', orphan: 'x' };
    const remoteMain = { same: 'console.log(1);', changed: 'console.log(2);', listed: 'new' };
    const requests = [];
    const { checkForUpdates, getUpdateState, clearUpdate } = await load('updates.ts', {
        require: name => name === 'react' ? reactStub : {},
        __spotifyplus_elevated__: {
            listInstalledExtensions: () => [
                { id: 'same', name: 'Same', version: '1.0', source: repo() },
                { id: 'changed', name: 'Changed', version: '1.0', source: repo() },
                { id: 'listed', name: 'Listed', version: '1.0' },
                { id: 'broken', name: 'Broken', version: '1.0', source: repo() },
                { id: 'orphan', name: 'Orphan', version: '1.0' },
            ],
            readInstalledExtensionMain: id => installedMain[id],
            installExtension() {}, uninstallExtension() {},
        },
        fetch: async url => {
            requests.push(url);
            if (url.endsWith('/manifest.json')) return { ok: true, json: async () => [
                ...['same', 'changed', 'listed', 'broken'].map(id => ({ id, name: id, description: '', version: id === 'listed' ? '2.0' : '1.0', api: 2, main: `${id}.js` })),
            ] };
            const [, id] = url.match(/\/master\/([^/?]+)$/) ?? [];
            if (id === 'broken.js') return { ok: false, status: 404 };
            if (id?.endsWith('.js')) return { ok: true, text: async () => remoteMain[id.slice(0, -3)] };
            throw new Error(`Unexpected request: ${url}`);
        },
    });
    let catalogLoads = 0;
    const loadCatalog = async () => { catalogLoads++; return [{ id: 'listed', repository: repo() }]; };
    const pending = checkForUpdates(loadCatalog);
    assert.equal(checkForUpdates(loadCatalog), pending);
    assert.equal(getUpdateState().checking, true);
    const result = await pending;
    assert.equal(result.checking, false);
    assert.deepEqual(Array.from(result.updates, update => [update.id, update.installedVersion, update.availableVersion]), [['changed', '1.0', '1.0'], ['listed', '1.0', '2.0']]);
    assert.deepEqual(Array.from(result.failed), ['Broken']);
    assert.deepEqual(Array.from(result.unknownSource), ['Orphan']);
    assert.equal(catalogLoads, 1);
    assert.ok(requests.includes('https://raw.githubusercontent.com/LeNerd24/spotifyplus-extensions/master/changed.js'));
    clearUpdate('changed');
    assert.deepEqual(Array.from(getUpdateState().updates, update => update.id), ['listed']);
});

test('a failed installed-extension listing does not leave the check running', async () => {
    const { checkForUpdates, getUpdateState } = await load('updates.ts', {
        require: name => name === 'react' ? reactStub : {},
        __spotifyplus_elevated__: { listInstalledExtensions: () => { throw new Error('disk'); }, installExtension() {}, uninstallExtension() {} },
    });
    await assert.rejects(checkForUpdates(async () => []), /disk/);
    assert.equal(getUpdateState().checking, false);
});

test('startup catalog bypasses stale caches, is reused by pages, and can be rechecked', async () => {
    const requests = [];
    let version = '2.0';
    let fail = false;
    const { loadCatalog } = await load('catalog.ts', {
        require: () => ({ SpotifyPlus: { Platform: { Storage: { Cache: {
            read: () => { throw new Error('Startup must bypass caches'); }, write: () => {},
        } } } } }),
        fetch: async url => {
            requests.push(url);
            if (fail) throw new Error('offline');
            if (url.endsWith('/releases/latest')) return { ok: false, status: 404 };
            if (url.includes('/beautiful-lyrics-spotify-plus/') && url.endsWith('/manifest.json')) return { ok: true, json: async () => ({ id: 'lyrics', name: 'Lyrics', description: '', version: '1.0', api: 2, main: 'index.js' }) };
            if (url.endsWith('/manifest.json')) return { ok: true, json: async () => ({ id: 'test', name: 'Test', description: '', version, api: 2, main: 'index.js', author: [{ name: 'Author', url: 'https://example.com/author' }] }) };
            throw new Error(`Unexpected request: ${url}`);
        },
    });
    const startup = loadCatalog();
    assert.equal(loadCatalog(), startup);
    assert.equal((await startup).extensions[0].version, '2.0');
    assert.equal((await startup).incomplete, false);
    assert.equal(requests.length, 4, 'two curated manifests and one release lookup per populated repository');
    version = '3.0';
    assert.equal((await loadCatalog()).extensions[0].version, '2.0');
    assert.equal((await loadCatalog(true)).extensions[0].version, '3.0');
    fail = true;
    const offline = await loadCatalog(true);
    assert.equal(offline.incomplete, true);
    assert.deepEqual(Array.from(offline.failures, failure => failure.reason), ['network request failed', 'network request failed']);
    fail = false;
    assert.equal((await loadCatalog(true)).extensions[0].version, '3.0');
});

test('a failed repository check is marked incomplete, not reported as up to date', async () => {
    const { loadCatalog } = await load('catalog.ts', {
        require: () => ({ SpotifyPlus: { Platform: { Storage: { Cache: { write: () => {} } } } } }),
        fetch: async url => url.includes('/search/repositories')
            ? { json: async () => ({ items: [{ owner: { login: 'owner' }, name: 'repo', default_branch: 'main' }] }) }
            : { ok: false, status: 503 },
    });
    const result = await loadCatalog();
    assert.equal(result.incomplete, true);
    assert.equal(result.extensions.length, 0);
    assert.deepEqual(Array.from(result.failures, failure => [failure.repository, failure.reason]), [
        ['LeNerd24/spotifyplus-extensions', 'HTTP 503'],
        ['LeNerd24/beautiful-lyrics-spotify-plus', 'HTTP 503'],
    ]);
});

test('a curated repository without its required manifest marks the catalog incomplete', async () => {
    const { loadCatalog } = await load('catalog.ts', {
        require: () => ({ SpotifyPlus: { Platform: { Storage: { Cache: { write: () => {} } } } } }),
        fetch: async url => {
            if (url.endsWith('/releases/latest') || url.includes('/beautiful-lyrics-spotify-plus/')) return { ok: false, status: 404 };
            if (url.endsWith('/manifest.json')) return { ok: true, status: 200, json: async () => ({ id: 'test', name: 'Test', description: '', version: '1.0', api: 2, main: 'index.js' }) };
            throw new Error(`Unexpected request: ${url}`);
        },
    });
    const result = await loadCatalog();
    assert.equal(result.incomplete, true);
    assert.deepEqual(Array.from(result.failures, failure => [failure.repository, failure.reason]), [
        ['LeNerd24/beautiful-lyrics-spotify-plus', 'HTTP 404'],
    ]);
    assert.deepEqual(Array.from(result.extensions, extension => extension.id), ['test']);
});

test('a failed or incomplete catalog load is retried the next time it is requested', async () => {
    let mode = 'offline';
    const { loadCatalog } = await load('catalog.ts', {
        require: () => ({ SpotifyPlus: { Platform: { Storage: { Cache: { write: () => {} } } } } }),
        fetch: async url => {
            if (mode === 'offline') throw new Error('offline');
            if (url.endsWith('/releases/latest')) return { ok: false, status: 404 };
            if (url.includes('/beautiful-lyrics-spotify-plus/') && url.endsWith('/manifest.json')) return mode === 'online'
                ? { ok: true, status: 200, json: async () => ({ id: 'lyrics', name: 'Lyrics', description: '', version: '1.0', api: 2, main: 'index.js' }) }
                : { ok: false, status: 404 };
            if (mode === 'unavailable') return { ok: false, status: 503 };
            if (url.endsWith('/manifest.json')) return { ok: true, status: 200, json: async () => ({ id: 'test', name: 'Test', description: '', version: '1.0', api: 2, main: 'index.js' }) };
            throw new Error(`Unexpected request: ${url}`);
        },
    });
    assert.equal((await loadCatalog()).incomplete, true);
    mode = 'unavailable';
    assert.equal((await loadCatalog()).incomplete, true);
    mode = 'online';
    const recovered = loadCatalog();
    assert.equal((await recovered).incomplete, false);
    assert.equal(loadCatalog(), recovered);
});

test('a repository manifest array lists each extension and installs only the selected package', async () => {
    const repository = { owner: 'LeNerd24', name: 'spotifyplus-extensions', branch: 'master' };
    const manifests = [
        { id: 'first', name: 'First', description: '', version: '1.0', api: 2, main: 'first/index.js', assets: ['assets/**/*'] },
        { id: 'second', name: 'Second', description: '', version: '2.0', api: 2, main: 'second/index.js', assets: ['assets/**/*'] },
    ];
    const requests = [];
    const installs = [];
    const files = ['first/index.js', 'first/assets/icon.png', 'second/index.js', 'second/assets/icon.png'];
    const globals = {
        require: () => ({ SpotifyPlus: { Platform: { Storage: { Cache: { write() {} } } } } }),
        __spotifyplus_elevated__: {
            listInstalledExtensions: () => [],
            uninstallExtension() {},
            installExtension(request) {
                installs.push(request);
                return { id: request.manifest.id, version: request.manifest.version };
            },
        },
        fetch: async url => {
            requests.push(url);
            if (url.endsWith('/releases/latest')) return { ok: false, status: 404 };
            if (url.includes('/beautiful-lyrics-spotify-plus/') && url.endsWith('/manifest.json')) return { ok: false, status: 404 };
            if (url.includes('/commits/')) return { ok: true, json: async () => ({ sha: 'pinned' }) };
            if (url.endsWith('/manifest.json')) return { ok: true, json: async () => manifests };
            if (url.includes('/git/trees/')) return { ok: true, json: async () => ({ tree: files.map(path => ({ type: 'blob', path })) }) };
            if (files.some(path => url.endsWith(`/pinned/${path}`))) return { ok: true, arrayBuffer: async () => new ArrayBuffer(1) };
            throw new Error(`Unexpected request: ${url}`);
        },
    };
    const { loadCatalog } = await load('catalog.ts', globals);
    const catalog = await loadCatalog();
    assert.equal(catalog.incomplete, true);
    assert.deepEqual(Array.from(catalog.extensions, extension => extension.id), ['first', 'second']);
    for (const extension of catalog.extensions) {
        assert.equal(extension.repository.name, 'spotifyplus-extensions');
        assert.equal(extension.repository.owner, 'LeNerd24');
        assert.equal(extension.main, `${extension.id}/index.js`);
    }
    assert.equal(requests.filter(url => url.endsWith('/releases/latest')).length, 1);

    const { installMarketplaceExtension } = await load('install-extension.ts', globals);
    const installed = await installMarketplaceExtension(catalog.extensions[1]);
    assert.equal(installed.id, 'second');
    assert.equal(installs.length, 1);
    assert.equal(installs[0].manifest.id, 'second');
    assert.equal(installs[0].manifest.version, '2.0');
    assert.deepEqual(Array.from(installs[0].files, file => file.path).sort(), ['second/assets/icon.png', 'second/index.js']);
    assert.ok(requests.includes('https://raw.githubusercontent.com/LeNerd24/spotifyplus-extensions/pinned/manifest.json'));
    assert.ok(!requests.some(url => url.includes('/pinned/first/')));
});

test('installed page places available updates before other installed extensions and refreshes after updating', async () => {
    let installed = [{ id: 'old', name: 'Old', version: '1.0' }, { id: 'current', name: 'Current', version: '2.0' }];
    const jsx = (type, props) => ({ type, props });
    const { default: InstalledPage } = await load('installed-page.tsx', {
        require: name => {
            if (name === 'react') return {
                useState: value => [Array.isArray(value) ? installed : value, () => {}],
                useMemo: compute => compute(), useEffect: () => {},
            };
            if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx };
            if (name === 'spotifyplus') return { SpotifyPlus: { Assets: { image: path => path } } };
            if (name === 'spotifyplus/react') return { View: 'View', Text: 'Text', ScrollView: 'ScrollView', Image: 'Image', Pressable: 'Pressable' };
            if (name === 'spotifyplus/react/reanimated') return {};
            throw new Error(`Unexpected dependency ${name}`);
        },
    });
    const repository = { owner: 'owner', name: 'repo', branch: 'main' };
    const extensions = installed.map(item => ({ ...item, version: '2.0', repository }));
    let updateState = { checking: false, updates: [{ id: 'old', name: 'Old', installedVersion: '1.0', availableVersion: '2.0', repository }], failed: [], unknownSource: [] };
    const render = () => InstalledPage({ extensions, updateState, onCheckUpdates() {}, onInstalledChanged() {}, onSelectExtension() {} });
    const nodes = root => {
        const result = [];
        const visit = node => {
            if (Array.isArray(node)) return node.forEach(visit);
            if (!node || typeof node !== 'object') return;
            result.push(node);
            visit(node.props?.children);
        };
        visit(root);
        return result;
    };
    let rendered = nodes(render());
    assert.ok(rendered.some(node => Array.isArray(node.props.children) && node.props.children.join('') === 'Updates (1)'));
    assert.deepEqual(rendered.filter(node => node.props.installed).map(node => node.props.installed.id), ['old', 'current']);
    assert.equal(rendered.find(node => node.props.installed?.id === 'old').props.update.availableVersion, '2.0');
    updateState = { ...updateState, updates: [] };
    rendered = nodes(render());
    assert.ok(rendered.some(node => node.props.children === 'No updates found.'));
    assert.ok(!rendered.some(node => Array.isArray(node.props.children) && node.props.children.join('') === 'Updates (1)'));
});

test('installer reinstalls the same version and records the source repository', async () => {
    const installs = [];
    const repository = { owner: 'LeNerd24', name: 'spotifyplus-extensions', branch: 'master' };
    const { installMarketplaceExtension } = await load('install-extension.ts', {
        require: () => ({ SpotifyPlus: {} }),
        __spotifyplus_elevated__: {
            listInstalledExtensions: () => [{ id: 'test', version: '1.0' }],
            uninstallExtension() {},
            installExtension(request) { installs.push(request); return { id: 'test', version: '1.0' }; },
        },
        fetch: async url => {
            if (url.includes('/commits/')) return { ok: true, json: async () => ({ sha: 'commit' }) };
            if (url.endsWith('/manifest.json')) return { ok: true, json: async () => ({ id: 'test', name: 'Test', description: '', version: '1.0', api: 2, main: 'index.js' }) };
            if (url.includes('/git/trees/')) return { ok: true, json: async () => ({ tree: [{ type: 'blob', path: 'index.js' }] }) };
            if (url.endsWith('/commit/index.js')) return { ok: true, arrayBuffer: async () => new ArrayBuffer(1) };
            throw new Error(`Unexpected request: ${url}`);
        },
    });
    await installMarketplaceExtension({ id: 'test', repository });
    assert.equal(installs.length, 1);
    assert.deepEqual({ ...installs[0].source }, repository);
});
