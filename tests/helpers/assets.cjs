const fs = require('node:fs');
const path = require('node:path');

const JS_MODULES = [
  'app-shell.js',
  'library-ui.js',
  'browse-ui.js',
  'categories-ui.js',
  'settings.js',
];

// One stylesheet since the 5.0 redesign.
const CSS_MODULES = [
  'retra.css',
];

function read(root, rel) {
  return fs.readFileSync(path.join(root, rel), 'utf8');
}

function readWebJs(root) {
  return JS_MODULES.map(name => read(root, `app/src/main/assets/retra/${name}`)).join('\n');
}

function readWebCss(root) {
  return CSS_MODULES.map(name => read(root, `app/src/main/assets/retra/${name}`)).join('\n');
}

module.exports = { JS_MODULES, CSS_MODULES, read, readWebJs, readWebCss };
