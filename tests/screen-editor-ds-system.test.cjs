const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8');

function loadEditorSystem(){
  const window = {};
  const document = {getElementById:() => null, querySelectorAll:() => []};
  vm.runInContext(read('app/src/main/assets/retra/screen-editor-system.js'),
    vm.createContext({window, document, console, screenEditorIsDs:() => false}));
  return window;
}

test('Screen Editor edits GBA and DS layouts in one editor with a system switch', () => {
  const html = read('app/src/main/assets/retra/index.html');
  const editor = read('app/src/main/assets/retra/screen-editor.js');
  const shell = read('app/src/main/assets/retra/app-shell.js');
  assert.match(html, /id="editorSystemSwitch"[\s\S]*?data-editor-system="gba"[\s\S]*?data-editor-system="ds"/);
  assert.match(html, /data-layout-control="xy"/);
  assert.match(html, /data-control-type="buttonX" data-system="ds"/);
  assert.match(html, /data-control-type="buttonY" data-system="ds"/);
  // Each system keeps its own saved layout: DS uses its own storage keys and the native "_ds" layout.
  assert.match(editor, /`\$\{previewLayoutStorageKeyBase\}_ds_\$\{orientation\}`/);
  assert.match(editor, /`\$\{screenSizeStorageKey\}_ds`/);
  assert.match(shell, /return \(screenEditorSystemLocked && romId\) \? romId : '_ds';/);
  // Layout profiles hold the GBA layout only.
  assert.match(read('app/src/main/assets/retra/layout-profiles.js'), /if \(typeof screenEditorIsDs === 'function' && screenEditorIsDs\(\)\) return;/);
});

test('gameplay places X/Y from the DS layout like A/B, defaulting above A/B', () => {
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  const repo = read('app/src/main/java/com/retra/emulator/GameplayLayoutRepository.kt');
  assert.match(ds, /applySavedControlState\("xy", binding\.xyContainer, portrait\)/);
  assert.match(ds, /"buttonX" -> if \(xState == null\) xState = control/);
  assert.match(ds, /placeDsFaceButtons\(\)/);
  assert.match(repo, /const val DS_LAYOUT_ID = "_ds"/);
  // A DS game never falls back to the GBA layout.
  assert.match(repo, /if \(fallbackId != DEFAULT_LAYOUT_ID\) return null/);
});

test('RetroArch overlay .cfg files parse into normalized button positions', () => {
  const parse = loadEditorSystem().retraParseRetroArchOverlay;
  const overlays = parse([
    'overlays = 2',
    'overlay0_name = "landscape"',
    'overlay0_normalized = true',
    'overlay0_descs = 3',
    'overlay0_desc0 = "a,0.93,0.70,radial,0.035,0.06"  # comment',
    'overlay0_desc1 = "b,0.85,0.72,radial,0.035,0.06"',
    'overlay0_desc2 = "up|left,0.07,0.62,radial,0.02,0.02"',
    'overlay1_name = "portrait"',
    'overlay1_normalized = true',
    'overlay1_rect = "0.0,0.5,1.0,0.5"',
    'overlay1_descs = 1',
    'overlay1_desc0 = "a,0.8,0.5,radial,0.05,0.05"'
  ].join('\n'));
  assert.equal(overlays.length, 2);
  assert.equal(overlays[0].descs[0].x, 0.93);
  assert.equal(JSON.stringify(overlays[0].descs[2].buttons), '["up","left"]');
  assert.equal(overlays[1].descs[0].y, 0.75, 'overlay_rect maps into the lower half');
  const pixels = parse('overlays = 1\noverlay0_descs = 2\noverlay0_desc0 = "a,900,500,radial,50,50"\noverlay0_desc1 = "b,700,500,radial,50,50"');
  assert.ok(pixels[0].descs.every(desc => desc.x <= 1 && desc.y <= 1), 'pixel overlays are normalized');
  assert.equal(parse('not an overlay').length, 0);
});

test('website DS downloads are not cut off at the GBA size limit', () => {
  const browser = read('app/src/main/java/com/retra/emulator/SourceBrowserActivity.kt');
  assert.match(browser, /require\(count <= MAX_DS_ROM_BYTES\) \{ "Download too large" \}/);
  assert.doesNotMatch(browser, /count <= MainActivity\.MAX_ROM_BYTES/);
  assert.match(read('app/src/main/java/com/retra/emulator/BrowseModels.kt'), /enum class GamePlatform \{ GBA, GBC, GB, NDS \}/);
});
