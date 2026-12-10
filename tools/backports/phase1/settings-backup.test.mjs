import assert from 'node:assert/strict';
import test from 'node:test';
import vm from 'node:vm';
import { build } from 'esbuild';
import { fileURLToPath } from 'node:url';

const entry = fileURLToPath(new URL('../src/backup-page.tsx', import.meta.url));
const bundle = await build({ entryPoints: [entry], bundle: true, platform: 'node', format: 'cjs', write: false,
    external: ['spotifyplus', 'spotifyplus/react', 'react', 'react/jsx-runtime'] });
const state = {
    stats: { ok: true, prefStores: 2, totalKeys: 4, hasTheme: true, managedExtensions: 1 },
    lastResult: { sequence: 0, ok: true, action: 'idle', message: '' },
    pendingPreview: null,
};
const exportPayload = {
    format: 'spotifyplus-backup-v1',
    moduleVersion: '0.10.0-test',
    exportedAt: '2026-11-16T12:00:00.000Z',
    sharedPrefs: { module: { theme: 'dark', enabled: true }, 'extension:local-suite': { rating: 8, bookmark: true } },
    theme: { mode: 'dark' },
    extensionManagement: { 'playlist-plus': { enabled: true } },
};
const calls = [];
const storageReads = [];
let clipboard = '';
let shareOpened = false;
const diagnosticReport = {
    text: 'Spotify Plus diagnostics\nCompatibility: partial\n[REDACTED]',
    utf8Bytes: 58,
    maxUtf8Bytes: 190 * 1024,
    restorableBackup: false,
};
const SpotifyPlus = { Platform: {
    Storage: {
        get(key) {
            storageReads.push(key);
            if (key === '@backup/stats') return state.stats;
            if (key === '@backup/last-result') return state.lastResult;
            if (key === '@backup/export-json') return exportPayload;
            if (key === '@backup/pending-preview') return state.pendingPreview;
            if (key === '@backup/diagnostic-preview') return diagnosticReport;
            throw new Error(`Unexpected storage read ${key}`);
        },
        set(key, value) {
            calls.push([key, value]);
            if (key === '@backup/import-json') {
                assert.equal(value, clipboard, 'restore must submit the exact previewed clipboard payload');
                state.lastResult = { sequence: state.lastResult.sequence + 1, ok: true, action: 'import-json', message: 'Restored 2 preference stores and 4 keys; theme restored.' };
            } else if (key === '@backup/pick-file') {
                state.pendingPreview = { token: 'file-preview-1', source: 'file', fileName: 'settings.json', exportedAt: 1794820800000, spotifyVersion: '9.2.0.2053', moduleVersion: '0.10.0-test', prefStores: 2, totalKeys: 4, hasTheme: true, managedExtensions: 1 };
                state.lastResult = { sequence: state.lastResult.sequence + 1, ok: true, action: 'pick-file-launched', message: 'Opened picker' };
            } else if (key === '@backup/confirm-pending') {
                assert.equal(value?.token, 'file-preview-1');
                assert.ok(state.pendingPreview);
                state.pendingPreview = null;
                state.lastResult = { sequence: state.lastResult.sequence + 1, ok: true, action: 'file-restore', message: 'Restored 2 preference stores and 4 keys; theme restored.' };
            } else if (key === '@backup/cancel-pending') {
                state.pendingPreview = null;
                state.lastResult = { sequence: state.lastResult.sequence + 1, ok: true, action: 'cancel-preview', message: 'Backup preview cancelled; no settings were changed.' };
            } else if (key === '@backup/share-diagnostics') {
                shareOpened = true;
                state.lastResult = { sequence: state.lastResult.sequence + 1, ok: true, action: 'share-diagnostics', message: 'Android share sheet opened. Choose a destination or cancel.' };
            } else {
                throw new Error('Unexpected storage write ' + key);
            }
        },
    },
    Clipboard: {
        readText() { return clipboard; },
        writeText(value) { clipboard = value; },
    },
} };

