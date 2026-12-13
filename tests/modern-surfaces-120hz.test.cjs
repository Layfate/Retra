'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const assets = path.resolve(__dirname, '../app/src/main/assets/retra');
const read = name => fs.readFileSync(path.join(assets, name), 'utf8');

const html = read('index.html');

