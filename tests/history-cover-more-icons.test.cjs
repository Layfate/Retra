const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const libraryUi = fs.readFileSync(path.join(root, 'app/src/main/assets/retra/library-ui.js'), 'utf8');
const appShell = fs.readFileSync(path.join(root, 'app/src/main/assets/retra/app-shell.js'), 'utf8');
const indexHtml = fs.readFileSync(path.join(root, 'app/src/main/assets/retra/index.html'), 'utf8');

test('History resolves native persisted cover artwork just like Library', () => {
  assert.match(libraryUi, /getNativeRomMediaUrl\(rom\.id, 'cover'\).*romCoverObjectUrls/s);
  assert.match(libraryUi, /const initialCover = rom \? \(getNativeRomMediaUrl\(rom\.id, 'cover'\)/);
});

test('cover updates propagate into an already-open History row', () => {
  assert.match(appShell, /#historyList \.history-item/);
  assert.match(appShell, /historyImage\.src = url/);
  assert.match(appShell, /coverWrap\.classList\.remove\('no-cover'\)/);
});

// The More page uses Mihon-style Material icons (filled glyphs, class="ms").

