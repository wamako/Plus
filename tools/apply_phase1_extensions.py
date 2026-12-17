#!/usr/bin/env python3
"""Apply Phase 1 changes after upstream and Wave 2 source preparation."""
import json
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[1]
PATCH = ROOT / 'tools/backports/phase1/api2-phase1.patch'
MARKER = 'PHASE_1_EXTENSION_MANAGEMENT_PATCH'
RUNTIME_FILES = (
    'app/src/main/assets/nodejs-src/**',
    'app/src/main/java/com/lenerd/spotifyplus/module/scripting/ScriptManager.java',
)
SETTINGS_FILE = 'scripts/settings/src/backup-page.tsx'
MARKETPLACE_FILES = 'scripts/marketplace/**'


def replace_once(text: str, old: str, new: str, label: str) -> str:
    if new in text:
        return text
    if old not in text:
        raise RuntimeError(f'Pinned API-2 source shape changed: {label}')
    return text.replace(old, new, 1)


def apply_search_and_test_fixes(source: pathlib.Path) -> None:
    search = source / 'scripts/marketplace/src/search.tsx'
    text = search.read_text(encoding='utf-8')
    if 'filterMarketplaceExtensions' not in text:
        old = '''    const searchQuery = query.trim().toLocaleLowerCase();
    const extensions = searchQuery ? extensionList.filter(extension => [extension.name, extension.description, ...(extension.tags ?? []), ...(extension.authors ?? []).map(author => author.name)]
        .some(value => value.toLocaleLowerCase().includes(searchQuery))) : [];'''
        new = '''    const extensions = filterMarketplaceExtensions(extensionList, query);'''
        text = replace_once(text, old, new, 'Marketplace search filter')
        helper = '''const normalizeSearchValue = (value: unknown): string => typeof value === 'string'
    ? value.normalize('NFKD').toLowerCase().replace(/[\\u0300-\\u036f]/g, '').replace(/\\s+/g, ' ').trim()
    : '';

/** Filters marketplace metadata without depending on the device's active language locale. */
export const filterMarketplaceExtensions = (extensionList: MarketplaceExtension[], query: string): MarketplaceExtension[] => {
    const searchQuery = normalizeSearchValue(query);
    if (!searchQuery) return [];

    return extensionList.filter((extension) => {
        const searchableValues = [
            extension.id,
            extension.name,
            extension.description,
            ...(extension.tags ?? []),
            ...(extension.authors ?? []).map((author) => author.name),
            extension.repository?.owner,
            extension.repository?.name,
        ];
        return searchableValues.some((value) => normalizeSearchValue(value).includes(searchQuery));
    });
};

'''
        anchor = 'const SearchPage = ({ onSelectExtension, extensionList }: SearchPageProps) => {'
        if anchor not in text:
            raise RuntimeError('Pinned API-2 source shape changed: Marketplace search component')
        text = text.replace(anchor, helper + anchor, 1)
        search.write_text(text, encoding='utf-8')

    text = search.read_text(encoding='utf-8')
    text = replace_once(text,
        '    extensionList: MarketplaceExtension[];\n}',
        '    extensionList: MarketplaceExtension[];\n    loading: boolean;\n    error: string | null;\n    onRetry: () => void;\n}',
        'Marketplace search catalog state props')
    text = replace_once(text,
        'const SearchPage = ({ onSelectExtension, extensionList }: SearchPageProps) => {',
        'export const SearchPage = ({ onSelectExtension, extensionList, loading, error, onRetry }: SearchPageProps) => {',
        'Marketplace SearchPage catalog state')
    text = replace_once(text,
        '                    loading={false}\n                    onSelectExtension={onSelectExtension}',
        '                    loading={loading}\n                    error={error}\n                    onRetry={onRetry}\n                    onSelectExtension={onSelectExtension}',
        'Marketplace search loading state')
    text = replace_once(text,
        '                <>\n                    <View>\n                        <View style={{ flexDirection: \'row\', justifyContent: \'space-between\', alignItems: \'flex-end\', marginBottom: 16 }}>',
        '''                <>
                    {(loading || error || extensionList.length === 0) && <View style={{ padding: 16, marginBottom: 20, borderRadius: 14, backgroundColor: Colors.surfaceContainer }}>
                        <Text textColor={Colors.onSurfaceVariant}>
                            {loading ? 'Loading marketplace extensions…' : error ? 'Some extensions could not be loaded.' : 'No extensions are currently available.'}
                        </Text>
                        {!loading && <Pressable onPress={onRetry} style={{ paddingTop: 12 }}><Text textColor={Colors.primary} fontWeight='bold'>Try again</Text></Pressable>}
                    </View>}
                    <View>
                        <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'flex-end', marginBottom: 16 }}>''',
        'Marketplace empty catalog state')
    text = replace_once(text,
        '    loading: boolean;\n    onSelectExtension: (extension: MarketplaceExtension) => void;\n}\n\nconst SearchResults = ({ query, extensions, loading, onSelectExtension }: SearchResultsProps) => {\n    if (loading) {',
        '    loading: boolean;\n    error: string | null;\n    onRetry: () => void;\n    onSelectExtension: (extension: MarketplaceExtension) => void;\n}\n\nconst SearchResults = ({ query, extensions, loading, error, onRetry, onSelectExtension }: SearchResultsProps) => {\n    if (loading && extensions.length === 0) {',
        'Marketplace results catalog state')
    text = replace_once(text,
        '    if (extensions.length === 0) {\n        return (\n            <View style={{ minHeight: 280, paddingHorizontal: 24, alignItems: \'center\', justifyContent: \'center\' }}>',
        '''    if (error && extensions.length === 0) {
        return (
            <View style={{ minHeight: 280, paddingHorizontal: 24, alignItems: 'center', justifyContent: 'center' }}>
                <Text textColor={Colors.onSurface} fontSize={20} fontWeight='bold' style={{ textAlign: 'center' }}>Marketplace sources unavailable</Text>
                <Text textColor={Colors.onSurfaceVariant} fontSize={14} style={{ marginTop: 8, lineHeight: 20, textAlign: 'center' }}>{error}</Text>
                <Pressable onPress={onRetry} style={{ paddingTop: 16 }}><Text textColor={Colors.primary} fontWeight='bold'>Try again</Text></Pressable>
            </View>
        );
    }

    if (extensions.length === 0) {
        return (
            <View style={{ minHeight: 280, paddingHorizontal: 24, alignItems: 'center', justifyContent: 'center' }}>''',
        'Marketplace search source error state')
    text = replace_once(text,
        '    return (\n        <View>\n            <View style={{ marginBottom: 16 }}>\n                <Text textColor={Colors.onSurface} fontSize={20} fontWeight=\'bold\'>\n                    Results for',
        '''    return (
        <View>
            {error && <View style={{ padding: 12, marginBottom: 16, borderRadius: 12, backgroundColor: Colors.surfaceContainer }}>
                <Text textColor={Colors.onSurfaceVariant}>{error}</Text>
                <Pressable onPress={onRetry} style={{ paddingTop: 8 }}><Text textColor={Colors.primary} fontWeight='bold'>Try again</Text></Pressable>
            </View>}
            <View style={{ marginBottom: 16 }}>
                <Text textColor={Colors.onSurface} fontSize={20} fontWeight='bold'>
                    Results for''',
        'Marketplace partial catalog search warning')
    if 'export const SearchPage' not in text:
        text = text.replace('const SearchPage = (', 'export const SearchPage = (', 1)
    search.write_text(text, encoding='utf-8')

    metadata = source / 'scripts/marketplace/src/fetch-metadata.ts'
    text = metadata.read_text(encoding='utf-8')
    if 'onFailure?: (reason: string) => void' not in text:
        text = replace_once(text,
            'license: string, fresh = false) {',
            'license: string, fresh = false, requireManifest = false) {',
            'required Marketplace source manifest parameter')
        text = replace_once(text,
            'res.status === 404 ? [] : res.ok === false ? null : res.json()',
            'res.status === 404 ? (requireManifest ? null : []) : res.ok === false ? null : res.json()',
            'missing required Marketplace manifest handling')
    metadata.write_text(text, encoding='utf-8')

    catalog = source / 'scripts/marketplace/src/catalog.ts'
    text = catalog.read_text(encoding='utf-8')
    if 'failures: { repository: string; reason: string }[];' not in text:
        text = replace_once(text,
            "fetchManifest(repository.owner, repository.name, repository.branch, 0, 'See repository', true)",
            "fetchManifest(repository.owner, repository.name, repository.branch, 0, 'See repository', true, true)",
            'required curated Marketplace manifest')
    catalog.write_text(text, encoding='utf-8')

    app = source / 'scripts/marketplace/src/app.tsx'
    text = app.read_text(encoding='utf-8')
    text = replace_once(text,
        '<SearchPage onSelectExtension={setSelectedExtension} extensionList={extensions} />',
        '<SearchPage onSelectExtension={setSelectedExtension} extensionList={extensions} loading={loading} error={checkError} onRetry={() => void checkCatalog(true)} />',
        'Marketplace SearchPage catalog state binding')
    app.write_text(text, encoding='utf-8')

    tests = source / 'app/src/main/assets/nodejs-src/tools/tests'
    tests.mkdir(parents=True, exist_ok=True)
    search_test = tests / 'marketplace-search.test.mjs'
    template = ROOT / 'tools/backports/phase1/marketplace-search.test.mjs'
    if not search_test.exists() or search_test.read_bytes() != template.read_bytes():
        search_test.write_bytes(template.read_bytes())

    catalog_test = tests / 'marketplace-catalog.test.mjs'
    template = ROOT / 'tools/backports/phase1/marketplace-catalog.test.mjs'
    if not catalog_test.exists() or catalog_test.read_bytes() != template.read_bytes():
        catalog_test.write_bytes(template.read_bytes())

    updates_test = tests / 'marketplace-updates.test.mjs'
    template = ROOT / 'tools/backports/phase1/marketplace-updates.test.mjs'
    if not updates_test.exists() or updates_test.read_bytes() != template.read_bytes():
        updates_test.write_bytes(template.read_bytes())

    markdown_test = tests / 'marketplace-markdown.test.mjs'
    text = markdown_test.read_text(encoding='utf-8')
    text = replace_once(text,
        "changelog: ['# Old inline body', 'notes/CHANGELOG.md', undefined][index],",
        "changelog: ['# Inline notes', undefined, undefined][index],",
        'Marketplace manifest changelog contract fixture')
    text = replace_once(text,
        """    for (const entry of entries) {
        assert.equal(entry.changelog, body);
        assert.equal(entry.changelogBaseUrl, 'https://raw.githubusercontent.com/owner/repo/v1.2.3/');
    }""",
        """    for (const [index, entry] of entries.entries()) {
        assert.equal(entry.changelog, index === 0 ? '# Inline notes' : body);
        assert.equal(entry.changelogBaseUrl, index === 0
            ? 'https://raw.githubusercontent.com/owner/repo/release/'
            : 'https://raw.githubusercontent.com/owner/repo/v1.2.3/');
    }""",
        'Marketplace inline and release changelog precedence assertion')
    text = replace_once(text,
        "assert.equal(JSON.parse(cached).schemaVersion, 7);",
        "assert.equal(JSON.parse(cached).schemaVersion, 8);",
        'Marketplace cache schema assertion')
    text = replace_once(text,
        "api: 2, main: 'index.js', changelog: 'CHANGELOG.md' })",
        "api: 2, main: 'index.js', changelog: undefined })",
        'Marketplace absent changelog fixture')
    markdown_test.write_text(text, encoding='utf-8')

    scheduler_test = tests / 'runtime-scheduler.test.mjs'
    text = scheduler_test.read_text(encoding='utf-8')
    if 'getHostVersion:' not in text:
        text = replace_once(text,
            'const runtime = { registry, ui: { forExtension() { return {}; } }, platformData: {}, session: {},',
            "const runtime = { registry, ui: { forExtension() { return {}; } }, getHostVersion: () => '9.2.0-test', platformData: {}, session: {},",
            'runtime scheduler test host version')
    if 'verifyInstalledExtensionIntegrity:' not in text:
        text = replace_once(text,
            "getHostVersion: () => '9.2.0-test', platformData: {}, session: {},",
            "getHostVersion: () => '9.2.0-test', verifyInstalledExtensionIntegrity: () => 'unverified', platformData: {}, session: {},",
            'runtime scheduler test integrity fixture')
        scheduler_test.write_text(text, encoding='utf-8')

    api_test = tests / 'spotify-api.test.mjs'
    text = api_test.read_text(encoding='utf-8')
    if 'const createApiFactory = runtime =>' not in text:
        text = text.replace('new ScriptApiFactory(runtime, logger)', 'createApiFactory(runtime)')
        text = replace_once(text, "const logger = { child() { return this; }, info() {}, error() {}, warn() {} };",
            "const logger = { child() { return this; }, info() {}, error() {}, warn() {} };\nconst createApiFactory = runtime => {\n    runtime.getHostVersion = () => '9.2.0-test';\n    return new ScriptApiFactory(runtime, logger);\n};",
            'Spotify API test host version')
        api_test.write_text(text, encoding='utf-8')
    if 'new ScriptApiFactory({' in text:
        text = replace_once(text,
            'new ScriptApiFactory({ registry: new ScriptRegistry(logger), ui,',
            'createApiFactory({ registry: new ScriptRegistry(logger), ui,',
            'Spotify API unavailable-call test host version')
        api_test.write_text(text, encoding='utf-8')

    advertisement = tests / 'api2-advertisement.test.mjs'
    text = advertisement.read_text(encoding='utf-8')
    if 'assertSupportedScriptApi' not in text:
        text = replace_once(text,
            "import { CURRENT_SCRIPT_API, parseManifest } from '../../../nodejs/loader/script-manifest.js';",
            "import { CURRENT_SCRIPT_API, parseManifest, assertSupportedScriptApi } from '../../../nodejs/loader/script-manifest.js';",
            'API advertisement loader import')
        text = replace_once(text,
            "const manifest = n => ({ id: 'fixture', name: 'Fixture', main: 'index.js', version: '1.0.0', api: n });",
            "const manifest = n => ({ id: 'fixture', name: 'Fixture', main: 'index.js', version: '1.0.0', api: n, integrity: { algorithm: 'sha256', files: { 'index.js': '0'.repeat(64) } } });",
            'API advertisement manifest fixture')
        text = replace_once(text,
            "    assert.throws(() => parseManifest(manifest(3)), /Unsupported manifest.api/);",
            "    const futureManifest = parseManifest(manifest(3));\n    assert.throws(() => assertSupportedScriptApi(futureManifest), /supports API 1 compatibility bundles and transformed API 2 bundles/);",
            'future API loader assertion')
        advertisement.write_text(text, encoding='utf-8')
    if "getHostVersion: () => '9.2.0-test'" not in text:
        text = replace_once(text,
            "const runtime = { registry: new ScriptRegistry(logger), ui: { forExtension() { return {}; } },\n    platformData: { clientVersion: '9.1.94.1929' }, session: {} };",
            "const runtime = { registry: new ScriptRegistry(logger), ui: { forExtension() { return {}; } },\n    getHostVersion: () => '9.2.0-test', platformData: { clientVersion: '9.1.94.1929' }, session: {} };",
            'API advertisement test host version')
        advertisement.write_text(text, encoding='utf-8')

    runtime_package = source / 'app/src/main/assets/nodejs-src/package.json'
    package = json.loads(runtime_package.read_text(encoding='utf-8'))
    scripts = package.setdefault('scripts', {})
    scripts['test'] = re.sub(r'tools/tests/hot-reload-upload\.test\.mjs', 'tools/tests/native-hot-reload.test.mjs', scripts.get('test', ''))
    scripts['test'] = re.sub(r'tools/tests/script-scheduler\.test\.mjs', 'tools/tests/runtime-scheduler.test.mjs', scripts['test'])
    scripts['test'] = re.sub(r'tools/tests/native-extension-runtime\.test\.mjs', 'tools/tests/native-apk.test.mjs', scripts['test'])
    if 'tools/tests/api2-advertisement.test.mjs' not in scripts['test']:
        scripts['test'] += ' tools/tests/api2-advertisement.test.mjs'
    if 'tools/tests/marketplace-search.test.mjs' not in scripts['test']:
        scripts['test'] += ' tools/tests/marketplace-search.test.mjs'
    if 'tools/tests/marketplace-catalog.test.mjs' not in scripts['test']:
        scripts['test'] += ' tools/tests/marketplace-catalog.test.mjs'
    scripts['test:scheduler'] = 'node --test tools/tests/runtime-scheduler.test.mjs'
    scripts['test:native'] = 'node --test tools/tests/native-apk.test.mjs tools/tests/native-hot-reload.test.mjs'
    runtime_package.write_text(json.dumps(package, indent=4, ensure_ascii=False) + '\n', encoding='utf-8')

    marketplace_package = source / 'scripts/marketplace/package.json'
    package = json.loads(marketplace_package.read_text(encoding='utf-8'))
    package['scripts']['test'] = re.sub(r'\s+', ' ', package['scripts']['test']).strip()
    search_test_reference = '../../app/src/main/assets/nodejs-src/tools/tests/marketplace-search.test.mjs'
    package['scripts']['test'] = ' '.join(part for part in package['scripts']['test'].split() if part != search_test_reference)
    package['scripts']['test'] += f' {search_test_reference}'
    catalog_test_reference = '../../app/src/main/assets/nodejs-src/tools/tests/marketplace-catalog.test.mjs'
    if catalog_test_reference not in package['scripts']['test']:
        package['scripts']['test'] += f' {catalog_test_reference}'
    marketplace_package.write_text(json.dumps(package, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')

    settings_tests = source / 'scripts/settings/tests'
    settings_tests.mkdir(parents=True, exist_ok=True)
    settings_test = settings_tests / 'backup-page.test.mjs'
    template = ROOT / 'tools/backports/phase1/settings-backup.test.mjs'
    if not settings_test.exists() or settings_test.read_bytes() != template.read_bytes():
        settings_test.write_bytes(template.read_bytes())
    settings_package = source / 'scripts/settings/package.json'
    package = json.loads(settings_package.read_text(encoding='utf-8'))
    package.setdefault('scripts', {})['test'] = 'node --test tests/backup-page.test.mjs'
    settings_package.write_text(json.dumps(package, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')


def apply_patch(source: pathlib.Path, includes: tuple[str, ...]) -> None:
    try:
        source_from_root = source.relative_to(ROOT.resolve()).as_posix()
    except ValueError:
        command = ['git', 'apply', '--ignore-space-change', '-p1']
        cwd = source
    else:
        command = ['git', 'apply', '--ignore-space-change', '-p1', f'--directory={source_from_root}']
        cwd = ROOT
        includes = tuple(f'{source_from_root}/{pattern}' for pattern in includes)
    command.extend(f'--include={pattern}' for pattern in includes)
    command.append(str(PATCH))
    subprocess.run(command, cwd=cwd, check=True)


def apply_marketplace_failure_diagnostics(source: pathlib.Path) -> None:
    metadata = source / 'scripts/marketplace/src/fetch-metadata.ts'
    text = metadata.read_text(encoding='utf-8')
    text = replace_once(text,
        'license: string, fresh = false, requireManifest = false) {',
        'license: string, fresh = false, requireManifest = false, onFailure?: (reason: string) => void) {',
        'Marketplace safe failure callback')
    text = replace_once(text,
        'export async function fetchManifest(user: string, repo: string, branch: string, starCount: number, license: string, fresh = false, requireManifest = false, onFailure?: (reason: string) => void) {\n    try {',
        "export async function fetchManifest(user: string, repo: string, branch: string, starCount: number, license: string, fresh = false, requireManifest = false, onFailure?: (reason: string) => void) {\n    const fail = (reason: string) => {\n        onFailure?.(reason);\n        return null;\n    };\n\n    try {",
        'Marketplace safe failure callback helper')
    single_line_fetch = (
        "        const response = await fetch(url).then((res) => res.status === 404 ? (requireManifest ? null : []) : res.ok === false ? null : res.json()).catch(() => null);\n"
        "        if (!response) return null;\n"
        "        const manifests = Array.isArray(response) ? response : [response];"
    )
    multiline_fetch = """        const response = await fetch(url).then((res) => {
            return res.status === 404 ? (requireManifest ? null : []) : res.ok === false ? null : res.json();
        }).catch(() => null);
        if (!response) return null;
        const manifests = Array.isArray(response) ? response : [response];"""
    new_fetch = """        let manifestResponse: Response;
        try {
            manifestResponse = await fetch(url);
        } catch {
            return fail('network request failed');
        }
        if (manifestResponse.status === 404) return requireManifest ? fail('HTTP 404') : [];
        if (manifestResponse.ok === false) {
            const status = Number.isFinite(manifestResponse.status) ? manifestResponse.status : 0;
            return fail(status > 0 ? `HTTP ${status}` : 'unsuccessful HTTP response');
        }

        let response: unknown;
        try {
            response = await manifestResponse.json();
        } catch {
            return fail('invalid JSON');
        }
        if (response === null || response === undefined) return fail('empty response');
        const manifests = Array.isArray(response) ? response : [response];"""
    fetch_old = single_line_fetch if single_line_fetch in text else multiline_fetch
    text = replace_once(text,
        fetch_old,
        new_fetch,
        'Marketplace manifest failure classification')
    text = replace_once(text,
        """        const parsedManifests = manifests.flatMap((manifest: any) => {
            const parsed = marketplaceManifestSchema.safeParse(manifest);
            if (parsed.success) return [parsed.data];

            console.warn(`Invalid manifest from ${user}/${repo}`, parsed.error);
            return [];
        });""",
        """        let invalidManifestCount = 0;
        const parsedManifests = manifests.flatMap((manifest: any) => {
            const parsed = marketplaceManifestSchema.safeParse(manifest);
            if (parsed.success) return [parsed.data];

            invalidManifestCount++;
            return [];
        });
        if (invalidManifestCount > 0) onFailure?.('invalid manifest schema');
        if (manifests.length > 0 && parsedManifests.length === 0) return null;""",
        'Marketplace invalid manifest diagnostics')
    text = replace_once(text,
        """    } catch (e) {
        console.error(e);
        return null;
    }
}""",
        """    } catch {
        return fail('unexpected Marketplace request error');
    }
}""",
        'Marketplace redacted error handling')
    metadata.write_text(text, encoding='utf-8')

    catalog = source / 'scripts/marketplace/src/catalog.ts'
    text = catalog.read_text(encoding='utf-8')
    text = replace_once(text,
        '    incomplete: boolean;\n}',
        '    incomplete: boolean;\n    failures: { repository: string; reason: string }[];\n}',
        'Marketplace catalog failure type')
    text = replace_once(text,
        """    let incomplete = false;
    for (const repository of CURATED_REPOSITORIES) {
        const manifests = await fetchManifest(repository.owner, repository.name, repository.branch, 0, 'See repository', true, true);
        if (!manifests) incomplete = true;
        for (const extension of manifests ?? []) {
            items.set(extension.id, extension);
        }
    }
    return { extensions: [...items.values()], incomplete };""",
        """    let incomplete = false;
    const failures: CatalogResult['failures'] = [];
    for (const repository of CURATED_REPOSITORIES) {
        const source = `${repository.owner}/${repository.name}`;
        const failuresBeforeRequest = failures.length;
        const manifests = await fetchManifest(repository.owner, repository.name, repository.branch, 0, 'See repository', true, true,
            reason => failures.push({ repository: source, reason }));
        if (!manifests) {
            incomplete = true;
            if (failures.length === failuresBeforeRequest) failures.push({ repository: source, reason: 'source unavailable' });
        }
        for (const extension of manifests ?? []) {
            items.set(extension.id, extension);
        }
    }
    return { extensions: [...items.values()], incomplete: incomplete || failures.length > 0, failures };""",
        'Marketplace catalog failure details')
    catalog.write_text(text, encoding='utf-8')

    app = source / 'scripts/marketplace/src/app.tsx'
    text = app.read_text(encoding='utf-8')
    text = replace_once(text,
        "            if (result.incomplete) setCheckError('Some extensions could not be loaded.');",
        """            if (result.incomplete) {
                const details = result.failures.map(failure => `${failure.repository} (${failure.reason})`).join('; ');
                setCheckError(details ? `Some extensions could not be loaded: ${details}` : 'Some extensions could not be loaded.');
            }""",
        'Marketplace visible safe failure details')
    app.write_text(text, encoding='utf-8')


def apply(source: pathlib.Path) -> None:
    source = source.resolve()
    manifest = source / 'app/src/main/assets/nodejs-src/loader/script-manifest.ts'
    if MARKER not in manifest.read_text(encoding='utf-8'):
        # Wave 2 owns the backup-page source and may already have applied this
        # patch section. Keep the runtime patch independent so a refreshed
        # upstream tree does not reapply or conflict with its UI backport.
        apply_patch(source, RUNTIME_FILES)

    backup_page = source / SETTINGS_FILE
    if 'managedExtensions' not in backup_page.read_text(encoding='utf-8'):
        apply_patch(source, (SETTINGS_FILE,))

    marketplace = source / 'scripts/marketplace/src/fetch-metadata.ts'
    if 'CURATED_REPOSITORIES' not in marketplace.read_text(encoding='utf-8'):
        apply_patch(source, (MARKETPLACE_FILES,))

    text = marketplace.read_text(encoding='utf-8')
    text = replace_once(
        text,
        "{ owner: 'LeNerd46', name: 'spotifyplus-extensions', branch: 'main' },",
        "{ owner: 'LeNerd24', name: 'spotifyplus-extensions', branch: 'master' },",
        'transferred Spotify Plus extension catalog repository',
    )
    text = replace_once(
        text,
        "{ owner: 'LeNerd46', name: 'beautiful-lyrics-spotify-plus', branch: 'main' },",
        "{ owner: 'LeNerd24', name: 'beautiful-lyrics-spotify-plus', branch: 'main' },",
        'transferred Beautiful Lyrics repository',
    )
    marketplace.write_text(text, encoding='utf-8')

    apply_search_and_test_fixes(source)
    apply_marketplace_failure_diagnostics(source)
