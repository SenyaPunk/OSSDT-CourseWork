// SPDX-License-Identifier: Apache-2.0
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const { fixture, anonymousFetch, fetch, post } = require('./test-support');
const { githubProviderFromEnvironment } = require('./src/github-device');

const config = { GITHUB_APP_CLIENT_ID: 'Iv1.fake-client-id', GITHUB_APP_SLUG: 'devsync-test' };
const deviceUri = 'https://github.com/login/device';
const defaultRepo = { id: 4321, name: 'release', full_name: 'octocat/release', private: true, description: 'hidden detail' };
const alice = { id: 1234, login: 'octocat', name: 'Octo Cat', email: 'octocat@example.test',
  avatar_url: 'https://avatars.githubusercontent.com/u/1234?v=4' };
const github = (base, operation, body = {}) => anonymousFetch(`${base}/auth/github/${operation}`, post(body));
const signed = session => ({ authorization: `Bearer ${session.token}`, 'x-workspace-id': session.workspaceId });
const read = (base, route, session) => anonymousFetch(base + route, { headers: signed(session) });

function simulatedGitHub(profiles = [alice]) {
  const devices = new Map();
  const tokens = new Map();
  const state = { count: 0, polls: 0, outcomes: [], repos: [defaultRepo], installations: [{ id: 100 }], deviceUri };
  const transport = async (url, request) => {
    const endpoint = new URL(url);
    assert.equal(request.redirect, 'error');
    if (endpoint.origin === 'https://github.com') {
      assert.equal(request.method, 'POST');
      assert.equal(request.body.get('client_id'), config.GITHUB_APP_CLIENT_ID);
      assert.equal(request.body.has('scope'), false);
      assert.equal(request.body.has('client_secret'), false);
      if (endpoint.pathname === '/login/device/code') {
        const profile = profiles[state.count] ?? profiles.at(-1);
        const deviceCode = `test-private-device-code-${++state.count}`;
        devices.set(deviceCode, profile);
        return Response.json({ device_code: deviceCode, user_code: 'OCTO-CATS', verification_uri: state.deviceUri, interval: 5, expires_in: 900 });
      }
      assert.equal(endpoint.pathname, '/login/oauth/access_token');
      assert.equal(request.body.get('grant_type'), 'urn:ietf:params:oauth:grant-type:device_code');
      const deviceCode = request.body.get('device_code');
      const profile = devices.get(deviceCode);
      assert.ok(profile);
      state.polls++;
      const outcome = state.outcomes.shift();
      if (outcome) return Response.json(outcome);
      const token = `ghu_fake_server_only_access_${state.polls}`;
      tokens.set(token, profile);
      return Response.json({ access_token: token, token_type: 'bearer', refresh_token: 'ghr_fake_refresh_server_only' });
    }
    assert.equal(endpoint.origin, 'https://api.github.com');
    const profile = tokens.get(request.headers.Authorization?.slice('Bearer '.length));
    assert.ok(profile);
    switch (endpoint.pathname) {
      case '/user': return Response.json(profile);
      case '/user/emails': return Response.json([
        { email: 'other@example.test', verified: true, primary: false },
        { email: profile.email, verified: profile.verified !== false, primary: true },
      ]);
      case '/user/installations': return Response.json({ installations: state.installations });
      case '/user/installations/100/repositories': return Response.json({ repositories: state.repos });
      default: assert.fail(`Unexpected GitHub route ${endpoint.pathname}`);
    }
  };
  return { provider: githubProviderFromEnvironment(config, transport), state };
}

async function clockedFixture(t, profiles) {
  const simulated = simulatedGitHub(profiles);
  let now = Date.parse('2026-11-27T10:00:00Z');
  const server = await fixture(t, { clock: () => now, githubProvider: simulated.provider });
  const base = await server.start();
  return { ...simulated, base, server, advance: seconds => { now += seconds * 1000; } };
}

