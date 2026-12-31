import assert from 'node:assert/strict';
import fs from 'node:fs';
import { createRequire } from 'node:module';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, '..');
const SETTINGS_SRC = path.join(ROOT, 'app/api2-source/scripts/settings/src');
const THEME_PAGE_ENTRY = path.join(SETTINGS_SRC, 'theme-page.tsx');
const ESBUILD_PATH = path.join(ROOT, 'app/api2-source/scripts/settings/node_modules/esbuild');

function loadEsbuild() {
  if (!fs.existsSync(THEME_PAGE_ENTRY) || !fs.existsSync(ESBUILD_PATH)) {
    return null;
  }
  const req = createRequire(import.meta.url);
  return req(ESBUILD_PATH);
}

function createHarness(esbuild, initialSaved) {
  const bundle = esbuild.buildSync({
    entryPoints: [THEME_PAGE_ENTRY],
    bundle: true,
    platform: 'node',
    format: 'cjs',
    write: false,
    external: ['spotifyplus', 'spotifyplus/react', 'spotifyplus/react/animated', 'react', 'react/jsx-runtime'],
  });

  let savedTheme = structuredClone(initialSaved);
  let paletteRef = null;
  const setCalls = [];
  const hookState = [];
  let hookCursor = 0;

  const React = {
    useState(initial) {
      const idx = hookCursor++;
      if (!(idx in hookState)) hookState[idx] = typeof initial === 'function' ? initial() : initial;
      return [
        hookState[idx],
        value => {
          hookState[idx] = typeof value === 'function' ? value(hookState[idx]) : value;
        },
      ];
    },
    useRef(initial) {
      const idx = hookCursor++;
      if (!(idx in hookState)) hookState[idx] = { current: initial };
      return hookState[idx];
    },
    useEffect() {
      hookCursor++;
    },
  };

  const makeAnimated = () => ({
    Value: class {
      constructor(v) { this.value = v; }
      interpolate() { return this.value; }
    },
    timing() { return { start() {} }; },
    View: 'Animated.View',
  });

  const SpotifyPlus = {
    Assets: { image: name => ({ uri: name }) },
    Platform: { Storage: { get: () => null, set: () => {} } },
    Theme: {
      get: () => ({
        supported: true,
        failures: [],
        active: structuredClone(savedTheme),
        saved: structuredClone(savedTheme),
      }),
      set: next => {
        setCalls.push(structuredClone(next));
        savedTheme = structuredClone(next);
        return {
          supported: true,
          failures: [],
          active: structuredClone(savedTheme),
          saved: structuredClone(savedTheme),
        };
      },
    },
  };

  const jsx = (type, props) => ({ type, props: props ?? {} });
  const mod = { exports: {} };
  vm.runInNewContext(bundle.outputFiles[0].text, {
    module: mod,
    exports: mod.exports,
    require(name) {
      if (name === 'spotifyplus') return { SpotifyPlus };
      if (name === 'spotifyplus/react/animated') return makeAnimated();
      if (name === 'spotifyplus/react') {
        return {
          Animated: makeAnimated(),
          BottomSheet: 'BottomSheet',
          ColorPicker: 'ColorPicker',
          Image: 'Image',
          Pressable: 'Pressable',
          ScrollView: 'ScrollView',
          Slider: 'Slider',
          Text: 'Text',
          TextInput: 'TextInput',
          View: 'View',
        };
      }
      if (name === 'react') return React;
      if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx, Fragment: 'Fragment' };
      throw new Error(`Unexpected external ${name}`);
    },
  });

  // Expose live settingsColors mutation helper from the bundled module via re-requiring settings-palette.
  const paletteMod = esbuild.buildSync({
    entryPoints: [path.join(SETTINGS_SRC, 'settings-palette.ts')],
    bundle: true,
    platform: 'node',
    format: 'cjs',
    write: false,
  });
  const pm = { exports: {} };
  vm.runInNewContext(paletteMod.outputFiles[0].text, { module: pm, exports: pm.exports });
  paletteRef = pm.exports;

  function renderNode(node) {
    if (Array.isArray(node)) return node.map(renderNode);
    if (!node || typeof node !== 'object') return node;
    if (typeof node.type === 'function') return renderNode(node.type(node.props));
    return { ...node, props: { ...node.props, children: renderNode(node.props?.children) } };
  }

  function renderPage() {
    hookCursor = 0;
    return renderNode(mod.exports.ThemePage());
  }

  function collect(node, pred, out = []) {
    if (Array.isArray(node)) {
      node.forEach(c => collect(c, pred, out));
    } else if (node && typeof node === 'object') {
      if (pred(node)) out.push(node);
      const ch = typeof node.props?.children === 'function'
        ? node.props.children({ pressed: false, focused: false })
        : node.props?.children;
      collect(ch, pred, out);
    }
    return out;
  }

  function textOf(node) {
    if (Array.isArray(node)) return node.map(textOf).join('');
    if (typeof node === 'string' || typeof node === 'number') return String(node);
    if (!node || typeof node !== 'object') return '';
    const ch = typeof node.props?.children === 'function'
      ? node.props.children({ pressed: false, focused: false })
      : node.props?.children;
    return textOf(ch);
  }

  function allPressables(tree) {
    return collect(tree, n => n.type === 'Pressable');
  }

  function findButton(tree, label) {
    return allPressables(tree).find(p => p.props.accessibilityLabel === label || textOf(p) === label);
  }

  return {
    renderPage,
    collect,
    textOf,
    allPressables,
    findButton,
    setCalls,
    palette: paletteRef,
  };
}

