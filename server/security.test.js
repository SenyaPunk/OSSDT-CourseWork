// SPDX-License-Identifier: Apache-2.0
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const crypto = require('node:crypto');
const { once } = require('node:events');
const { fixture, fetch, anonymousFetch, post, authorizeOrigin, verifyAccount } = require('./test-support');
const { createServer } = require('./index');
const { decryptExport } = require('./src/content-service');
const { JsonStore } = require('./src/json-store');

const credentials = (account, workspaceId) => ({ authorization: 'Bearer ' + account.token,
  ...(workspaceId ? { 'x-workspace-id': workspaceId } : {}) });
const as = (account, workspaceId, options = {}) => ({ ...options,
  headers: { ...options.headers, ...credentials(account, workspaceId) } });
async function register(base, name = 'Second Member') {
  const response = await anonymousFetch(base + '/auth/register', post({
    name, email: name.replaceAll(' ', '').toLowerCase() + '@example.test', password: 'Member-test-password-2026',
  }));
  assert.equal(response.status, 201);
  const account = await response.json();
  await verifyAccount(base, account);
  return account;
}
async function join(base, owner, member) {
  const invite = await (await fetch(base + '/workspaces/invites', { method: 'POST' })).json();
  const result = await fetch(base + '/workspaces/join', as(member, null, post({ code: invite.code })));
  assert.equal(result.status, 200);
  return (await result.json()).workspaceId;
}

test('all history, search, members, integrations and file routes require a real session', async t => {
  const f = await fixture(t), base = await f.start();
  for (const route of ['/channels', '/search?q=cache', '/activity', '/members', '/integrations',
    '/channels/backend-core/messages', '/channels/backend-core/members', '/messages/m2/replies',
    '/files/missing', '/auth/me', '/auth/sessions']) {
    assert.equal((await anonymousFetch(base + route)).status, 401, route);
  }
  assert.equal((await anonymousFetch(base + '/channels', { headers: { authorization: 'Bearer forged' } })).status, 401);
  const store = JSON.parse(fs.readFileSync(f.storePath, 'utf8'));
  assert.equal(store.users[0].password.algorithm, 'argon2id');
  assert.equal(JSON.stringify(store).includes(f.owner.token), false);
  assert.equal(JSON.stringify(store).includes('Owner-test-password-2026'), false);
  assert.equal(store.messages.length, 7);
  assert.ok(store.channels.every(channel => channel.workspaceId === f.owner.workspaces[0].id));
});

test('registration rejects bad input and duplicate concurrent accounts without claiming shared history', async t => {
  const f = await fixture(t), base = await f.start();
  assert.equal((await anonymousFetch(base + '/auth/register', post({ name: 'A', email: 'x', password: 'short' }))).status, 400);
  const request = post({ name: 'Concurrent User', email: 'same@example.test', password: 'Concurrent-test-2026' });
  const results = await Promise.all([anonymousFetch(base + '/auth/register', request), anonymousFetch(base + '/auth/register', request)]);
  assert.deepEqual(results.map(result => result.status).sort(), [201, 409]);
  const second = await results.find(result => result.status === 201).json();
  await verifyAccount(base, second);
  assert.notEqual(second.workspaces[0].id, f.owner.workspaces[0].id);
  const channels = await (await fetch(base + '/channels', as(second))).json();
  assert.ok(channels.every(channel => channel.id !== 'backend-core'));
  assert.deepEqual(await (await fetch(base + '/search?q=cache', as(second))).json(), []);
});

test('login persists sessions, wrong passwords fail, logout revokes and expiry is enforced', async t => {
  let now = Date.now();
  const f = await fixture(t, { clock: () => now }); let base = await f.start();
  const login = post({ email: 'OWNER@example.test', password: 'Owner-test-password-2026' });
  assert.equal((await anonymousFetch(base + '/auth/login', post({ email: 'owner@example.test', password: 'Wrong-password-2026' }))).status, 401);
  const session = await (await anonymousFetch(base + '/auth/login', login)).json();
  assert.equal(session.user.id, f.owner.user.id);
  await f.stop(); base = await f.start();
  assert.equal((await fetch(base + '/auth/me', as(session))).status, 200);
  assert.equal((await fetch(base + '/auth/logout', as(session, null, { method: 'POST' }))).status, 200);
  assert.equal((await fetch(base + '/auth/me', as(session))).status, 401);
  now += 8 * 86400000;
  assert.equal((await fetch(base + '/auth/me')).status, 401);
});

