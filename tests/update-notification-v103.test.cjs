const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

test('version parsing remains numeric rather than lexical for future tags', () => {
  const updater = read('app/src/main/java/com/retra/emulator/AppUpdateController.kt');
  assert.match(updater, /core\.split\('\.'\)\.mapNotNull \{ it\.toIntOrNull\(\) \}/);
  assert.match(updater, /remotePart\.compareTo\(localPart\)/);
  assert.match(updater, /removePrefix\("v"\)\.removePrefix\("V"\)/);
});