async function authorize(base, advance) {
  const started = await github(base, 'start');
  assert.equal(started.status, 200);
  const data = await started.json();
  advance(data.interval);
  return { flowId: data.flowId, polled: await github(base, 'poll', { flowId: data.flowId }) };
}

test('GitHub advertises availability and stays disabled without configuration', async t => {
  const server = await fixture(t);
  const base = await server.start();
  assert.equal((await (await fetch(`${base}/status`)).json()).githubAvailable, false);
  assert.equal((await github(base, 'start')).status, 503);
  assert.equal(githubProviderFromEnvironment({}), null);
  assert.throws(() => githubProviderFromEnvironment({ ...config, GITHUB_APP_SLUG: '../escape' }), /GitHub App settings/);
  const enabled = await clockedFixture(t);
  assert.equal((await (await fetch(`${enabled.base}/status`)).json()).githubAvailable, true);
  enabled.state.deviceUri = 'https://example.test/login/device';
  assert.equal((await github(enabled.base, 'start')).status, 502);
});

test('GitHub device flow keeps codes and tokens server-side and honors poll timing', async t => {
  const { base, state, advance } = await clockedFixture(t);
  const start = await (await github(base, 'start')).json();
  assert.deepEqual(Object.keys(start).sort(), ['expiresIn', 'flowId', 'interval', 'userCode', 'verificationUri']);
  assert.equal(start.verificationUri, deviceUri);
  assert.notEqual(start.flowId, 'test-private-device-code-1');
  const body = { flowId: start.flowId };
  assert.equal((await github(base, 'repositories', body)).status, 403);
  assert.equal((await github(base, 'complete', body)).status, 403);
  assert.deepEqual(await (await github(base, 'poll', body)).json(), { status: 'pending', interval: 5 });
  assert.equal(state.polls, 0);
  advance(5);
  state.outcomes.push({ error: 'authorization_pending' }, { error: 'slow_down', interval: 12 });
  assert.deepEqual(await (await github(base, 'poll', body)).json(), { status: 'pending', interval: 5 });
  advance(5);
  assert.deepEqual(await (await github(base, 'poll', body)).json(), { status: 'pending', interval: 12 });
  advance(11);
  assert.deepEqual(await (await github(base, 'poll', body)).json(), { status: 'pending', interval: 1 });
  assert.equal(state.polls, 2);
  advance(1);
  assert.deepEqual(await (await github(base, 'poll', body)).json(), {
    status: 'authorized', login: 'octocat', hasWorkspaces: false,
    installationUrl: 'https://github.com/apps/devsync-test/installations/new',
  });
  assert.equal((await github(base, 'complete', body)).status, 400);
  advance(601);
  assert.equal((await github(base, 'poll', body)).status, 410);
});

