const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

test('pointer feedback cancels when a drag becomes scrolling', () => {
  const js = read('app/src/main/assets/retra/interaction-motion.js');
  assert.match(js, /pointerdown/);
  assert.match(js, /pointermove/);
  assert.match(js, /MOVE_CANCEL_PX\s*=\s*11/);
  assert.match(js, /Math\.hypot/);
  assert.match(js, /retra-pressing/);
});

test('page switches invoke lightweight entrance motion after activation', () => {
  const ui = read('app/src/main/assets/retra/library-ui.js');
  assert.match(ui, /RetraMotion\?\.pageEnter\?\.\(nextPage, 'tab'\)/);
  assert.match(ui, /RetraMotion\?\.pageEnter\?\.\(nextPage, 'forward'\)/);
});

test('settings and more navigation cards are tap-only: hold/drag cannot fall through to click navigation', () => {
  const js = read('app/src/main/assets/retra/interaction-motion.js');
  assert.match(js, /HOLD_CANCEL_MS\s*=\s*420/);
  assert.match(js, /TAP_ONLY_SELECTOR/);
  assert.match(js, /'\.settings-item'/);
  assert.match(js, /'\.more-item'/);
  assert.match(js, /state\.held \|\| state\.moved/);
  assert.match(js, /event\.stopImmediatePropagation\(\)/);
  assert.match(js, /suppressNextClick/);
});

