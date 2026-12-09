import assert from 'node:assert/strict';
import test from 'node:test';
import vm from 'node:vm';
import { build } from 'esbuild';
import { fileURLToPath } from 'node:url';

const entry = fileURLToPath(new URL('../../../../../../../scripts/marketplace/src/search.tsx', import.meta.url));
const bundle = await build({ entryPoints: [entry], bundle: true, platform: 'node', format: 'cjs', write: false,
    external: ['spotifyplus', 'spotifyplus/*', 'react', 'react/*'] });
const module = { exports: {} };
let queryValue = '';
vm.runInNewContext(bundle.outputFiles[0].text, {
    module,
    exports: module.exports,
    require(name) {
        if (name === 'spotifyplus') return { SpotifyPlus: { Assets: { image: path => path } } };
        if (name === 'react') return { useEffect() {}, useState(value) { return [queryValue || value, next => { queryValue = typeof next === 'function' ? next(queryValue) : next; }]; } };
        if (name === 'react/jsx-runtime') return { jsx: (type, props) => ({ type, props }), jsxs: (type, props) => ({ type, props }) };
        if (name === 'spotifyplus/react') return { Pressable: 'Pressable', ScrollView: 'ScrollView', Text: 'Text', TextInput: 'TextInput', View: 'View', Image: 'Image' };
        throw new Error(`Unexpected external ${name}`);
    },
});

test('Marketplace search matches one-character, case-insensitive, accent-normalized, and metadata queries', () => {
    const { filterMarketplaceExtensions } = module.exports;
    const extensions = [
        { id: 'play-next', name: 'Play Next', description: 'Queue tracks', version: '1', api: 2, main: 'index.js' },
        { id: 'animated-artwork', name: 'Animated Album Artwork', description: 'Replaces Spotify album art', version: '1', api: 2, main: 'index.js' },
        { id: 'accented', name: 'Café', description: 'Tools by Devon', version: '1', api: 2, main: 'index.js' },
        { id: 'quiet', name: 'Quiet Mode', description: 'Simple mode', version: '1', api: 2, main: 'index.js',
            authors: [{ name: 'Møren' }], repository: { owner: 'Lelonio', name: 'modes' } },
    ];

    assert.deepEqual(Array.from(filterMarketplaceExtensions(extensions, 'a'), item => item.id), ['play-next', 'animated-artwork', 'accented']);
    assert.deepEqual(Array.from(filterMarketplaceExtensions(extensions, '  ARTWORK  '), item => item.id), ['animated-artwork']);
    assert.deepEqual(Array.from(filterMarketplaceExtensions(extensions, 'cafe'), item => item.id), ['accented']);
    assert.deepEqual(Array.from(filterMarketplaceExtensions(extensions, 'lELONIO'), item => item.id), ['quiet']);
    assert.deepEqual(Array.from(filterMarketplaceExtensions(extensions, '  '), item => item.id), []);
});

function render(node) {
    if (Array.isArray(node)) return node.map(render);
    if (!node || typeof node !== 'object') return node;
    if (typeof node.type === 'function') return render(node.type(node.props));
    return { ...node, props: { ...node.props, children: render(node.props?.children) } };
}

function textContent(node) {
    if (Array.isArray(node)) return node.map(textContent).join('');
    if (typeof node === 'string' || typeof node === 'number') return String(node);
    if (!node || typeof node !== 'object') return '';
    return textContent(node.props?.children);
}

test('Marketplace search reports loading, source failure, and empty catalog separately from no matches', () => {
    const { SearchPage } = module.exports;
    const props = { onSelectExtension() {}, onRetry() {}, extensionList: [] };

    queryValue = '';
    let page = render(SearchPage({ ...props, loading: true, error: null }));
    assert.match(textContent(page), /Loading marketplace extensions/);
    assert.doesNotMatch(textContent(page), /No results for/);

    queryValue = 'a';
    page = render(SearchPage({ ...props, loading: false, error: 'Some extensions could not be loaded.' }));
    assert.match(textContent(page), /Marketplace sources unavailable/);
    assert.doesNotMatch(textContent(page), /No results for/);

    queryValue = '';
    page = render(SearchPage({ ...props, loading: false, error: null }));
    assert.match(textContent(page), /No extensions are currently available/);

    queryValue = 'unknown';
    const extension = { id: 'play-next', name: 'Play Next', description: 'Queue tracks', version: '1', api: 2, main: 'index.js' };
    page = render(SearchPage({ ...props, extensionList: [extension], loading: false, error: null }));
    assert.match(textContent(page), /No results for “unknown”/);
});