test('invites are single-use; workspace membership and roles are checked on the server', async t => {
  const f = await fixture(t), base = await f.start(), member = await register(base), other = await register(base, 'Other Member');
  const workspace = f.owner.workspaces[0].id;
  assert.equal((await fetch(base + '/channels', as(member, workspace))).status, 403);
  const invite = await (await fetch(base + '/workspaces/invites', { method: 'POST' })).json();
  assert.match(invite.code, /^[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}$/);
  assert.equal(invite.expiresIn, 86400);
  assert.equal((await fetch(base + '/workspaces/join', as(member, null,
    post({ code: ` ${invite.code.toLowerCase().replace('-', ' ')} ` })))).status, 200);
  assert.equal((await fetch(base + '/workspaces/join', as(other, null, post({ code: invite.code })))).status, 404);
  assert.equal((await fetch(base + '/integrations', as(member, workspace, post({ name: 'Denied', channelId: 'backend-core' })))).status, 403);
  assert.equal((await fetch(base + '/export', as(member, workspace, post({})))).status, 403);
  assert.equal((await fetch(base + '/members/' + f.owner.user.id + '/role',
    { ...post({ role: 'developer' }), method: 'PATCH' })).status, 409);
  assert.equal((await fetch(base + '/members/' + member.user.id + '/role',
    { ...post({ role: 'lead' }), method: 'PATCH' })).status, 200);
  assert.equal((await fetch(base + '/workspaces/invites', as(member, workspace, { method: 'POST' }))).status, 201);
  assert.equal((await fetch(base + '/members/' + other.user.id + '/role',
    as(member, workspace, { ...post({ role: 'admin' }), method: 'PATCH' }))).status, 403);
});

test('pending invitation codes from the previous release remain case-sensitive', async t => {
  const f = await fixture(t);
  let base = await f.start();
  const member = await register(base);
  const code = 'Upper-and-lower_' + 'x'.repeat(27);
  assert.equal(code.length, 43);
  await f.stop();
  const store = new JsonStore(f.storePath);
  store.replace({ ...store.data, invites: [{ id: crypto.randomUUID(), workspaceId: f.owner.workspaces[0].id,
    codeHash: crypto.createHash('sha256').update(code).digest('hex'), expiresAt: Date.now() + 60000 }] });
  base = await f.start();
  const route = base + '/workspaces/join';
  assert.equal((await fetch(route, as(member, null, post({ code: code.toLowerCase() })))).status, 404);
  assert.equal((await fetch(route, as(member, null, post({ code })))).status, 200);
  assert.equal(JSON.parse(fs.readFileSync(f.storePath)).invites.length, 0);
});

test('authors and per-user idempotency come from the session; direct conversations stay private', async t => {
  const f = await fixture(t), base = await f.start(), member = await register(base), other = await register(base, 'Unrelated User');
  const workspace = await join(base, f.owner, member);
  await join(base, f.owner, other);
  const options = post({ text: 'Member message', author: 'Fake Owner', authorId: f.owner.user.id });
  options.headers['idempotency-key'] = 'same-key';
  const sent = await (await fetch(base + '/channels/backend-core/messages', as(member, workspace, options))).json();
  assert.equal(sent.author, member.user.name);
  assert.equal(sent.authorId, member.user.id);
  const own = await (await fetch(base + '/channels/backend-core/messages', options)).json();
  assert.notEqual(own.id, sent.id);
  const direct = await (await fetch(base + '/direct/' + member.user.id, { method: 'POST' })).json();
  const again = await (await fetch(base + '/direct/' + f.owner.user.id, as(member, workspace, { method: 'POST' }))).json();
  assert.equal(again.id, direct.id);
  const dm = await (await fetch(base + '/channels/' + direct.id + '/messages', post({ text: 'Private text' }))).json();
  assert.equal((await fetch(base + '/channels/' + direct.id + '/messages', as(other, workspace))).status, 404);
  const rosterRoute = base + '/channels/' + direct.id + '/members';
  assert.equal((await fetch(rosterRoute, as(other, workspace))).status, 404);
  const roster = await (await fetch(rosterRoute, as(member, workspace))).json();
  assert.deepEqual(roster.map(item => item.id).sort(), [member.user.id, f.owner.user.id].sort());
  assert.ok(roster.every(item => !('email' in item) && !('password' in item)));
  assert.equal((await fetch(base + '/messages/' + dm.id + '/replies', as(other, workspace))).status, 404);
  assert.deepEqual(await (await fetch(base + '/search?q=Private', as(other, workspace))).json(), []);
  assert.ok((await (await fetch(base + '/activity', as(other, workspace))).json()).every(item => item.id !== dm.id));
});

