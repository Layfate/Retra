const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const skin = read('app/src/main/java/com/retra/emulator/DsControllerSkin.kt');
const editor = read('app/src/main/assets/retra/screen-editor.js');
const layout = read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt');
const main = read('app/src/main/java/com/retra/emulator/MainActivity.kt');

test('DS default: D-pad and diamond at 100%, menu middle above, Start/Select middle below', () => {
  const fn = /internal fun MainActivity\.applyDsDefaultControllerLayout[\s\S]*?\n}\n/.exec(skin)[0];
  // Portrait shrinks only for a phone too narrow to fit both; landscape is fixed 100%.
  assert.match(fn, /val scale = \(\(width - side \* 2f - dp\(8f\)\) \/ \(dpadSize \+ diamond\)\)\.coerceIn\(0\.75f, 1f\)/);
  assert.match(fn, /val scale = 1f\n/);
  assert.doesNotMatch(fn, /1\.15f|coerceIn\(0\.8f/);
  // Portrait: Start/Select bottom centre, menu centred in the L / menu / R row above the controls.
  assert.match(fn, /val startSelectY = height - startSelectHeight - bottomInset/);
  assert.match(fn, /placeNativeControl\(binding\.startSelectContainer, \(width - startSelectWidth\) \/ 2f, startSelectY\)/);
  assert.match(fn, /placeNativeControl\(binding\.utilityBar, \(width - menuSize\) \/ 2f, rowY\)/);
  // Landscape: menu top centre, Start/Select bottom centre (no corner placement).
  assert.doesNotMatch(fn, /cornerCentreX|hybrid/);
  // The Screen Editor mirrors it.
  assert.match(editor, /case 'menu': return at\(\(width - menu\) \/ 2, rowY\);/);
  assert.match(editor, /case 'startSelect': return at\(\(width - startSelect\.w\) \/ 2, startSelectY\);/);
  assert.match(editor, /const scale = 1;\n/);
});

test('gameplay keeps the status and navigation bars hidden', () => {
  assert.match(layout, /internal fun MainActivity\.applyGameplaySystemBars\(\)/);
  assert.match(layout, /addOnWindowFocusChangeListener \{ hasFocus ->\n\s*if \(hasFocus\) reapplyGameplaySystemBars\(\)/);
  assert.match(main, /setContentView\(binding\.root\)\n\s*installGameplaySystemBarsKeeper\(\)/);
  // A rotation/fold refresh shows the bars for the web UI; a game hides them again.
  assert.match(main, /refreshInsetsAfterConfigurationChange\(\)/);
  assert.match(layout, /webUiInsetsManager\.refresh\(\)\n\s*reapplyGameplaySystemBars\(\)/);
  // The in-game menu opens without bringing the bars back.
  assert.match(read('app/src/main/java/com/retra/emulator/GameplayController.kt'), /showDialogKeepingGameplayFullscreen\(dialog\)\n\s*sizeGameplayDialog\(dialog\)/);
  assert.match(layout, /addFlags\(android\.view\.WindowManager\.LayoutParams\.FLAG_NOT_FOCUSABLE\)\n\s*dialog\.show\(\)/);
});
