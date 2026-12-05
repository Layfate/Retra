const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

test('Screen Editor loads the gameplay controller parity layer last', () => {
  const html = read('app/src/main/assets/retra/index.html');
  assert.match(html, /style-gameplay-controller-parity\.css/);
  assert.ok(
    html.indexOf('style-gameplay-controller-parity.css') > html.indexOf('style-scroll-performance.css'),
    'controller parity CSS must load after all appearance/editor layers'
  );
});

test('Screen Editor controller geometry and glyphs mirror native gameplay resources', () => {
  const css = read('app/src/main/assets/retra/style-gameplay-controller-parity.css');
  const layout = read('app/src/main/res/layout/activity_main.xml');
  const dpad = read('app/src/main/res/drawable/ic_controller_dpad_up.xml');
  const menu = read('app/src/main/res/drawable/ic_controller_menu.xml');

  assert.match(layout, /android:id="@\+id\/buttonL"[\s\S]*?android:layout_width="72dp"[\s\S]*?android:layout_height="30dp"/);
  assert.match(css, /\.preview-shoulder[\s\S]*?width:\s*72px !important;[\s\S]*?height:\s*30px !important;/);
  assert.match(layout, /android:id="@\+id\/dpadContainer"[\s\S]*?android:layout_width="150dp"[\s\S]*?android:layout_height="150dp"/);
  assert.match(css, /\.preview-dpad \{[\s\S]*?width:\s*150px !important;[\s\S]*?height:\s*150px !important;/);
  assert.match(dpad, /M5\.5,15 L12,8\.5 L18\.5,15/);
  assert.match(css, /M5\.5 15 L12 8\.5 L18\.5 15/);
  assert.match(menu, /M5\.75,7\.5 L18\.25,7\.5 M5\.75,12 L18\.25,12 M5\.75,16\.5 L18\.25,16\.5/);
  assert.match(css, /--native-controller-stroke: 2\.4;/);
  assert.match(css, /stroke-width: var\(--native-controller-stroke\) !important/);
});

test('every controller glyph shares one spec and every face one palette', () => {
  const drawable = name => read(`app/src/main/res/drawable/${name}.xml`);
  for (const name of ['ic_controller_dpad_up', 'ic_controller_menu', 'ic_controller_fast_forward',
    'ic_controller_quick_load', 'ic_controller_quick_save', 'ic_controller_screenshot']) {
    const xml = drawable(name);
    assert.match(xml, /android:viewportWidth="24"/, name);
    assert.match(xml, /android:width="24dp"/, name);
    for (const stroke of xml.matchAll(/android:strokeWidth="([^"]+)"/g)) assert.equal(stroke[1], '2.4', name);
    assert.doesNotMatch(xml, /strokeLineCap="(square|butt)"|strokeLineJoin="miter"/, name);
    assert.doesNotMatch(xml.replace(/#FFF7F9FC/g, ''), /strokeColor="#/, name);
  }
  // Light gray face on a darker rim; pressed sinks the face onto the rim.
  for (const name of ['bg_controller_circle', 'bg_controller_pill', 'bg_controller_round_rect',
    'bg_controller_shoulder_left', 'bg_controller_shoulder_right', 'bg_controller_square']) {
    const xml = drawable(name);
    assert.deepEqual([...new Set([...xml.matchAll(/<solid android:color="([^"]+)"/g)].map(m => m[1]))].sort(), ['#FF8F959C', '#FFA9AEB5', '#FFD4D7DB'], name);
    assert.deepEqual([...new Set([...xml.matchAll(/<stroke android:width="([^"]+)" android:color="([^"]+)"/g)].map(m => m[1] + ' ' + m[2]))].sort(),
      ['1dp #FFEEF0F2'], name);
  }
  for (const dir of ['up', 'down', 'left', 'right']) {
    for (const state of ['normal', 'pressed']) {
      const xml = drawable(`bg_controller_dpad_${dir}_${state}`);
      assert.match(xml, /android:fillColor="#FF8F959C"/, dir);
      assert.match(xml, new RegExp(`android:fillColor="${state === 'pressed' ? '#FFA9AEB5' : '#FFD4D7DB'}"`), dir);
    }
  }
  // The D-pad glyph renders at its 24dp size in the body of the 60dp arrow piece.
  const layout = read('app/src/main/res/layout/activity_main.xml');
  for (const id of ['buttonUp', 'buttonDown', 'buttonLeft', 'buttonRight']) {
    assert.match(layout, new RegExp(`android:id="@\\+id/${id}"[^>]*?android:paddingStart="18dp"[^>]*?android:paddingTop="8dp"[^>]*?android:paddingEnd="18dp"[^>]*?android:paddingBottom="28dp"`), id);
  }
  // Lettered buttons share one typeface.
  for (const id of ['buttonL', 'buttonR', 'buttonA', 'buttonB']) {
    // Up to the element's closing tag, so a later button's attributes cannot satisfy it.
    assert.match(layout, new RegExp(`android:id="@\\+id/${id}"[^>]*?android:fontFamily="sans-serif-medium"`), id);
  }
  assert.match(read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt'), /Typeface\.create\("sans-serif-medium", Typeface\.BOLD\)/);
});

test('Screen Editor glyph markup draws the same paths as the native vectors', () => {
  const js = read('app/src/main/assets/retra/controller-editor-ui.js');
  const html = read('app/src/main/assets/retra/index.html');
  // Quick load / Quick save / Fast forward: filled Material Symbols Rounded glyphs,
  // the same path data in the native vector, the editor controls and Add control.
  for (const name of ['quick_load', 'quick_save', 'fast_forward']) {
    const xml = read(`app/src/main/res/drawable/ic_controller_${name}.xml`);
    const d = /android:pathData="([^"]+)"/.exec(xml)[1];
    assert.match(xml, /android:fillColor="#FFF7F9FC"/, name);
    assert.ok(js.split(`<path d="${d}"></path>`).length - 1 >= 2, `${name} in controller-editor-ui.js`);
    assert.ok(html.includes(`<path d="${d}"></path>`), `${name} in index.html`);
  }
  assert.match(read('app/src/main/res/drawable/ic_controller_quick_save.xml'), /M5 21q-\.825 0-1\.412-\.587T3 19V5/);
  assert.match(read('app/src/main/res/drawable/ic_controller_quick_load.xml'), /M4 20q-\.825 0-1\.412-\.587T2 18V6/);
  assert.match(read('app/src/main/res/drawable/ic_controller_fast_forward.xml'), /M2\.5 16\.125v-8\.25/);
  assert.match(read('app/src/main/assets/retra/style-modern-surfaces.css'), /\.control-svg\.filled-glyph path/);
  assert.match(js, /circle cx="12" cy="13" r="3\.25"/);
  assert.doesNotMatch(js, /M7\.35 16\.35|M5\.5 4\.5h10\.8|r="3\.2"/, 'old glyphs are gone');
});

test('Add-control restore thumbnails no longer substitute generic D-pad or Start\/Select logos', () => {
  const js = read('app/src/main/assets/retra/controller-editor-ui.js');
  assert.match(js, /native-dpad-preview/);
  assert.match(js, /native-start-select-preview/);
  assert.match(js, /native-shoulder-preview/);
  assert.doesNotMatch(js, /case 'dpad':[\s\S]{0,220}M10 3h4v7h7v4h-7v7h-4v-7H3v-4h7z/);
  assert.doesNotMatch(js, /case 'startSelect':[\s\S]{0,160}>SS</);
});

test('native gameplay L/R and Start/Select are labelled pills', () => {
  const layout = read('app/src/main/res/layout/activity_main.xml');
  const left = read('app/src/main/res/drawable/bg_controller_shoulder_left.xml');
  const right = read('app/src/main/res/drawable/bg_controller_shoulder_right.xml');

  assert.match(layout, /android:id="@\+id\/buttonL"[\s\S]*?android:background="@drawable\/bg_controller_shoulder_left"/);
  assert.match(layout, /android:id="@\+id\/buttonR"[\s\S]*?android:background="@drawable\/bg_controller_shoulder_right"/);
  assert.match(layout, /android:id="@\+id\/buttonSelect"[\s\S]*?android:background="@drawable\/bg_controller_pill"/);
  assert.match(layout, /android:id="@\+id\/buttonStart"[\s\S]*?android:background="@drawable\/bg_controller_pill"/);

  assert.match(left, /<corners android:radius="999dp" \/>/);
  assert.match(right, /<corners android:radius="999dp" \/>/);
  assert.match(layout, /android:id="@\+id\/buttonSelect"[^>]*?android:text="SELECT"/);
  assert.match(layout, /android:id="@\+id\/buttonStart"[^>]*?android:text="START"/);
});
