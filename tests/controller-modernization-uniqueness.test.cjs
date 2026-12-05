const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

test('screen editor prevents duplicate control types and hides already-added rows', () => {
  const js = read('app/src/main/assets/retra/controller-editor-ui.js') + '\n' + read('app/src/main/assets/retra/screen-editor.js');
  assert.match(js, /function previewControlTypesConflict\(/);
  assert.match(js, /function isPreviewControlTypePlaced\(/);
  assert.match(js, /item\.hidden = alreadyAdded/);
  assert.match(js, /if \(isPreviewControlTypePlaced\(type\)\)/);
  assert.match(js, /same control\. Keep the first valid visible instance and drop the rest/);
});

test('built-in A\/B cluster owns A and B so individual duplicates are unavailable', () => {
  const js = read('app/src/main/assets/retra/controller-editor-ui.js') + '\n' + read('app/src/main/assets/retra/screen-editor.js');
  // A/B and the DS X/Y cluster share one rule: a cluster conflicts with its own single buttons.
  assert.match(js, /previewClusterMembers = \{ ab: \['buttonA', 'buttonB'\], xy: \['buttonX', 'buttonY'\] \}/);
  assert.match(js, /firstType === cluster && members\.includes\(secondType\)/);
  assert.match(js, /secondType === cluster && members\.includes\(firstType\)/);
});

test('classic controller visuals remain active while uniqueness logic stays separate', () => {
  const html = read('app/src/main/assets/retra/index.html');
  const controls = read('app/src/main/assets/retra/style-controls.css');
  const editor = read('app/src/main/assets/retra/style-screen-editor.css');
  assert.equal(html.includes('style-controller-modern.css'), false);
  assert.ok(html.indexOf('ui-polish.css') > html.indexOf('style-features.css'));
  assert.match(editor, /\.preview-dpad \.up::before/);
  assert.match(editor, /\.preview-ab span/);
  assert.match(controls, /#screenSizePage \.myboy-menu-icon/);
});

test('native gameplay icons match the current Screen Editor visual set', () => {
  const fast = read('app/src/main/res/drawable/ic_controller_fast_forward.xml');
  const dpad = read('app/src/main/res/drawable/ic_controller_dpad_up.xml');
  const quickSave = read('app/src/main/res/drawable/ic_controller_quick_save.xml');
  const layout = read('app/src/main/res/layout/activity_main.xml');
  assert.match(fast, /M2\.5 16\.125v-8\.25/);
  assert.match(dpad, /M5\.5,15 L12,8\.5 L18\.5,15/);
  assert.match(quickSave, /M5 21q-\.825 0-1\.412-\.587T3 19V5/);
  assert.doesNotMatch(layout, /@drawable\/bg_controller_dpad_center/);
});