const hookState = [];
let hookCursor = 0;
const React = {
    useState(initial) {
        const index = hookCursor++;
        if (!(index in hookState)) hookState[index] = typeof initial === 'function' ? initial() : initial;
        return [hookState[index], value => { hookState[index] = typeof value === 'function' ? value(hookState[index]) : value; }];
    },
    useRef(initial) {
        const index = hookCursor++;
        if (!(index in hookState)) hookState[index] = { current: initial };
        return hookState[index];
    },
    useEffect() { hookCursor++; },
};
const jsx = (type, props) => ({ type, props });
const module = { exports: {} };
vm.runInNewContext(bundle.outputFiles[0].text, {
    module,
    exports: module.exports,
    require(name) {
        if (name === 'spotifyplus') return { SpotifyPlus };
        if (name === 'spotifyplus/react') return { Pressable: 'Pressable', ScrollView: 'ScrollView', Text: 'Text', View: 'View' };
        if (name === 'react') return React;
        if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx };
        throw new Error(`Unexpected external ${name}`);
    },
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

function buttons(node, result = []) {
    if (Array.isArray(node)) node.forEach(child => buttons(child, result));
    else if (node && typeof node === 'object') {
        if (node.type === 'Pressable') result.push(node);
        buttons(node.props?.children, result);
    }
    return result;
}

function renderPage() {
    hookCursor = 0;
    return render(module.exports.BackupPage());
}

function press(tree, title) {
    const button = buttons(tree).find(item => textContent(item).includes(title));
    assert.ok(button, `expected button: ${title}`);
    button.props.onPress();
}

test('backup screen copies, previews, and restores the same clipboard payload without file or shared-storage flows', () => {
    let tree = renderPage();
    assert.match(textContent(tree), /2 preference stores · 4 keys · Theme included · 1 extension controls/);

    press(tree, 'Copy backup JSON to clipboard');
    const expectedClipboard = JSON.stringify(exportPayload, null, 2);
    assert.equal(clipboard, expectedClipboard);
    tree = renderPage();
    assert.match(textContent(tree), /Copied full backup JSON/);

    press(tree, 'Preview clipboard backup');
    tree = renderPage();
    const previewText = textContent(tree);
    assert.match(previewText, /Clipboard Backup Verified/);
    assert.match(previewText, /Module build: 0\.10\.0-test/);
    assert.match(previewText, /Stores: 2 \(4 keys\)/);
    assert.match(previewText, /Custom theme: Yes/);
    assert.match(previewText, /Extension controls: 1/);

    press(tree, 'Confirm restore from clipboard');
    tree = renderPage();
    assert.equal(calls.length, 1);
    assert.equal(calls[0][0], '@backup/import-json');
    assert.match(textContent(tree), /Restored 2 preference stores and 4 keys; theme restored\./);
    assert.doesNotMatch(textContent(tree), /Clipboard Backup Verified/);
});

test('blocks oversized clipboard exports before writing to Android clipboard', () => {
    exportPayload.sharedPrefs.module.large = 'x'.repeat(3500128);
    calls.length = 0;
    storageReads.length = 0;
    clipboard = '';
    hookState.length = 0;
    hookCursor = 0;

    let tree = renderPage();
    press(tree, 'Copy backup JSON to clipboard');
    tree = renderPage();

    assert.match(textContent(tree), /3\.34 MiB/);
    assert.match(textContent(tree), /too large|limited to/i);
    assert.match(textContent(tree), /Save backup to Downloads/);
    assert.equal(clipboard, '');
    assert.equal(storageReads.includes('@backup/export-json'), true);
    assert.equal(calls.length, 0);
});

test('clipboard size guard counts UTF-8 bytes for non-ASCII backup values', () => {
    exportPayload.sharedPrefs.module.large = '😀'.repeat(131073);
    calls.length = 0;
    storageReads.length = 0;
    clipboard = '';
    hookState.length = 0;
    hookCursor = 0;

    let tree = renderPage();
    press(tree, 'Copy backup JSON to clipboard');
    tree = renderPage();

    assert.match(textContent(tree), /0\.50 MiB/);
    assert.match(textContent(tree), /Android clipboard export is limited/);
    assert.equal(clipboard, '');
    assert.equal(calls.length, 0);
});

test('file restore requires a validated preview and an explicit confirmation', () => {
    calls.length = 0;
    state.lastResult = { sequence: 0, ok: true, action: 'idle', message: '' };
    state.pendingPreview = null;
    hookState.length = 0;
    hookCursor = 0;

    let tree = renderPage();
    press(tree, 'Restore from file picker');
    tree = renderPage();
    assert.match(textContent(tree), /File Backup Verified/);
    assert.match(textContent(tree), /settings\.json/);
    assert.equal(calls.filter(([key]) => key === '@backup/confirm-pending').length, 0);

    press(tree, 'Confirm restore from file');
    tree = renderPage();
    const confirmation = calls.find(([key]) => key === '@backup/confirm-pending');
    assert.equal(confirmation?.[0], '@backup/confirm-pending');
    assert.equal(confirmation?.[1]?.token, 'file-preview-1');
    assert.equal(state.pendingPreview, null);
    assert.match(textContent(tree), /Restored 2 preference stores and 4 keys/);
});

test('cancelling a file preview clears it without restoring settings', () => {
    calls.length = 0;
    state.lastResult = { sequence: 0, ok: true, action: 'idle', message: '' };
    state.pendingPreview = null;
    hookState.length = 0;
    hookCursor = 0;

    let tree = renderPage();
    press(tree, 'Restore from file picker');
    tree = renderPage();
    press(tree, 'Cancel file restore');
    tree = renderPage();
    assert.equal(state.pendingPreview, null);
    assert.equal(calls.some(([key]) => key === '@backup/import-json' || key === '@backup/confirm-pending'), false);
    assert.match(textContent(tree), /preview cancelled/);
});

test('diagnostic report is previewed and shared separately from restorable backups', () => {
    calls.length = 0;
    shareOpened = false;
    hookState.length = 0;
    hookCursor = 0;

    let tree = renderPage();
    press(tree, 'Preview diagnostic report');
    tree = renderPage();
    assert.match(textContent(tree), /Diagnostic Report · Not a Backup/);
    assert.match(textContent(tree), /Spotify Plus diagnostics/);
    assert.doesNotMatch(textContent(tree), /spotifyplus-backup-v1/);

    press(tree, 'Share diagnostic report');
    assert.equal(shareOpened, true);
    assert.equal(calls.at(-1)[0], '@backup/share-diagnostics');
    assert.equal(calls.some(([key]) => key === '@backup/import-json'), false);
});