test('repository selection creates one verified DevSync workspace and survives restart', async t => {
  const { base, advance, server } = await clockedFixture(t, [alice, { ...alice, login: 'renamed', email: 'new@example.test' }]);
  const { flowId, polled } = await authorize(base, advance);
  assert.equal(polled.status, 200);
  assert.equal((await github(base, 'complete', { flowId, repositoryId: '4321' })).status, 404);
  const list = await (await github(base, 'repositories', { flowId })).json();
  assert.deepEqual(list, [{ id: '4321', name: 'release', fullName: 'octocat/release', private: true }]);
  assert.equal((await github(base, 'complete', { flowId, repositoryId: '1111' })).status, 404);
  const done = await github(base, 'complete', { flowId, repositoryId: list[0].id });
  assert.equal(done.status, 200);
  const result = await done.json();
  assert.equal(result.user.email, alice.email);
  assert.equal(result.user.verified, true);
  assert.ok(result.token?.length === 43);
  assert.equal(result.workspaces.length, 1);
  assert.deepEqual(result.workspaces[0].githubRepository, { id: '4321', fullName: 'octocat/release', private: true });
  assert.deepEqual(result.user.avatar, {
    userId: result.user.id, githubUrl: 'https://avatars.githubusercontent.com/u/1234?s=128&v=4',
  });
  assert.equal(result.workspaces[0].id, result.workspaceId);
  assert.equal(result.workspaces[0].role, 'admin');
  assert.equal((await github(base, 'complete', { flowId })).status, 410);
  const stored = fs.readFileSync(server.storePath, 'utf8');
  assert.doesNotMatch(stored, /ghu_fake|ghr_fake|test-private-device-code|OCTO-CATS/);
  assert.ok(!stored.includes(result.token));
  const channels = await (await read(base, '/channels', result)).json();
  assert.deepEqual(channels.map(channel => channel.name), ['general']);
  await server.stop();
  const restarted = await server.start();
  const returning = await authorize(restarted, advance);
  assert.equal((await returning.polled.json()).hasWorkspaces, true);
  const second = await (await github(restarted, 'complete', { flowId: returning.flowId })).json();
  assert.equal(result.user.id, second.user.id);
  assert.equal(second.workspaceId, result.workspaceId);
  assert.equal(second.workspaces.length, 1);
  assert.notEqual(second.token, result.token);
  assert.equal((await read(restarted, '/channels', second)).status, 200);
  const login = await anonymousFetch(`${restarted}/auth/login`, post({ email: alice.email, password: 'Made-up-password1' }));
  assert.equal(login.status, 401);
});

test('repository authorization is checked again when a workspace is created', async t => {
  const { base, advance, state, server } = await clockedFixture(t);
  const { flowId, polled } = await authorize(base, advance);
  assert.equal(polled.status, 200);
  assert.equal((await github(base, 'repositories', { flowId })).status, 200);
  state.repos = [];
  const before = fs.readFileSync(server.storePath, 'utf8');
  assert.equal((await github(base, 'complete', { flowId, repositoryId: '4321' })).status, 403);
  assert.equal(fs.readFileSync(server.storePath, 'utf8'), before);
});

test('GitHub teammates can join only with an invite and email matches do not link accounts', async t => {
  const ownerEmail = 'owner@example.test';
  const profiles = [alice, { ...alice, id: 1235, email: 'second@example.test' },
    { ...alice, id: 1236, email: ownerEmail }, { ...alice, id: 1237, verified: false }];
  const { base, advance, state } = await clockedFixture(t, profiles);
  const first = await authorize(base, advance);
  assert.equal(first.polled.status, 200);
  await github(base, 'repositories', { flowId: first.flowId });
  const owner = await (await github(base, 'complete', { flowId: first.flowId, repositoryId: '4321' })).json();
  const inviteResponse = await anonymousFetch(`${base}/workspaces/invites`, { ...post({}), headers: signed(owner) });
  assert.equal(inviteResponse.status, 201);
  const invite = await inviteResponse.json();
  state.installations = [];
  const second = await authorize(base, advance);
  assert.equal(second.polled.status, 200);
  assert.deepEqual(await (await github(base, 'repositories', { flowId: second.flowId })).json(), []);
  const joinBody = { flowId: second.flowId, inviteCode: invite.code };
  const joins = await Promise.all([github(base, 'complete', joinBody), github(base, 'complete', joinBody)]);
  assert.ok(joins.some(response => response.status === 200));
  assert.ok(joins.some(response => [409, 410].includes(response.status)));
  const joined = await joins.find(response => response.ok).json();
  assert.equal(joined.workspaces[0].role, 'developer');
  assert.equal(joined.workspaceId, owner.workspaceId);
  const nextInvite = await anonymousFetch(`${base}/workspaces/invites`, { ...post({}), headers: signed(joined) });
  assert.equal(nextInvite.status, 403);
  const collision = await authorize(base, advance);
  assert.equal(collision.polled.status, 409);
  const badEmail = await authorize(base, advance);
  assert.equal(badEmail.polled.status, 403);
});
