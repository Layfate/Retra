const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');
const html = read('app/src/main/assets/retra/index.html');
const appShell = read('app/src/main/assets/retra/app-shell.js');
const libraryUi = read('app/src/main/assets/retra/library-ui.js');

test('Library header exposes Search and one icon-only Sort/Display control without adding a Filter button', () => {
  const header = html.match(/<header class="main-header active-header" id="libraryHeader">[\s\S]*?<\/header>/)?.[0] || '';
  assert.match(header, /id="searchBtn"/);
  assert.match(header, /id="libraryViewBtn"/);
  assert.match(header, /aria-label="Library sort and display"/);
  assert.doesNotMatch(header, /id="librarySortBtn"/);
  assert.doesNotMatch(header, /id="libraryDisplayBtn"/);
  assert.doesNotMatch(header, /id="libraryFilterBtn"/);
});

test('Library sort persists and supports alphabetical, playtime, last played, date added and random', () => {
  assert.match(appShell, /const libraryViewStorageKey = 'retraLibraryViewV1'/);
  assert.match(appShell, /allowedSort = new Set\(\['alphabetical', 'playtime', 'lastPlayed', 'dateAdded', 'random'\]\)/);
  assert.match(appShell, /readLibraryPlaytimeSortMap\(\)/);
  assert.match(appShell, /lastPlayedByRom/);
  assert.match(appShell, /stableLibraryRandomRank/);
  assert.match(libraryUi, /refreshLibraryRandomSeed\(\)/);
  assert.match(libraryUi, /renderLibraryFromStorage\(\{ force: true \}\)/);
});

test('single Library Options icon opens the shared Sort/Display sheet', () => {
  assert.match(libraryUi, /const libraryViewBtn = document\.getElementById\('libraryViewBtn'\)/);
  assert.match(libraryUi, /libraryViewBtn\?\.addEventListener\('click'[\s\S]*?openLibraryViewSheet\('sort'\)/);
  assert.doesNotMatch(libraryUi, /librarySortBtn|libraryDisplayBtn/);
});
