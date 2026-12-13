const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');

const indexHtml = fs.readFileSync(path.join(root, 'app/src/main/assets/retra/index.html'), 'utf8');
const webUiController = fs.readFileSync(path.join(root, 'app/src/main/java/com/retra/emulator/WebUiController.kt'), 'utf8');

test('external WebView navigation is delegated to Android ACTION_VIEW', () => {
  assert.match(webUiController, /shouldOverrideUrlLoading/);
  assert.match(webUiController, /Intent\(Intent\.ACTION_VIEW, uri\)/);
});
