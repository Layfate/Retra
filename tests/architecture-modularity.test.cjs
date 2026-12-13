const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { JS_MODULES, CSS_MODULES } = require('./helpers/assets.cjs');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');
const exists = rel => fs.existsSync(path.join(root, rel));
const main = read('app/src/main/java/com/retra/emulator/MainActivity.kt');
const html = read('app/src/main/assets/retra/index.html');

test('filesystem, WebView and Remote Link policy no longer live as MainActivity implementations', () => {
  const fileOps = read('app/src/main/java/com/retra/emulator/RetraFileOps.kt');
  const web = read('app/src/main/java/com/retra/emulator/WebUiController.kt');
  const remote = read('app/src/main/java/com/retra/emulator/RemoteLinkTransport.kt');
  assert.match(fileOps, /fun atomicCopyVerified/);
  assert.match(fileOps, /fun atomicWriteBytes/);
  assert.match(web, /WebViewAssetLoader/);
  assert.match(web, /WebUiPerformanceTuner\.apply/);
  assert.match(remote, /PACKET_RESYNC_STATE/);
  assert.match(remote, /inputDelayFrames/);
  assert.doesNotMatch(main, /private fun writeRemotePacket/);
  assert.doesNotMatch(main, /private fun atomicCopyVerified/);
});