test('only verified workspace admins can create uniquely named channels that persist across restart', async t => {
  const f = await fixture(t);
  let base = await f.start();
  const member = await register(base);
  const workspace = await join(base, f.owner, member);
  const create = name => post({ name });
  assert.equal((await anonymousFetch(base + '/channels', create('unauthorized'))).status, 401);
  assert.equal((await fetch(base + '/channels', as(member, workspace, create('developer-denied')))).status, 403);
  const promoted = await fetch(base + '/members/' + member.user.id + '/role',
    { ...post({ role: 'lead' }), method: 'PATCH' });
  assert.equal(promoted.status, 200);
  assert.equal((await fetch(base + '/channels', as(member, workspace, create('lead-denied')))).status, 403);

  for (const name of [null, 'x', 'a'.repeat(41), 'two words', 'two--dashes', '-prefix', 'Kelvin']) {
    assert.equal((await fetch(base + '/channels', create(name))).status, 400, String(name));
  }
  assert.equal((await fetch(base + '/channels', create(' BACKEND-CORE '))).status, 409);

  const responses = await Promise.all([
    fetch(base + '/channels', create(' Release-Notes ')),
    fetch(base + '/channels', create('release-notes')),
  ]);
  assert.deepEqual(responses.map(response => response.status).sort(), [201, 409]);
  const created = await responses.find(response => response.status === 201).json();
  assert.equal(created.name, 'release-notes');
  assert.equal(created.workspaceId, workspace);
  assert.equal(created.members, 2);

  const otherWorkspace = member.workspaces[0].id;
  assert.equal((await fetch(base + '/channels', as(member, otherWorkspace, create('release-notes')))).status, 201);
  assert.equal((await fetch(base + '/channels/' + created.id + '/members', as(member, otherWorkspace))).status, 404);

  await f.stop();
  base = await f.start();
  const visible = await (await fetch(base + '/channels', as(member, workspace))).json();
  assert.deepEqual(visible.filter(channel => channel.name === created.name), [created]);
  assert.equal(visible.find(channel => channel.id === 'backend-core').members, 2);
  const roster = await (await fetch(base + '/channels/' + created.id + '/members', as(member, workspace))).json();
  assert.deepEqual(roster.map(({ id, role }) => ({ id, role })), [
    { id: f.owner.user.id, role: 'admin' },
    { id: member.user.id, role: 'lead' },
  ]);
  assert.equal((await fetch(base + '/channels/' + created.id + '/messages',
    as(member, workspace, post({ text: 'Release notes are ready' })))).status, 201);
});

test('a legacy direct channel reports only its stored participant', async t => {
  const f = await fixture(t);
  let base = await f.start();
  const member = await register(base);
  const workspace = await join(base, f.owner, member);
  await f.stop();
  const store = new JsonStore(f.storePath);
  store.replace({ ...store.data, channels: [...store.data.channels, {
    id: 'legacy-dm', name: 'Legacy private history', subtitle: '12 members', members: 12,
    unread: 0, pinned: false, workspaceId: workspace, direct: true,
    participantIds: [f.owner.user.id], legacy: true,
  }] });
  base = await f.start();
  const visible = await (await fetch(base + '/channels')).json();
  const channel = visible.find(item => item.id === 'legacy-dm');
  assert.equal(channel.members, 1);
  assert.equal(channel.subtitle, '1 member');
  const route = base + '/channels/legacy-dm/members';
  assert.deepEqual((await (await fetch(route)).json()).map(item => item.id), [f.owner.user.id]);
  assert.equal((await fetch(route, as(member, workspace))).status, 404);
});

