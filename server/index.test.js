// SPDX-License-Identifier: Apache-2.0
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { once } = require('node:events');
const { createServer } = require('./index');

const { fixture, fetch, post, authorizeOrigin } = require('./test-support');

test('search applies every term and field filter, includes replies and rejects invalid filters', async t => {
  const f = await fixture(t), base = await f.start();
  const search = async (q, filter = 'all') => (await fetch(base + '/search?' + new URLSearchParams({ q, filter }))).json();
  assert.deepEqual((await search('cache TTL', 'code')).map(m => m.id), ['m3']);
  assert.deepEqual((await search('ARJUN', 'author')).map(m => m.id), ['m1', 'r1']);
  assert.deepEqual((await search('cache.ts', 'files')).map(m => m.id), ['m3']);
  assert.deepEqual((await search('pushed version')).map(m => m.id), ['r2']);
  assert.deepEqual(await search('    '), []);
  assert.equal((await fetch(base + '/search?filter=unknown&q=cache')).status, 400);
  assert.equal((await fetch(base + '/search?q=' + 'x'.repeat(201))).status, 400);
  assert.equal((await fetch(base + '/search', post({}))).status, 405);
  const activity = await (await fetch(base + '/activity')).json();
  assert.equal(activity.length, 7);
  assert.ok(activity.every(m => !Object.hasOwn(m, 'clientRequestId')));
});

test('channel data and seeded thread contain three actual replies', async t => {
  const f = await fixture(t), base = await f.start();
  assert.equal((await (await fetch(`${base}/status`)).json()).status, 'ok');
  const channels = await (await fetch(`${base}/channels`)).json();
  assert.equal(channels.length, 4);
  const messages = await (await fetch(`${base}/channels/backend-core/messages`)).json();
  assert.equal(messages.length, 4);
  const replies = await (await fetch(`${base}/messages/m2/replies`)).json();
  assert.equal(messages.find(m => m.id === 'm2').replies, replies.length);
  assert.equal(replies.length, 3);
  assert.ok(replies.every(m => m.parentId === 'm2'));
});

test('message, code and thread posts survive server restart and remain scoped', async t => {
  const f = await fixture(t); let base = await f.start();
  const sent = await fetch(`${base}/channels/mobile-client/messages`, post({ text: '  Привет, команда!  ' }));
  assert.equal(sent.status, 201);
  const message = await sent.json();
  assert.equal(message.text, 'Привет, команда!');
  const code = await fetch(`${base}/channels/mobile-client/messages`, post({ text: 'Example', kind: 'code', code: 'fun main() = println("hello")' }));
  assert.equal(code.status, 201);
  const reply = await fetch(`${base}/messages/${message.id}/replies`, post({ text: 'Ответ' }));
  assert.equal(reply.status, 201);
  await f.stop(); base = await f.start();
  const messages = await (await fetch(`${base}/channels/mobile-client/messages`)).json();
  assert.equal(messages.length, 2);
  assert.equal(messages[0].replies, 1);
  const replies = await (await fetch(`${base}/messages/${message.id}/replies`)).json();
  assert.equal(replies[0].text, 'Ответ');
  assert.equal((await fetch(`${base}/messages/${replies[0].id}/replies`)).status, 404);
  assert.equal((await (await fetch(`${base}/channels/backend-core/messages`)).json()).length, 4);
});

