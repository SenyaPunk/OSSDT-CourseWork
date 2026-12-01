// SPDX-License-Identifier: Apache-2.0
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const { fixture, fetch, anonymousFetch, post } = require('./test-support');
const { accountEmail } = require('./src/mail-template');
const { buildMimeMessage } = require('./src/smtp-mail');
const { EventEmitter } = require('node:events');
const tls = require('node:tls');
const { smtpMailFromEnvironment } = require('./src/smtp-mail');
const codeFrom = mail => mail.text.match(/\b\d{6}\b/)[0];

test('unverified sessions cannot enter any workspace route but can verify and sign out', async t => {
  const delivered = [];
  const f = await fixture(t, { unverifiedOwner: true, mail: async mail => delivered.push(mail) });
  const base = await f.start();
  for (const route of ['/channels', '/search?q=cache', '/activity', '/members', '/integrations',
    '/workspaces', '/files/missing', '/channels/backend-core/messages', '/channels/backend-core/members',
    '/messages/m2/replies']) {
    assert.equal((await fetch(base + route)).status, 403, route);
  }
  for (const [route, body] of [['/workspaces', { name: 'No bypass' }], ['/workspaces/join', { code: 'x'.repeat(43) }],
    ['/channels', { name: 'forbidden-channel' }], ['/channels/backend-core/messages', { text: 'Forbidden' }],
    ['/direct/missing', {}],
    ['/workspaces/invites', {}], ['/integrations', {}], ['/export', {}], ['/channels/backend-core/files', {}]]) {
    assert.equal((await fetch(base + route, post(body))).status, 403, route);
  }
  assert.equal((await fetch(base + '/auth/me')).status, 200);
  assert.equal((await fetch(base + '/auth/verify', { method: 'POST' })).status, 200);
  const code = codeFrom(delivered[0]);
  assert.match(code, /^\d{6}$/);
  assert.equal((await anonymousFetch(base + '/auth/verify/confirm', post({ code }))).status, 401);
  assert.equal((await fetch(base + '/auth/verify/confirm', post({ code }))).status, 200);
  assert.equal((await fetch(base + '/channels')).status, 200);
  assert.equal((await fetch(base + '/auth/verify/confirm', post({ code }))).status, 400);
});

test('verification code expires in ten minutes; resend is throttled and replaces previous challenge', async t => {
  let now = Date.now(); const delivered = [];
  const f = await fixture(t, { unverifiedOwner: true, clock: () => now, mail: async mail => delivered.push(mail) });
  const base = await f.start();
  await fetch(base + '/auth/verify', { method: 'POST' });
  const first = JSON.parse(fs.readFileSync(f.storePath)).actions[0];
  assert.equal(first.expiresAt - first.sentAt, 600000);
  assert.equal((await fetch(base + '/auth/verify', { method: 'POST' })).status, 429);
  now += 61000;
  assert.equal((await fetch(base + '/auth/verify', { method: 'POST' })).status, 200);
  const second = JSON.parse(fs.readFileSync(f.storePath)).actions[0];
  assert.notEqual(first.id, second.id);
  if (codeFrom(delivered[0]) !== codeFrom(delivered[1]))
    assert.equal((await fetch(base + '/auth/verify/confirm', post({ code: codeFrom(delivered[0]) }))).status, 400);
  now += 600000;
  assert.equal((await fetch(base + '/auth/verify/confirm', post({ code: codeFrom(delivered[1]) }))).status, 400);
  assert.equal((await fetch(base + '/channels')).status, 403);
});

test('five wrong attempts consume the code and attempts survive a server restart', async t => {
  const delivered = [];
  const f = await fixture(t, { unverifiedOwner: true, mail: async mail => delivered.push(mail) });
  let base = await f.start();
  await fetch(base + '/auth/verify', { method: 'POST' });
  const code = codeFrom(delivered[0]), wrong = code === '000000' ? '000001' : '000000';
  for (let i = 0; i < 4; i++) assert.equal((await fetch(base + '/auth/verify/confirm', post({ code: wrong }))).status, 400);
  assert.equal(JSON.parse(fs.readFileSync(f.storePath)).actions[0].attempts, 4);
  await f.stop(); base = await f.start();
  assert.equal((await fetch(base + '/auth/verify/confirm', post({ code: wrong }))).status, 400);
  assert.equal((await fetch(base + '/auth/verify/confirm', post({ code }))).status, 400);
  assert.equal(JSON.parse(fs.readFileSync(f.storePath)).actions.length, 0);
});

