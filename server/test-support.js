// SPDX-License-Identifier: Apache-2.0
'use strict';
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { once } = require('node:events');
const { createServer } = require('./index');
const anonymousFetch = globalThis.fetch;
const credentials = new Map();
const mailboxes = new Map();
async function verifyAccount(base, account) {
  const options = { method: 'POST', headers: { authorization: 'Bearer ' + account.token } };
  const request = await anonymousFetch(base + '/auth/verify', options);
  if (request.status !== 200) throw new Error('Fixture email failed');
  const message = mailboxes.get(new URL(base).origin)?.findLast(item => item.to === account.user.email);
  const code = message?.text.match(/\b\d{6}\b/)?.[0];
  const response = await anonymousFetch(base + '/auth/verify/confirm', {
    ...post({ code }), headers: { ...post({}).headers, ...options.headers },
  });
  if (response.status !== 200) throw new Error('Fixture verification failed');
}
const post = value => ({ method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(value) });
function authorizeOrigin(url, token) { credentials.set(new URL(url).origin, token); }
function fetch(url, options = {}) {
  const headers = new Headers(options.headers);
  const token = credentials.get(new URL(url).origin);
  if (!headers.has('authorization') && token) headers.set('authorization', 'Bearer ' + token);
  return anonymousFetch(url, { ...options, headers });
}
async function fixture(t, options = {}) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'devsync-test-'));
  const storePath = path.join(directory, 'store.json');
  let server, owner;
  const stop = () => new Promise(resolve => {
    server.close(resolve);
    server.closeEventStreams();
  });
  t.after(async () => {
    if (server?.listening) await stop();
    fs.rmSync(directory, { recursive: true, force: true });
  });
  async function start() {
    const messages = [];
    server = createServer({ storePath, ...options, mail: options.mail === null ? null : async message => {
      await options.mail?.(message); messages.push(message);
    } });
    server.listen(0, '127.0.0.1'); await once(server, 'listening');
    const base = 'http://127.0.0.1:' + server.address().port;
    mailboxes.set(new URL(base).origin, messages);
    if (!owner) {
      const response = await anonymousFetch(base + '/auth/register', post({
        name: 'Coursework Owner', email: 'owner@example.test', password: 'Owner-test-password-2026',
      }));
      if (response.status !== 201) throw new Error('Fixture registration failed: ' + await response.text());
      owner = await response.json();
      if (!options.unverifiedOwner && options.mail !== null) await verifyAccount(base, owner);
    }
    authorizeOrigin(base, owner.token);
    return base;
  }
  return { start, stop, storePath,
    get owner() { return owner; } };
}
module.exports = { fixture, fetch, anonymousFetch, post, authorizeOrigin, verifyAccount };
