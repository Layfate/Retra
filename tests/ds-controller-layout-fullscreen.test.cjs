const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');


const layout = read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt');
const main = read('app/src/main/java/com/retra/emulator/MainActivity.kt');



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
