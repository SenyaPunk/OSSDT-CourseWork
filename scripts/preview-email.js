// SPDX-License-Identifier: Apache-2.0
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const { accountEmail } = require('../server/src/mail-template');
const target = path.join(__dirname, '../docs/email/verification-preview.html');
fs.mkdirSync(path.dirname(target), { recursive: true });
fs.writeFileSync(target, accountEmail({ name: 'Арсений', code: '012345', kind: 'verify', minutes: 10 }).html);
console.log('Saved original email preview with a nonfunctional example code.');
