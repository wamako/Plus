import assert from 'node:assert/strict';
import test from 'node:test';
import vm from 'node:vm';
import { build } from 'esbuild';
import { fileURLToPath } from 'node:url';

const entry = fileURLToPath(new URL('../../../../../../../scripts/marketplace/src/fetch-metadata.ts', import.meta.url));
const bundle = await build({ entryPoints: [entry], bundle: true, platform: 'node', format: 'cjs', write: false, external: ['spotifyplus'] });

const loadWithFetch = (fetch) => {
    const module = { exports: {} };
    vm.runInNewContext(bundle.outputFiles[0].text, {
        module,
        exports: module.exports,
        console: { warn() {}, error() {} },
        require: () => ({ SpotifyPlus: { Platform: { Storage: { Cache: { read: () => null, write() {} } } } } }),
        fetch,
    });
    return module.exports;
};

test('curated Marketplace source refs match the published repositories', async () => {
    const requests = [];
    const { CURATED_REPOSITORIES, fetchManifest } = loadWithFetch(async url => {
        requests.push(url);
        return { status: 200, ok: true, json: async () => [] };
    });

    for (const repository of CURATED_REPOSITORIES) {
        await fetchManifest(repository.owner, repository.name, repository.branch, 0, 'See repository', true, true);
    }

    assert.deepEqual(requests, [
        'https://raw.githubusercontent.com/LeNerd24/spotifyplus-extensions/master/manifest.json',
        'https://raw.githubusercontent.com/LeNerd24/beautiful-lyrics-spotify-plus/main/manifest.json',
    ]);
});

test('curated Marketplace repositories treat missing manifests as unavailable sources', async () => {
    const { fetchManifest } = loadWithFetch(async () => ({ status: 404, ok: false }));

    assert.equal(await fetchManifest('owner', 'repo', 'main', 0, 'See repository', true, true), null,
        'a curated source without its required manifest must mark the catalog incomplete');
    assert.deepEqual(Array.from(await fetchManifest('owner', 'repo', 'main', 0, 'See repository', true, false)), [],
        'optional repository lookups may still treat a missing manifest as an empty repository');
});

test('curated Marketplace repository HTTP errors stay unavailable', async () => {
    const failures = [];
    const { fetchManifest } = loadWithFetch(async () => ({ status: 503, ok: false }));
    assert.equal(await fetchManifest('owner', 'repo', 'main', 0, 'See repository', true, true, reason => failures.push(reason)), null);
    assert.deepEqual(failures, ['HTTP 503']);
});

test('Marketplace fetch diagnostics describe network failures without exposing exception details', async () => {
    const failures = [];
    const { fetchManifest } = loadWithFetch(async () => { throw new Error('sensitive transport detail'); });
    assert.equal(await fetchManifest('owner', 'repo', 'main', 0, 'See repository', true, true, reason => failures.push(reason)), null);
    assert.deepEqual(failures, ['network request failed']);
    assert.equal(failures.join(' ').includes('sensitive'), false);
});

test('Marketplace fetch diagnostics distinguish invalid JSON', async () => {
    const failures = [];
    const { fetchManifest } = loadWithFetch(async () => ({ status: 200, ok: true, json: async () => { throw new Error('invalid'); } }));
    assert.equal(await fetchManifest('owner', 'repo', 'main', 0, 'See repository', true, true, reason => failures.push(reason)), null);
    assert.deepEqual(failures, ['invalid JSON']);
});