test('moderation requires admin access and persists channel pins and deletion of related data', async t => {
  const f = await fixture(t);
  let base = await f.start();
  const member = await register(base);
  const workspace = await join(base, f.owner, member);
  const channel = await (await fetch(base + '/channels', post({ name: 'Moderated' }))).json();
  const patch = pinned => ({ ...post({ pinned }), method: 'PATCH' });
  const remove = { method: 'DELETE' };
  const channelPath = '/channels/' + channel.id;
  const original = post({ text: 'Parent' });
  original.headers['idempotency-key'] = 'moderated-parent';
  const parent = await (await fetch(base + channelPath + '/messages', as(member, workspace, original))).json();
  const replyFile = post({ name: 'reply.txt', data: Buffer.from('test reply').toString('base64'), text: '' });
  replyFile.headers['idempotency-key'] = 'moderated-reply';
  const messagePath = '/messages/' + parent.id;
  const reply = await (await fetch(base + messagePath + '/files', replyFile)).json();
  const filePath = '/files/' + reply.attachmentId;

  assert.equal((await anonymousFetch(base + channelPath, remove)).status, 401);
  assert.equal((await fetch(base + channelPath, as(member, workspace, patch(true)))).status, 403);
  assert.equal((await fetch(base + channelPath, as(member, workspace, remove))).status, 403);
  assert.equal((await fetch(base + messagePath, as(member, workspace, remove))).status, 403);
  const otherWorkspace = member.workspaces[0].id;
  assert.equal((await fetch(base + channelPath, as(member, otherWorkspace, remove))).status, 404);
  assert.equal((await fetch(base + messagePath, as(member, otherWorkspace, remove))).status, 404);
  assert.equal((await fetch(base + channelPath, patch('true'))).status, 400);
  assert.equal((await (await fetch(base + channelPath, patch(true))).json()).pinned, true);
  assert.equal((await (await fetch(base + channelPath, patch(false))).json()).pinned, false);
  assert.equal((await (await fetch(base + channelPath, patch(true))).json()).pinned, true);
  assert.deepEqual(await (await fetch(base + messagePath, remove)).json(), { status: 'deleted' });
  assert.equal((await fetch(base + messagePath + '/replies')).status, 404);
  assert.equal((await fetch(base + filePath)).status, 404);
  assert.equal((await fetch(base + channelPath + '/messages', as(member, workspace, original))).status, 409);
  assert.equal((await fetch(base + channelPath + '/files', replyFile)).status, 409);

  const attached = await (await fetch(base + channelPath + '/files', {
    ...replyFile, headers: { ...replyFile.headers, 'idempotency-key': 'channel-file' },
  })).json();
  const integration = await (await fetch(base + '/integrations',
    post({ channelId: channel.id, provider: 'generic', name: 'Moderated integration' }))).json();
  const raw = JSON.stringify({ text: 'one build notification' });
  const hook = { method: 'POST', body: raw, headers: { 'content-type': 'application/json',
    'x-hub-signature-256': 'sha256=' + crypto.createHmac('sha256', integration.secret).update(raw).digest('hex'),
    'x-delivery-id': 'moderated-delivery' } };
  const delivered = await (await anonymousFetch(base + integration.webhookPath, hook)).json();
  assert.equal(delivered.status, 'accepted');
  assert.equal((await fetch(base + '/messages/' + delivered.messageId, remove)).status, 200);
  assert.equal((await (await anonymousFetch(base + integration.webhookPath, hook)).json()).status, 'duplicate');
  assert.equal((await (await fetch(base + channelPath + '/messages')).json()).some(item => item.id === delivered.messageId), false);
  await f.stop();
  base = await f.start();
  assert.equal((await (await fetch(base + '/channels')).json()).find(item => item.id === channel.id).pinned, true);
  assert.equal((await (await anonymousFetch(base + integration.webhookPath, hook)).json()).status, 'duplicate');
  assert.deepEqual(await (await fetch(base + channelPath, remove)).json(), { status: 'deleted' });
  assert.equal((await fetch(base + channelPath + '/messages')).status, 404);
  assert.equal((await fetch(base + '/files/' + attached.attachmentId)).status, 404);
  assert.equal((await anonymousFetch(base + integration.webhookPath, hook)).status, 404);
  const saved = new JsonStore(f.storePath).data;
  assert.ok(saved.messages.every(item => item.channelId !== channel.id));
  assert.ok(saved.integrations.every(item => item.channelId !== channel.id));
  assert.ok(saved.deliveries.every(item => item.integrationId !== integration.id));
});

