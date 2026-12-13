const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8');

function loadEditorSystem(){
  const window = {};
  const document = {getElementById:() => null, querySelectorAll:() => []};
  vm.runInContext(read('app/src/main/assets/retra/screen-editor-system.js'),
    vm.createContext({window, document, console, screenEditorIsDs:() => false}));
  return window;
}







test('website DS downloads are not cut off at the GBA size limit', () => {
  const browser = read('app/src/main/java/com/retra/emulator/SourceBrowserActivity.kt');
  assert.match(browser, /require\(count <= MAX_DS_ROM_BYTES\) \{ "Download too large" \}/);
  assert.doesNotMatch(browser, /count <= MainActivity\.MAX_ROM_BYTES/);
  assert.match(read('app/src/main/java/com/retra/emulator/BrowseModels.kt'), /enum class GamePlatform \{ GBA, GBC, GB, NDS \}/);
});
