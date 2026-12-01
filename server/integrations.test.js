// SPDX-License-Identifier: Apache-2.0
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const { anonymousFetch, fetch, fixture, post, verifyAccount } = require('./test-support');

test('local webhook tests require workspace management and do not claim a provider delivery', async t => {
  const f = await fixture(t);
  let base = await f.start();
  const { id, webhookPath, signingToken } = await (await fetch(base + '/integrations', post({
    name: 'GitLab', channelId: 'devops-alerts', provider: 'gitlab',
  }))).json();
  assert.match(signingToken, /^whsec_/);
  assert.equal((await anonymousFetch(base + `/integrations/${id}/test`, { method: 'POST' })).status, 401);
  const member = await (await anonymousFetch(base + '/auth/register', post({
    name: 'Webhook Tester', email: 'hooktester@example.test', password: 'Webhook-test-password-2026',
  }))).json();
  await verifyAccount(base, member);
  const authorization = 'Bearer ' + member.token;
  const { code } = await (await fetch(base + '/workspaces/invites', { method: 'POST' })).json();
  const invitation = post({ code });
  assert.equal((await anonymousFetch(base + '/workspaces/join', {
    ...invitation, headers: { ...invitation.headers, authorization },
  })).status, 200);
  assert.equal((await anonymousFetch(base + `/integrations/${id}/test`, { method: 'POST',
    headers: { authorization, 'x-workspace-id': f.owner.workspaces[0].id },
  })).status, 403);
  const response = await fetch(base + `/integrations/${id}/test`, { method: 'POST' });
  assert.equal(response.status, 200);
  const item = await response.json();
  assert.equal(item.webhookPath, webhookPath);
  assert.ok(item.lastTestAt);
  assert.equal(item.lastReceivedAt, undefined);
  assert.equal(item.secret, undefined);
  assert.equal(item.signingToken, undefined);
  const messages = await (await fetch(base + '/channels/devops-alerts/messages')).json();
  assert.equal(messages[0].text, 'DevSync test delivery · GitLab');
  await f.stop();
  base = await f.start();
  const [stored] = await (await fetch(base + '/integrations')).json();
  assert.equal(stored.lastTestAt, item.lastTestAt);
  assert.equal(stored.lastReceivedAt, undefined);
  assert.equal(stored.signingToken, undefined);
});

test('GitLab standard webhook signatures bind raw content, timestamp and delivery id', async t => {
  const f = await fixture(t);
  const base = await f.start();
  const item = await (await fetch(base + '/integrations', post({
    name: 'Pipeline', channelId: 'devops-alerts', provider: 'gitlab',
  }))).json();
  const raw = JSON.stringify({ object_kind: 'pipeline', object_attributes: { status: 'success', ref: 'main' } });
  const now = Math.floor(Date.now() / 1000);
  const sign = (id, timestamp) => 'v1,' + crypto.createHmac('sha256', Buffer.from(item.signingToken.slice(6), 'base64'))
    .update(`${id}.${timestamp}.${raw}`).digest('base64');
  const send = (id, timestamp, signature = sign(id, timestamp), body = raw) => anonymousFetch(base + item.webhookPath, {
    method: 'POST', body, headers: { 'webhook-id': id, 'webhook-timestamp': String(timestamp),
      'webhook-signature': signature, 'x-gitlab-token': item.secret },
  });
  assert.equal((await send('test', now, 'v1,forged')).status, 401);
  assert.equal((await send('test', now, sign('test', now), raw + ' ')).status, 401);
  assert.equal((await send('other', now, sign('test', now))).status, 401);
  assert.equal((await send('old', now - 400)).status, 401);
  assert.equal((await (await send('test', now, 'v1,bad ' + sign('test', now))).json()).status, 'accepted');
  assert.equal((await (await send('test', now)).json()).status, 'duplicate');
  const [stored] = await (await fetch(base + '/integrations')).json();
  assert.ok(stored.lastReceivedAt);
  assert.equal(stored.lastTestAt, undefined);
  const messages = await (await fetch(base + '/channels/devops-alerts/messages')).json();
  assert.equal(messages.length, 1);
  assert.equal(messages[0].buildStatus, 'passed');
  assert.equal(messages[0].text, 'Pipeline · main · passed');
});