function defaultColors() {
  return {
    background: '#141B1B',
    backgroundHighlight: '#1A2322',
    backgroundPress: '#0E1414',
    surface: '#202B27',
    surfaceHighlight: '#293832',
    surfacePress: '#18211E',
    frame: '#18211F',
    text: '#F5F7F5',
    textSubdued: '#BFCAC5',
    essential: '#FFFFFF',
    essentialSubdued: '#BFCAC5',
    accent: '#1ED760',
    accentHighlight: '#47E680',
    accentPress: '#17A348',
    accentText: '#47E680',
    onAccent: '#0A0C0E',
    decorative: '#40534A',
    negative: '#FF7A88',
    warning: '#FFBD4A',
    positive: '#47E680',
    announcement: '#7CB8FF',
    onArtwork: '#FFFFFF',
  };
}

function assertDualRingContract(btn, palette, contextLabel, containerBg) {
  assert.equal(typeof btn.props.style, 'function', `${contextLabel}: style must be a render function`);
  assert.equal(typeof btn.props.children, 'function', `${contextLabel}: children must be a render function`);

  const states = [
    { pressed: false, focused: false },
    { pressed: false, focused: true },
    { pressed: true, focused: false },
    { pressed: true, focused: true },
  ];
  for (const state of states) {
    const outer = btn.props.style(state);
    const innerTree = btn.props.children(state);
    const innerView = innerTree;
    const textNode = innerView.props.children;

    assert.ok(outer.minHeight >= 48, `${contextLabel} minHeight >= 48`);
    assert.ok(outer.minWidth >= 48, `${contextLabel} minWidth >= 48`);
    assert.equal(outer.borderWidth, 2, `${contextLabel} reserves 2dp outer border`);
    assert.equal(outer.padding, 2, `${contextLabel} reserves 2dp moat padding`);
    assert.equal(innerView.props.style.borderWidth, 2, `${contextLabel} reserves 2dp inner border`);
    assert.equal(outer.maxWidth, '100%', `${contextLabel} outer maxWidth wraps on 320dp`);
    assert.equal(innerView.props.style.maxWidth, '100%', `${contextLabel} inner maxWidth wraps on 320dp`);
    assert.equal(textNode.props.style.flexShrink, 1, `${contextLabel} text shrinks/wraps cleanly`);
    assert.notEqual(textNode.props.numberOfLines, 1, `${contextLabel} must not clamp label to 1 line`);

    const fill = innerView.props.style.backgroundColor;
    const textColor = textNode.props.style.color;
    assert.ok(
      palette.contrastRatio(textColor, fill) >= 4.5,
      `${contextLabel} text contrast >= 4.5 (${textColor} on ${fill})`,
    );
    if (state.focused) {
      assert.ok(
        palette.contrastRatio(outer.borderColor, containerBg) >= 4.5,
        `${contextLabel} focused outerRing contrast >= 4.5 (${outer.borderColor} on ${containerBg})`,
      );
      assert.ok(
        palette.contrastRatio(innerView.props.style.borderColor, fill) >= 4.5,
        `${contextLabel} focused innerRing contrast >= 4.5 (${innerView.props.style.borderColor} on ${fill})`,
      );
    }
  }
}