test('profile photo is private to the workspace, survives restart and is removable', async t => {
  const f = await fixture(t);
  let base = await f.start();
  const pngAsJpeg = { method: 'PUT', headers: { 'content-type': 'image/jpeg' }, body: Buffer.from('not a JPEG') };
  assert.equal((await fetch(base + '/auth/profile/avatar', pngAsJpeg)).status, 400);
  const jpeg = Buffer.from('/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAAEAAQBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAABv/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVP/Z', 'base64');
  const upload = { ...pngAsJpeg, body: jpeg };
  assert.equal((await anonymousFetch(base + '/auth/profile/avatar', upload)).status, 401);
  const uploaded = await fetch(base + '/auth/profile/avatar', upload);
  assert.equal(uploaded.status, 200);
  const { avatar } = await uploaded.json();
  assert.match(avatar.revision, /^[a-f0-9]{64}$/);
  assert.equal(avatar.data, undefined);
  const route = '/members/' + f.owner.user.id + '/avatar?v=' + avatar.revision;
  const workspace = f.owner.workspaces[0].id;
  const member = await register(base);
  assert.equal((await anonymousFetch(base + route, as(member, member.workspaces[0].id))).status, 404);
  assert.equal(await join(base, f.owner, member), workspace);
  const acknowledged = await (await fetch(base + '/channels/backend-core/messages', post({ text: 'Updated profile photo' }))).json();
  assert.deepEqual(acknowledged.authorAvatar, avatar);
  await f.stop();
  base = await f.start();
  const downloaded = await anonymousFetch(base + route, as(member, workspace));
  assert.equal(downloaded.headers.get('content-type'), 'image/jpeg');
  assert.deepEqual(Buffer.from(await downloaded.arrayBuffer()), jpeg);
  const removed = await fetch(base + '/auth/profile/avatar', { method: 'DELETE' });
  assert.equal(removed.status, 200);
  assert.equal((await removed.json()).avatar, undefined);
  assert.equal((await anonymousFetch(base + route, as(member, workspace))).status, 404);
});

test('profile edits are persisted, handles are unique and all-device logout revokes sessions', async t => {
  const f = await fixture(t), base = await f.start(), member = await register(base);
  const changed = await fetch(base + '/auth/profile', { ...post({ name: 'Updated Owner', handle: 'engineer', status: 'Away' }), method: 'PATCH' });
  assert.equal(changed.status, 200);
  assert.equal((await (await fetch(base + '/auth/me')).json()).user.name, 'Updated Owner');
  assert.equal((await fetch(base + '/auth/profile', as(member, null,
    { ...post({ name: 'Another Name', handle: 'ENGINEER', status: 'Online' }), method: 'PATCH' }))).status, 409);
  const logged = await (await anonymousFetch(base + '/auth/login',
    post({ email: 'owner@example.test', password: 'Owner-test-password-2026' }))).json();
  const sessions = await (await fetch(base + '/auth/sessions')).json();
  assert.equal(sessions.length, 2);
  assert.ok(sessions.every(item => !item.token && !item.tokenHash));
  assert.equal((await fetch(base + '/auth/logout-all', { method: 'POST' })).status, 200);
  assert.equal((await fetch(base + '/auth/me', as(logged))).status, 401);
  assert.equal((await fetch(base + '/auth/me')).status, 401);
});