test('verification is tied to the authenticated account and codes never appear in HTTP or stored plaintext', async t => {
  const delivered = [];
  const f = await fixture(t, { unverifiedOwner: true, mail: async mail => delivered.push(mail) });
  const base = await f.start();
  const response = await fetch(base + '/auth/verify', { method: 'POST' });
  const code = codeFrom(delivered[0]);
  assert.ok(!(await response.text()).includes(code));
  const stored = JSON.parse(fs.readFileSync(f.storePath));
  assert.ok(!JSON.stringify(stored.actions).includes('"' + code + '"'));
  const other = await (await anonymousFetch(base + '/auth/register', post({
    name: 'Other Member', email: 'other@example.test', password: 'Eight888',
  }))).json();
  assert.equal((await anonymousFetch(base + '/auth/verify/confirm', {
    ...post({ code }), headers: { 'content-type': 'application/json', authorization: 'Bearer ' + other.token },
  })).status, 400);
  assert.equal((await fetch(base + '/auth/me')).status, 200);
  assert.equal((await (await fetch(base + '/auth/me')).json()).user.verified, false);
});

test('failed mail delivery creates no usable challenge and reports an actionable service failure', async t => {
  const f = await fixture(t, { unverifiedOwner: true, mail: async () => { throw new Error('SMTP rejected'); } });
  const base = await f.start();
  assert.equal((await fetch(base + '/auth/verify', { method: 'POST' })).status, 503);
  assert.equal(JSON.parse(fs.readFileSync(f.storePath)).actions?.length ?? 0, 0);
  assert.equal((await fetch(base + '/channels')).status, 403);
});

test('original HTML email escapes user input and MIME carries Russian subject and both content types', () => {
  const message = { to: 'user@example.test', ...accountEmail({ name: '<script>&"', code: '012345', kind: 'verify', minutes: 10 }) };
  assert.ok(message.html.includes('&lt;script&gt;&amp;&quot;'));
  assert.ok(!message.html.includes('<script>'));
  assert.ok(!/https?:\/\//.test(message.html));
  assert.ok(message.text.includes('012345'));
  const mime = buildMimeMessage(message, 'sender@example.test');
  assert.ok(mime.includes('multipart/alternative'));
  assert.ok(mime.includes('text/plain; charset=utf-8'));
  assert.ok(mime.includes('text/html; charset=utf-8'));
  const bodies = [...mime.matchAll(/Content-Transfer-Encoding: base64\r\n\r\n([A-Za-z0-9+/=\r\n]+)\r\n--/g)]
    .map(item => Buffer.from(item[1].replace(/\r\n/g, ''), 'base64').toString('utf8'));
  assert.deepEqual(bodies, [message.text, message.html]);
  assert.throws(() => buildMimeMessage({ ...message, subject: 'Injected\r\nBcc: x@example.test' }, 'sender@example.test'));
});

test('SMTP adapter performs authenticated TLS submission and sends MIME only after DATA acceptance', async t => {
  const writes = []; let options;
  t.mock.method(tls, 'connect', settings => {
    options = settings;
    const socket = new EventEmitter();
    socket.setTimeout = () => {};
    socket.destroy = () => {};
    socket.end = () => {};
    socket.write = line => {
      writes.push(line);
      const response = line.startsWith('EHLO') ? '250-fixture\r\n250 AUTH PLAIN\r\n' :
        line.startsWith('AUTH') ? '235 ok\r\n' : line === 'DATA\r\n' ? '354 send\r\n' : '250 accepted\r\n';
      queueMicrotask(() => socket.emit('data', Buffer.from(response)));
    };
    queueMicrotask(() => socket.emit('data', Buffer.from('220 ready\r\n')));
    return socket;
  });
  const send = smtpMailFromEnvironment({ SMTP_HOST: 'smtp.example.test', SMTP_USER: 'fixture-login',
    SMTP_PASSWORD: 'fixture-key', SMTP_FROM: 'sender@example.test' });
  await send({ to: 'user@example.test', ...accountEmail({ name: 'User', code: '012345', kind: 'verify', minutes: 10 }) });
  assert.equal(options.port, 465);
  assert.equal(options.rejectUnauthorized, true);
  assert.equal(options.servername, 'smtp.example.test');
  assert.equal(writes[4], 'DATA\r\n');
  assert.ok(writes[5].startsWith('From: DevSync Messenger'));
  assert.ok(writes[5].includes('multipart/alternative'));
});