test('generated theme-page routes all actions through ActionPillButton with dual focus ring and no duplicate Generate stops', t => {
  const esbuild = loadEsbuild();
  if (!esbuild) {
    t.skip('app/api2-source or esbuild not available');
    return;
  }

  const saved = {
    enabled: true,
    autoTheme: true,
    autoThemeStyle: 'neutral',
    autoThemeFade: true,
    seedColor: '#1ED760',
    generatorStyle: 'neutral',
    artworkBlend: 0.18,
    manualOverrides: true,
    overrideSlots: { accent: '#1ED760', onAccent: '#1ED760', surface: '#1A2230' },
    colors: { ...defaultColors(), accent: '#1ED760', onAccent: '#1ED760', surface: '#1A2230' },
  };

  const h = createHarness(esbuild, saved);
  let tree = h.renderPage();

  // Verify zero ExtensionButtonSetting / SmallButton action fallbacks inside generated ThemePage.
  // SmallButton renders borderRadius: 999, no accessibilityLabel, and no reserved borderWidth: 2 focus ring.
  const findSmallActionButtons = root => h.allPressables(root).filter(p => {
    if (p.props.tag === 'plus:card' || p.props.accessibilityLabel !== undefined) return false;
    const style = typeof p.props.style === 'function' ? p.props.style({ pressed: false, focused: true }) : p.props.style;
    return style?.borderRadius === 999 && style?.borderWidth !== 2;
  });
  assert.deepEqual(
    findSmallActionButtons(tree).map(p => h.textOf(p)),
    [],
    'ThemePage must not render SmallButton action controls when collapsed',
  );

  // Auto-theme card headings, description, and Clear pinned overrides button preserved.
  const fullText = h.textOf(tree);
  assert.match(fullText, /Pinned slot overrides active/);
  assert.match(fullText, /Generate from a color/);
  assertDualRingContract(h.findButton(tree, 'Clear pinned overrides'), h.palette, 'Auto Clear pinned overrides', '#202B27');
  assertDualRingContract(h.findButton(tree, 'Choose a color'), h.palette, 'Choose a color', '#202B27');

  // Expand generator and Complete Control to inspect both inline action cards.
  h.findButton(tree, 'Choose a color').props.onPress();
  h.findButton(tree, 'Complete Control').props.onPress();
  tree = h.renderPage();

  // Verify Complete Control itself exposes a reserved-border focus ring.
  const cc = h.findButton(tree, 'Complete Control');
  assert.equal(typeof cc.props.style, 'function');
  const ccFocused = cc.props.style({ pressed: false, focused: true });
  assert.equal(ccFocused.borderWidth, 2);
  assert.ok(h.palette.contrastRatio(ccFocused.borderColor, '#141B1B') >= 4.5);

  // Expanded tree must not contain SmallButton action pills (only slider −/+ steppers, if any).
  assert.deepEqual(
    findSmallActionButtons(tree).map(p => h.textOf(p)).filter(label => label !== '−' && label !== '+'),
    [],
    'Expanded ThemePage must not render SmallButton action controls',
  );

  // Verify inline Generate theme heading/description/dual ring.
  assert.match(h.textOf(tree), /Builds a high-contrast dark-tinted palette into the preview below\./);
  assertDualRingContract(h.findButton(tree, 'Generate theme'), h.palette, 'Inline Generate theme', '#202B27');
  assertDualRingContract(h.findButton(tree, 'Unpin text on accent'), h.palette, 'Unpin text on accent', '#202B27');

  // Verify inline Pinned overrides Clear pinned overrides (second card, inside Complete Control).
  const clearButtons = h.allPressables(tree).filter(p => p.props.accessibilityLabel === 'Clear pinned overrides');
  assert.equal(clearButtons.length, 2);
  clearButtons.forEach((btn, idx) => {
    assertDualRingContract(btn, h.palette, `Clear pinned overrides #${idx + 1}`, '#202B27');
  });

  // Trigger inline Generate inputs divergence while generator is open -> only ONE Generate theme focus stop!
  const seedNode = h.collect(tree, n => n.type === 'TextInput' && n.props?.accessibilityLabel === 'Base color')[0];
  assert.ok(seedNode, 'Expected Base color TextInput when generator is open');
  assert.equal(typeof seedNode.props.onChangeText, 'function');
  const genOpenButtons = h.allPressables(tree).filter(p => p.props.accessibilityLabel === 'Generate theme');
  assert.equal(genOpenButtons.length, 1);

  // Change seed via the Base color TextInput -> generatorInputsDiverged becomes true.
  seedNode.props.onChangeText('#402060');
  tree = h.renderPage();

  // While generator is open, diverged block shows Revert inputs without duplicating Generate theme.
  const openDivergedGens = h.allPressables(tree).filter(p => p.props.accessibilityLabel === 'Generate theme');
  assert.equal(openDivergedGens.length, 1, 'Must avoid duplicate Generate theme focus stop while generator is open');
  assertDualRingContract(h.findButton(tree, 'Revert inputs'), h.palette, 'Revert inputs', '#141B1B');
  assert.equal(h.findButton(tree, 'Apply theme').props.disabled, true);
  assertDualRingContract(h.findButton(tree, 'Apply theme'), h.palette, 'Apply theme', '#141B1B');
  assertDualRingContract(h.findButton(tree, 'Discard theme changes'), h.palette, 'Discard', '#141B1B');

  // Verify multi-button footer containers wrap cleanly on 320dp @ 200% font scale.
  const wrapRows = h.collect(tree, n => n.type === 'View' && n.props?.style?.flexDirection === 'row' && n.props?.style?.flexWrap === 'wrap');
  assert.ok(wrapRows.length >= 2, 'Expected wrapping flex rows for diverged & footer actions');

  // Collapse generator while inputs remain diverged -> footer Generate theme appears as the single Generate stop.
  h.findButton(tree, 'Hide generator').props.onPress();
  tree = h.renderPage();
  const closedDivergedGens = h.allPressables(tree).filter(p => p.props.accessibilityLabel === 'Generate theme');
  assert.equal(closedDivergedGens.length, 1, 'Footer Generate theme must appear once when generator is collapsed');
  assertDualRingContract(closedDivergedGens[0], h.palette, 'Footer Generate theme', '#141B1B');

  // Press footer Generate theme -> palette generated and Apply theme becomes enabled.
  closedDivergedGens[0].props.onPress();
  tree = h.renderPage();
  assert.equal(h.findButton(tree, 'Apply theme').props.disabled, false);

  // Test inline Clear pinned overrides on a fresh 1:1 pinned state with Auto off (only Complete Control card shown).
  const manualPinned = {
    ...saved,
    autoTheme: false,
    manualOverrides: true,
    overrideSlots: { accent: '#1ED760', onAccent: '#1ED760', surface: '#1A2230' },
    colors: { ...defaultColors(), accent: '#1ED760', onAccent: '#1ED760', surface: '#1A2230' },
  };
  const h2 = createHarness(esbuild, manualPinned);
  let t2 = h2.renderPage();
  h2.findButton(t2, 'Complete Control').props.onPress();
  t2 = h2.renderPage();
  const inlineClear = h2.findButton(t2, 'Clear pinned overrides');
  assert.ok(inlineClear, 'Inline Clear pinned overrides must exist under Complete Control');
  assertDualRingContract(inlineClear, h2.palette, 'Manual inline Clear pinned overrides', '#202B27');
  inlineClear.props.onPress();
  t2 = h2.renderPage();
  assert.equal(h2.findButton(t2, 'Clear pinned overrides'), undefined);
  assert.equal(h2.findButton(t2, 'Apply theme').props.disabled, false);
  h2.findButton(t2, 'Apply theme').props.onPress();
  assert.equal(h2.setCalls.length, 1);
  assert.equal(h2.setCalls[0].manualOverrides, false);
  assert.deepEqual(h2.setCalls[0].overrideSlots, {});
  assert.equal(h2.setCalls[0].colors.onAccent, '#0A0C0E');
  assert.equal(h2.setCalls[0].colors.surface, '#1A2230');

  // Verify focus indicator contrast helper across AMOLED and custom accent/fill themes.
  const backgrounds = ['#000000', '#141B1B', '#202B27'];
  const fills = ['#1ED760', '#402060', '#FFE959', '#FFFFFF', '#202B27', '#141B1B'];
  for (const bg of backgrounds) {
    for (const fill of fills) {
      const rings = h.palette.focusIndicatorColors(fill, bg);
      assert.ok(
        h.palette.contrastRatio(rings.outerRing, bg) >= 4.5,
        `outerRing ${rings.outerRing} on bg ${bg} must be >= 4.5:1`,
      );
      assert.ok(
        h.palette.contrastRatio(rings.innerRing, fill) >= 4.5,
        `innerRing ${rings.innerRing} on fill ${fill} must be >= 4.5:1`,
      );
    }
  }
});