test('email adapter never leaks codes; verification/reset are expiring single-use and reset revokes sessions', async t => {
  const delivered = [];
  const f = await fixture(t, { unverifiedOwner: true, mail: async message => delivered.push(message) }), base = await f.start();
  const verification = await fetch(base + '/auth/verify', { method: 'POST' });
  assert.equal(verification.status, 200);
  assert.ok(!(await verification.text()).includes(delivered[0].text.split(': ').at(-1)));
  const verifyCode = delivered[0].text.match(/\b\d{6}\b/)[0];
  assert.equal((await fetch(base + '/auth/verify/confirm', post({ code: verifyCode }))).status, 200);
  assert.equal((await (await fetch(base + '/auth/me')).json()).user.verified, true);
  const unknown = await anonymousFetch(base + '/auth/reset', post({ email: 'unknown@example.test' }));
  assert.equal(unknown.status, 200);
  assert.equal(delivered.length, 1);
  assert.equal((await anonymousFetch(base + '/auth/reset', post({ email: 'owner@example.test' }))).status, 200);
  const resetCode = delivered[1].text.match(/\n\n([A-Za-z0-9_-]{43})\n/)[1];
  const reset = post({ code: resetCode, password: 'Replaced-password-2026' });
  assert.equal((await anonymousFetch(base + '/auth/reset/confirm', reset)).status, 200);
  assert.equal((await anonymousFetch(base + '/auth/reset/confirm', reset)).status, 400);
  assert.equal((await fetch(base + '/auth/me')).status, 401);
  assert.equal((await anonymousFetch(base + '/auth/login',
    post({ email: 'owner@example.test', password: 'Replaced-password-2026' }))).status, 200);
});

test('unconfigured mail fails clearly and repeated login requests are bounded', async t => {
  const f = await fixture(t, { mail: null }), base = await f.start();
  assert.equal((await anonymousFetch(base + '/auth/reset', post({ email: 'owner@example.test' }))).status, 503);
  const states = [];
  for (let i = 0; i < 11; i++) states.push((await anonymousFetch(base + '/auth/login',
    post({ email: 'absent@example.test', password: 'Never-accepted-2026' }))).status);
  assert.equal(states.at(-1), 429);
  assert.ok(states.slice(0, 10).every(status => status === 401));
});

test('signed webhook delivery survives restart, deduplicates and rejects forgery and old rotated secrets', async t => {
  const f = await fixture(t); let base = await f.start();
  const item = await (await fetch(base + '/integrations', post({ name: 'GitHub Actions', channelId: 'devops-alerts', provider: 'github' }))).json();
  assert.equal(item.state, 'active'); assert.equal(item.secret.length, 43);
  const publicItems = await (await fetch(base + '/integrations')).json();
  assert.equal(publicItems[0].secret, undefined);
  assert.equal(fs.readFileSync(f.storePath, 'utf8').includes(item.secret), false);
  const body = JSON.stringify({ workflow_run: { name: 'Unit tests', conclusion: 'success', head_sha: 'a'.repeat(40) } });
  const send = (secret, id = 'delivery-1', raw = body) => anonymousFetch(base + item.webhookPath, { method: 'POST', body: raw,
    headers: { 'x-github-delivery': id, 'x-hub-signature-256': 'sha256=' + crypto.createHmac('sha256', secret).update(raw).digest('hex') } });
  assert.equal((await send('wrong')).status, 401);
  const received = await (await send(item.secret)).json();
  assert.equal(received.status, 'accepted');
  await f.stop(); base = await f.start();
  assert.equal((await (await send(item.secret)).json()).status, 'duplicate');
  assert.equal((await send(item.secret, 'delivery-1', JSON.stringify({ text: 'changed' }))).status, 409);
  const messages = await (await fetch(base + '/channels/devops-alerts/messages')).json();
  assert.equal(messages.length, 1);
  assert.equal(messages[0].buildStatus, 'passed');
  const rotated = await (await fetch(base + '/integrations/' + item.id + '/rotate', { method: 'POST' })).json();
  assert.equal((await send(item.secret, 'delivery-2')).status, 401);
  assert.equal((await send(rotated.secret, 'delivery-2')).status, 200);
});

test('attachments preserve bytes, are idempotent, reject traversal and enforce workspace access', async t => {
  const f = await fixture(t), base = await f.start(), other = await register(base);
  const data = Buffer.from('  Привет\\n\\t42\\u0000', 'utf8');
  const options = post({ name: 'данные.txt', data: data.toString('base64'), text: 'File attached' });
  options.headers['idempotency-key'] = 'file-key';
  const sent = await fetch(base + '/channels/backend-core/files', options);
  assert.equal(sent.status, 201);
  const message = await sent.json();
  assert.equal(message.kind, 'file');
  assert.equal((await (await fetch(base + '/channels/backend-core/files', options)).json()).id, message.id);
  const file = await fetch(base + '/files/' + message.attachmentId);
  assert.equal(file.headers.get('content-type'), 'application/octet-stream');
  assert.deepEqual(Buffer.from(await file.arrayBuffer()), data);
  assert.equal((await fetch(base + '/files/' + message.attachmentId, as(other))).status, 404);
  assert.equal((await fetch(base + '/channels/backend-core/files', {
    ...options, body: JSON.stringify({ name: '../escape', data: 'YQ==', text: '' }) })).status, 400);
  assert.equal((await fetch(base + '/channels/backend-core/files', {
    ...options, body: JSON.stringify({ name: 'other.txt', data: 'YQ==', text: '' }) })).status, 409);
});