test('invalid input, unsupported methods and oversized bodies do not mutate data', async t => {
  const f = await fixture(t), base = await f.start(), route = `${base}/channels/backend-core/messages`;
  for (const body of [{ text: ' ' }, { text: 1 }, [], null, { text: 'x', kind: 'build' }, { text: 'x', kind: 'code', code: '' }, { text: 'x'.repeat(4001) }]) {
    assert.equal((await fetch(route, post(body))).status, 400);
  }
  assert.equal((await fetch(route, { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{' })).status, 400);
  assert.equal((await fetch(route, { method: 'POST', body: 'hello' })).status, 415);
  assert.equal((await fetch(route, { method: 'DELETE' })).status, 405);
  assert.equal((await fetch(`${base}/channels/missing/messages`)).status, 404);
  assert.equal((await fetch(`${base}/missing`)).status, 404);
  assert.equal((await fetch(route, post({ text: 'x'.repeat(70000) }))).status, 413);
  assert.equal((await (await fetch(route)).json()).length, 4);
});

test('broken store is reported instead of silently erasing history', async t => {
  const f = await fixture(t);
  fs.writeFileSync(f.storePath, '{broken');
  assert.throws(() => createServer({ storePath: f.storePath }), SyntaxError);
  assert.equal(fs.readFileSync(f.storePath, 'utf8'), '{broken');
});

test('retry with the same key survives restart and cannot create duplicate messages', async t => {
  const f = await fixture(t);
  let base = await f.start();
  const options = { ...post({ text: 'Once only' }), headers: { 'content-type': 'application/json', 'idempotency-key': 'retry-test-1' } };
  const first = await (await fetch(`${base}/messages/m2/replies`, options)).json();
  await f.stop();
  base = await f.start();
  const replay = await fetch(`${base}/messages/m2/replies`, options);
  assert.equal(replay.status, 201);
  assert.equal((await replay.json()).id, first.id);
  assert.equal((await (await fetch(`${base}/messages/m2/replies`)).json()).length, 4);
  const conflict = await fetch(`${base}/messages/m2/replies`, { ...options, body: JSON.stringify({ text: 'Different message' }) });
  assert.equal(conflict.status, 409);
  assert.equal((await fetch(`${base}/channels/mobile-client/messages`, options)).status, 409);
  const channels = await (await fetch(`${base}/channels`)).json();
  assert.equal(channels.find(channel => channel.id === 'backend-core').subtitle, '1 member · 4 replies');
});

test('concurrent posts preserve all messages and exact code whitespace', async t => {
  const f = await fixture(t), base = await f.start();
  const source = '  fun main() {\n\tprintln(42)\n}\n';
  const responses = await Promise.all(Array.from({ length: 12 }, (_, index) => fetch(`${base}/channels/mobile-client/messages`, {
    ...post({ text: `Snippet ${index}`, kind: 'code', code: source }),
    headers: { 'content-type': 'application/json', 'idempotency-key': `concurrent-${index}` },
  })));
  assert.ok(responses.every(response => response.status === 201));
  await f.stop();
  const next = await f.start();
  const messages = await (await fetch(`${next}/channels/mobile-client/messages`)).json();
  assert.equal(messages.length, 12);
  assert.equal(new Set(messages.map(message => message.id)).size, 12);
  assert.ok(messages.every(message => message.code === source));
});

test('a temporary Windows sharing lock still permits an atomic message write', {
  skip: process.platform !== 'win32',
}, async t => {
  const f = await fixture(t);
  const route = `${await f.start()}/channels/mobile-client/messages`;
  const rename = fs.renameSync;
  let blocked = false;
  t.mock.method(fs, 'renameSync', (source, destination) => {
    if (destination === f.storePath && !blocked) {
      blocked = true;
      throw Object.assign(new Error('Simulated sharing lock'), { code: 'EPERM' });
    }
    return rename(source, destination);
  });

  const text = 'Saved after a sharing lock';
  assert.equal((await fetch(route, post({ text }))).status, 201);
  assert.ok(blocked);
  assert.ok(JSON.parse(fs.readFileSync(f.storePath, 'utf8')).messages.some(message => message.text === text));
});

test('persistence failure does not publish an uncommitted message', async t => {
  const { JsonStore } = require('./src/json-store');
  const f = await fixture(t);
  await f.start(); await f.stop();
  const store = new JsonStore(f.storePath);
  const original = fs.readFileSync(f.storePath, 'utf8');
  store.persist = () => { throw new Error('Simulated disk write failure'); };
  const server = createServer({ store, logger: { error() {} } });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  const route = `http://127.0.0.1:${server.address().port}/channels/mobile-client/messages`;
  authorizeOrigin(route, f.owner.token);
  assert.equal((await fetch(route, post({ text: 'Must not be acknowledged' }))).status, 500);
  assert.equal((await (await fetch(route)).json()).length, 0);
  assert.equal(fs.readFileSync(f.storePath, 'utf8'), original);
});

test('invalid persisted references and duplicate records cannot start the API', async t => {
  const { seed } = require('./seed');
  const f = await fixture(t);
  for (const modify of [
    data => data.messages.push({ ...data.messages[0] }),
    data => { data.messages[0].channelId = 'missing-channel'; },
    data => { data.messages[1].parentId = 'missing-parent'; },
    data => { data.channels[0].members = -1; },
  ]) {
    const data = seed(); modify(data);
    const content = JSON.stringify(data);
    fs.writeFileSync(f.storePath, content);
    assert.throws(() => createServer({ storePath: f.storePath }), /Invalid store/);
    assert.equal(fs.readFileSync(f.storePath, 'utf8'), content);
  }
});

test('all routes reject unsupported methods and charset', async t => {
  const f = await fixture(t), base = await f.start();
  for (const route of ['/status', '/channels', '/channels/backend-core/messages', '/messages/m2/replies']) {
    assert.equal((await fetch(base + route, { method: 'DELETE' })).status, 405);
  }
  assert.equal((await fetch(`${base}/channels/backend-core/messages`, {
    method: 'POST', headers: { 'content-type': 'application/json; charset=latin1' }, body: '{}',
  })).status, 415);
});
