const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { readWebJs, readWebCss } = require('./helpers/assets.cjs');

const root = path.resolve(__dirname, '..');
const html = fs.readFileSync(path.join(root, 'app/src/main/assets/retra/index.html'), 'utf8');
const script = readWebJs(root);

test('bulk More menu only removes ROMs from Library, never deletes game data', () => {
  const start = html.indexOf('id="librarySelectionMoreMenu"');
  const end = html.indexOf('<!-- MULTI-SELECT CATEGORY ASSIGNMENT -->');
  const menu = html.slice(start, end);
  assert.match(menu, /id="librarySelectionRemove"/);
  assert.doesNotMatch(menu, /librarySelectionDeleteData|Delete Game Data/);
});

test('bulk favourite action exits selection mode after applying the change', () => {
  const start = script.indexOf("librarySelectionFavorite?.addEventListener('click'");
  const end = script.indexOf("librarySelectionMore?.addEventListener('click'", start);
  const handler = script.slice(start, end);
  assert.match(handler, /saveLibraryRoms\(\);[\s\S]*exitLibrarySelection\(\);[\s\S]*renderLibraryFromStorage\(\);/);
});

test('saving multi-select categories exits selection mode automatically', () => {
  const start = script.indexOf('function saveMultiSelectedCategories()');
  const end = script.indexOf('function saveCategories()', start);
  const handler = script.slice(start, end);
  assert.match(handler, /const selectedCount = selected\.length;/);
  assert.match(handler, /closeMultiCategoryModal\(\);[\s\S]*exitLibrarySelection\(\);[\s\S]*Categories updated for \${selectedCount}/);
});

test('additional selections patch only the changed rendered card', () => {
  assert.match(script, /renderedLibraryCards\.get\(String\(changedId\)\)/);
  assert.match(script, /patchLibrarySelectionCardImmediately\(key, card\);/);
  assert.match(script, /updateLibrarySelectionUi\(\{ changedId: key, wasActive \}\)/);
  assert.match(script, /if \(isLibrarySelectionMode\(\)\) return;/);
});

test('long-press click suppression is scoped to the pressed ROM only', () => {
  assert.match(script, /let suppressedLibraryCardClickId = null;/);
  assert.match(script, /function suppressLibraryCardClickFor\(id/);
  assert.match(script, /if \(shouldSuppressLibraryCardClick\(rom\.id\)\)/);
  assert.doesNotMatch(script, /if \(Date\.now\(\) < suppressLibraryCardClickUntil\)/);
});

test('multi-select click handlers pass the rendered card for immediate painting', () => {
  assert.match(script, /toggleLibraryRomSelection\(rom\.id, article\)/);
  assert.match(script, /function patchLibrarySelectionCardImmediately\(id, card = null\)/);
});