test('encrypted export includes only visible dated history and files and rejects wrong passwords', async t => {
  const f = await fixture(t), base = await f.start();
  const today = new Date().toISOString().slice(0, 10);
  const options = post({ name: 'export.txt', data: Buffer.from('export bytes').toString('base64'), text: '' });
  options.headers['idempotency-key'] = 'export-file';
  const file = await (await fetch(base + '/channels/backend-core/files', options)).json();
  const response = await fetch(base + '/export', post({ start: today, end: today, password: 'Export-passphrase-2026' }));
  assert.equal(response.status, 200);
  const envelope = await response.json();
  assert.equal(JSON.stringify(envelope).includes('export bytes'), false);
  const content = await decryptExport(envelope, 'Export-passphrase-2026');
  assert.ok(content.messages.some(item => item.id === file.id));
  assert.equal(content.files[0].data, Buffer.from('export bytes').toString('base64'));
  assert.equal(content.users, undefined); assert.equal(content.sessions, undefined); assert.equal(content.integrations, undefined);
  await assert.rejects(decryptExport(envelope, 'Wrong-password'));
  assert.equal((await fetch(base + '/export', post({ start: '2026-02-30', end: today, password: 'Export-passphrase-2026' }))).status, 400);
});

test('failed writes do not acknowledge accounts, integrations or attachments; invalid identities are not repaired', async t => {
  const f = await fixture(t); await f.start(); await f.stop();
  const store = new JsonStore(f.storePath), original = fs.readFileSync(f.storePath, 'utf8');
  store.persist = () => { throw new Error('Simulated disk failure'); };
  const server = createServer({ store, logger: { error() {} } });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  const base = 'http://127.0.0.1:' + server.address().port; authorizeOrigin(base, f.owner.token);
  assert.equal((await fetch(base + '/integrations', post({ name: 'CI', channelId: 'backend-core' }))).status, 500);
  assert.deepEqual(await (await fetch(base + '/integrations')).json(), []);
  assert.equal((await anonymousFetch(base + '/auth/register', post({
    name: 'Unsaved Account', email: 'unsaved@example.test', password: 'Unsaved-password-2026' }))).status, 500);
  assert.equal(store.data.users.length, 1);
  const data = JSON.parse(original); data.sessions[0].userId = 'missing';
  const corrupted = JSON.stringify(data); fs.writeFileSync(f.storePath, corrupted);
  assert.throws(() => createServer({ storePath: f.storePath }), /Invalid store/);
  assert.equal(fs.readFileSync(f.storePath, 'utf8'), corrupted);
});

test('GitLab token authentication rejects incorrect secrets and preserves failed build status', async t => {
  const f = await fixture(t), base = await f.start();
  const item = await (await fetch(base + '/integrations', post({ name: 'GitLab CI', channelId: 'devops-alerts', provider: 'gitlab' }))).json();
  const headers = { 'x-gitlab-event-uuid': 'gitlab-delivery-1', 'x-gitlab-token': 'wrong' };
  const body = JSON.stringify({ object_kind: 'build', build_status: 'failed' });
  assert.equal((await anonymousFetch(base + item.webhookPath, { method: 'POST', body, headers })).status, 401);
  headers['x-gitlab-token'] = item.secret;
  assert.equal((await anonymousFetch(base + item.webhookPath, { method: 'POST', body, headers })).status, 200);
  const messages = await (await fetch(base + '/channels/devops-alerts/messages')).json();
  assert.equal(messages.at(-1).buildStatus, 'failed');
  const { smtpMailFromEnvironment } = require('./src/smtp-mail');
  assert.equal(smtpMailFromEnvironment({}), null);
  assert.throws(() => smtpMailFromEnvironment({ SMTP_HOST: 'localhost' }), /Configure SMTP/);
});
