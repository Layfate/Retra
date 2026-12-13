const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { readWebJs, readWebCss } = require('./helpers/assets.cjs');

const root = path.resolve(__dirname, '..');
const html = fs.readFileSync(path.join(root, 'app/src/main/assets/retra/index.html'), 'utf8');
const css = readWebCss(root);

test('category and confirm dialogs use shared modal title/copy structure', () => {
  assert.match(html, /<h3 class="modal-title">Add category<\/h3>/);
  assert.match(html, /<p class="modal-copy">Create a category for organizing ROMs in your Library\.<\/p>/);
  assert.match(html, /<h3 class="modal-title" id="confirmTitle">Confirm<\/h3>/);
  assert.match(html, /<p class="modal-copy" id="confirmMessage">Are you sure\?<\/p>/);
});

