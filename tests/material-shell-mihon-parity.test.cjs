const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const assets = path.join(root, 'app/src/main/assets/retra');
const html = fs.readFileSync(path.join(assets, 'index.html'), 'utf8');



























