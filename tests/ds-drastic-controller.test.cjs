const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');









test('DS emulation thread runs at display priority at normal speed', () => {
  const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
  assert.match(session, /turbo -> Process\.THREAD_PRIORITY_MORE_FAVORABLE\n[\s\S]*?currentPlatform == PLATFORM_DS -> Process\.THREAD_PRIORITY_DISPLAY/);
});
