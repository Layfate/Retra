const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { readWebJs } = require('./helpers/assets.cjs');

const root = path.resolve(__dirname, '..');
const script = readWebJs(root);

const libraryUi = fs.readFileSync(path.join(root, 'app/src/main/assets/retra/library-ui.js'), 'utf8');

test('touch and pen multi-select toggles on pointer-up and suppresses the synthetic click', () => {
  assert.match(script, /function bindRomCardSelectionTap\(article, rom\)/);
  assert.match(script, /article\.addEventListener\('pointerup',[\s\S]*suppressLibraryCardClickFor\(rom\.id, 360\);[\s\S]*toggleLibraryRomSelection\(rom\.id, article\)/);
  assert.match(libraryUi, /bindRomCardSelectionTap\(article, rom\);[\s\S]*bindRomCardLongPress\(article, rom\);/);
});

test('additional selections avoid full stale-ID cleanup and defer accessory bookkeeping until paint', () => {
  const start = script.indexOf('function updateLibrarySelectionUi');
  const end = script.indexOf('function exitLibrarySelection', start);
  const handler = script.slice(start, end);
  assert.match(handler, /if \(changedId === null\) \{[\s\S]*const validIds = new Set/);
  assert.match(handler, /librarySelectionCount\.textContent = `\$\{librarySelectedRomIds\.size\} selected`/);
  assert.match(handler, /scheduleLibrarySelectionAccessoryUi\(\)/);
  assert.match(script, /requestAnimationFrame\(refreshLibrarySelectionAccessoryUi\)/);
});
