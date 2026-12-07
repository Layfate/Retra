const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');

test('DS games get the DraStic-style skin; other systems keep the Retra controller', () => {
  const skin = read('app/src/main/java/com/retra/emulator/DsControllerSkin.kt');
  const layout = read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt');
  assert.match(layout, /applyControllerSkin\(isDsSession\(\)\)\n\s*applyFaceGroupGeometry\(isDsSession\(\)\)/);
  assert.match(skin, /if \(ds\) R\.drawable\.bg_ds_button_circle else R\.drawable\.bg_controller_circle/);
  assert.match(skin, /if \(ds\) R\.drawable\.bg_ds_dpad_arm else regular/);
  assert.match(skin, /if \(ds\) R\.drawable\.bg_ds_pill else R\.drawable\.bg_controller_pill/);
  for (const name of ['bg_ds_dpad', 'bg_ds_dpad_arm', 'bg_ds_button_circle', 'bg_ds_pill', 'bg_ds_shoulder', 'ic_ds_dpad_groove']) {
    assert.ok(fs.existsSync(path.join(root, `app/src/main/res/drawable/${name}.xml`)), name);
  }
});

test('X/Y/A/B form a diamond: X top, Y left, A right, B bottom', () => {
  const skin = read('app/src/main/java/com/retra/emulator/DsControllerSkin.kt');
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  assert.match(skin, /internal const val DS_DIAMOND_STEP_DP = 50f/);
  assert.match(skin, /internal const val DS_FACE_GROUP_DP = DS_FACE_BUTTON_DP \+ DS_DIAMOND_STEP_DP/);
  assert.match(skin, /if \(upperRight\) Gravity\.TOP or Gravity\.END else Gravity\.BOTTOM or Gravity\.START/);
  assert.match(ds, /gravity = faceButtonGravity\(isX\)/);
  // Default X/Y group: one step up-left of A/B.
  assert.match(ds, /x = lp\.leftMargin - step\n\s*y = lp\.topMargin - step/);
});

test('DS default placement matches between gameplay and the Screen Editor', () => {
  const layout = read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt');
  const editor = read('app/src/main/assets/retra/screen-editor.js');
  const css = read('app/src/main/assets/retra/style-ds-controller.css');
  assert.match(layout, /if \(isDsSession\(\)\) \{\n\s*applyDsDefaultControllerLayout\(parentWidth, parentHeight, portrait\)/);
  assert.match(editor, /const DS_DIAMOND_STEP = 50;/);
  assert.match(editor, /const ds = screenEditorIsDs\(\) \? dsDefaultControlPlacement\(controlId, orientation, width, height\) : null;/);
  assert.match(css, /\.preview-ab \{\n\s*width: 104px !important;\n\s*height: 104px !important;/);
  assert.match(read('app/src/main/assets/retra/index.html'), /style-editor-system\.css" rel="stylesheet"\/>\n<link href="style-ds-controller\.css"/);
});

test('saved shared DS controller layout is reset once so the new default shows', () => {
  const skin = read('app/src/main/java/com/retra/emulator/DsControllerSkin.kt');
  assert.match(skin, /DS_DRASTIC_LAYOUT_MIGRATION_PREF = "ds_drastic_controller_layout_v1"/);
  assert.match(skin, /bundle\.remove\("controller"\)/);
  assert.match(read('app/src/main/java/com/retra/emulator/MainActivity.kt'), /migrateDsControllerLayoutToDrastic\(\)/);
});

test('DS emulation thread runs at display priority at normal speed', () => {
  const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
  assert.match(session, /turbo -> Process\.THREAD_PRIORITY_MORE_FAVORABLE\n[\s\S]*?currentPlatform == PLATFORM_DS -> Process\.THREAD_PRIORITY_DISPLAY/);
});
