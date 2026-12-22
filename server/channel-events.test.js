// SPDX-License-Identifier: Apache-2.0
'use strict';

const assert = require('node:assert/strict');
const { test } = require('node:test');
const fs = require('node:fs');
const { JsonStore } = require('./src/json-store');
const { fixture, fetch, anonymousFetch, post, verifyAccount } = require('./test-support');

async function open(base, id = 'backend-core', headers = {}) {
  const response = await fetch(base + '/channels/' + id + '/events', {
    headers, signal: AbortSignal.timeout(10000),
  });
  assert.equal(response.status, 200);
  assert.match(response.headers.get('content-type'), /^text\/event-stream/);
  assert.match(response.headers.get('cache-control'), /no-store/);
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  async function next() {
    for (;;) {
      const end = buffer.indexOf('\n\n');
      if (end < 0) {
        const { done, value } = await reader.read();
        if (done) return null;
        buffer += value;
        continue;
      }
      const record = buffer.slice(0, end);
      buffer = buffer.slice(end + 2);
      if (record.startsWith(':')) continue;
      const match = /^event: (\w+)\ndata: (.+)$/s.exec(record);
      assert.ok(match, 'Expected one complete event');
      return { type: match[1], data: JSON.parse(match[2]) };
    }
  }
  assert.deepEqual(await next(), { type: 'ready', data: {} });
  return { next, cancel: () => reader.cancel() };
}

function keyed(body, key) {
  const request = post(body);
  request.headers['Idempotency-Key'] = key;
  return request;
}

test('streams deliver committed messages once, respect channel boundaries and update threads', async t => {
  const f = await fixture(t), base = await f.start();
  const feed = await open(base);
  const route = base + '/channels/backend-core/messages';
  await fetch(base + '/channels/mobile-client/messages', post({ text: 'Different channel' }));
  const body = keyed({ text: 'Текст\n\nevent: other\n🚀' }, 'first');
  const root = await (await fetch(route, body)).json();
  assert.deepEqual(await feed.next(), { type: 'message', data: root });
  assert.equal(JSON.parse(fs.readFileSync(f.storePath, 'utf8')).messages.at(-1).id, root.id);
  assert.equal((await (await fetch(route, body)).json()).id, root.id);
  const replies = base + '/messages/' + root.id + '/replies';
  for (let i = 1; i <= 2; i++) {
    const reply = await (await fetch(replies, post({ text: 'reply ' + i }))).json();
    assert.deepEqual(await feed.next(), { type: 'message', data: { ...reply, parentReplies: i } });
  }
  await fetch(base + '/messages/' + root.id, { method: 'DELETE' });
  assert.deepEqual(await feed.next(), { type: 'refresh', data: {} });
  await fetch(base + '/channels/backend-core', { method: 'DELETE' });
  assert.equal(await feed.next(), null);
});

test('attachment and integration events expose the same public fields as REST history', async t => {
  const f = await fixture(t), base = await f.start();
  const feed = await open(base);
  const upload = keyed({ name: 'note.txt', data: Buffer.from('file contents').toString('base64'),
    text: 'A note' }, 'upload');
  const file = await (await fetch(base + '/channels/backend-core/files', upload)).json();
  assert.equal(file.kind, 'file');
  assert.deepEqual(await feed.next(), { type: 'message', data: file });
  const integration = await (await fetch(base + '/integrations',
    post({ name: 'CI', channelId: 'backend-core' }))).json();
  await fetch(base + '/integrations/' + integration.id + '/test', { method: 'POST' });
  const history = await (await fetch(base + '/channels/backend-core/messages')).json();
  assert.equal(history.at(-1).kind, 'build');
  assert.deepEqual(await feed.next(), { type: 'message', data: history.at(-1) });
  await feed.cancel();
});

test('streams require verification, workspace membership and access to a private conversation', async t => {
  const f = await fixture(t, { unverifiedOwner: true }), base = await f.start();
  const route = base + '/channels/backend-core/events';
  assert.equal((await anonymousFetch(route)).status, 401);
  assert.equal((await fetch(route)).status, 403);
  await verifyAccount(base, f.owner);
  assert.equal((await fetch(route, { headers: { 'X-Workspace-Id': 'other' } })).status, 403);
  const workspaceId = f.owner.workspaces[0].id;
  async function join(name) {
    const member = await (await anonymousFetch(base + '/auth/register', post({
      name, email: name + '@example.test', password: 'Local-test-pass-2026',
    }))).json();
    await verifyAccount(base, member);
    const invite = await (await fetch(base + '/workspaces/invites', { method: 'POST' })).json();
    const request = post({ code: invite.code });
    const headers = { authorization: 'Bearer ' + member.token, 'X-Workspace-Id': workspaceId };
    request.headers = { ...request.headers, ...headers };
    assert.equal((await fetch(base + '/workspaces/join', request)).status, 200);
    return { id: member.user.id, headers };
  }
  const peer = await join('first'), other = await join('second');
  const direct = await (await fetch(base + '/direct/' + peer.id, { method: 'POST' })).json();
  const url = base + '/channels/' + direct.id;
  assert.equal((await fetch(url + '/events', { headers: other.headers })).status, 404);
  const feed = await open(base, direct.id, peer.headers);
  const message = await (await fetch(url + '/messages', post({ text: 'private' }))).json();
  assert.deepEqual(await feed.next(), { type: 'message', data: message });
  await fetch(base + '/auth/logout', { method: 'POST', headers: peer.headers });
  assert.equal(await feed.next(), null);
});

test('session expiry stops an open stream before sending a new message', async t => {
  let now = Date.now();
  const f = await fixture(t, { clock: () => now }), base = await f.start();
  const feed = await open(base);
  now += 6 * 86400000;
  const login = await (await anonymousFetch(base + '/auth/login',
    post({ email: f.owner.user.email, password: 'Owner-test-password-2026' }))).json();
  now += 2 * 86400000;
  const request = post({ text: 'Only to active sessions' });
  request.headers.authorization = 'Bearer ' + login.token;
  assert.equal((await fetch(base + '/channels/backend-core/messages', request)).status, 201);
  assert.equal(await feed.next(), null);
});

test('failed persistence produces no event, and reconnect restores missed messages via history', async t => {
  const f = await fixture(t, { logger: { error() {} } }), base = await f.start();
  const feed = await open(base);
  const route = base + '/channels/backend-core/messages';
  const failure = t.mock.method(JsonStore.prototype, 'persist', () => { throw new Error('disk full'); });
  assert.equal((await fetch(route, post({ text: 'not committed' }))).status, 500);
  failure.mock.restore();
  const first = await (await fetch(route, post({ text: 'committed' }))).json();
  assert.deepEqual(await feed.next(), { type: 'message', data: first });
  await feed.cancel();
  const missed = await (await fetch(route, post({ text: 'offline' }))).json();
  const next = await open(base);
  assert.deepEqual((await (await fetch(route)).json()).at(-1), missed);
  const latest = await (await fetch(route, post({ text: 'online' }))).json();
  assert.deepEqual(await next.next(), { type: 'message', data: latest });
  await next.cancel();
});

test('per-session stream cap, channel refresh and clean server shutdown', async t => {
  const f = await fixture(t), base = await f.start();
  const feeds = await Promise.all(Array.from({ length: 5 }, () => open(base)));
  assert.equal((await fetch(base + '/channels/backend-core/events')).status, 429);
  await fetch(base + '/channels', post({ name: 'another' }));
  for (const feed of feeds) assert.deepEqual(await feed.next(), { type: 'refresh', data: {} });
  await f.stop();
  for (const feed of feeds) assert.equal(await feed.next(), null);
});
