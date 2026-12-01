// SPDX-License-Identifier: Apache-2.0
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const readline = require('node:readline');
const { Writable } = require('node:stream');
const { decryptExport } = require('../server/src/content-service');
async function main() {
  const input = process.argv[2], output = process.argv[3];
  if (!input || !output) throw new Error('Usage: node scripts/decrypt-export.js input.encrypted.json output.json');
  const target = path.resolve(output);
  if (fs.existsSync(target)) throw new Error('Output already exists; choose a new path');
  const stat = fs.statSync(input);
  if (stat.size > 48 * 1024 * 1024) throw new Error('Export is too large');
  const envelope = JSON.parse(fs.readFileSync(input, 'utf8'));
  let hidden = false;
  const sink = new Writable({ write(chunk, encoding, done) { if (!hidden) process.stdout.write(chunk); done(); } });
  const terminal = readline.createInterface({ input: process.stdin, output: sink, terminal: process.stdin.isTTY });
  process.stdout.write('Export password: '); hidden = true;
  const password = await new Promise(resolve => terminal.question('', resolve));
  terminal.close(); process.stdout.write('\n');
  const data = await decryptExport(envelope, password);
  fs.writeFileSync(target, JSON.stringify(data, null, 2), { flag: 'wx', mode: 0o600 });
  process.stdout.write('Decrypted history saved to ' + target + '\n');
}
main().catch(() => { process.stderr.write('Unable to decrypt: check the password, file format and destination path.\n'); process.exitCode = 1; });
