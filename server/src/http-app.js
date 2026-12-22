// SPDX-License-Identifier: Apache-2.0
'use strict';
const http = require('node:http');
const path = require('node:path');
const { ApiError } = require('./errors');
const { JsonStore } = require('./json-store');
const { AuthService } = require('./auth-service');
const { ContentService } = require('./content-service');
const { MessengerService } = require('./messenger-service');
const { ChannelEvents } = require('./channel-events');
const { DiscoveryService } = require('./discovery-service');
const { GitHubDeviceFlow } = require('./github-device');
const { MAX_BODY_BYTES } = require('./validation');
const { MAX_AVATAR_BYTES } = require('./avatar');

function readRaw(request, limit = MAX_BODY_BYTES) {
  return new Promise((resolve, reject) => {
    let size = 0, done = false;
    const chunks = [];
    const fail = error => { if (!done) { done = true; chunks.length = 0; reject(error); } };
    request.on('data', chunk => {
      if (done) return;
      size += chunk.length;
      if (size > limit) return fail(new ApiError(413, 'Request body too large'));
      chunks.push(chunk);
    });
    request.on('end', () => { if (!done) { done = true; resolve(Buffer.concat(chunks)); } });
    request.on('error', fail);
    request.on('aborted', () => fail(new ApiError(400, 'Request aborted')));
  });
}
async function readJson(request, limit) {
  if (!/^application\/json(?:\s*;\s*charset=utf-8)?\s*$/i.test(request.headers['content-type'] || '')) {
    throw new ApiError(415, 'Use application/json with UTF-8');
  }
  const bytes = await readRaw(request, limit);
  try { return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes)); }
  catch { throw new ApiError(400, 'Invalid UTF-8 JSON'); }
}

function createServer({ storePath = path.join(__dirname, '..', 'data', 'store.json'), store,
  logger = console, clock, mail = null, signingKey, githubProvider = null } = {}) {
  const database = store || new JsonStore(storePath);
  const auth = new AuthService(database, { clock, mail });
  const github = githubProvider ? new GitHubDeviceFlow({ provider: githubProvider, auth, clock }) : null;
  const service = new MessengerService(database, () => new Date(clock ? clock() : Date.now()), auth);
  const discovery = new DiscoveryService(database, service);
  const content = new ContentService(database, auth, service, signingKey);
  const events = new ChannelEvents(database, auth, service, logger);
  const server = http.createServer(async (request, response) => {
    function json(status, payload) {
      if (response.destroyed || response.writableEnded) return;
      response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8',
        'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' });
      response.end(JSON.stringify(payload));
    }
    const method = (...allowed) => { if (!allowed.includes(request.method)) throw new ApiError(405, 'Method not allowed'); };
    const identity = () => auth.authenticate(request.headers.authorization);
    const context = () => auth.context(request.headers.authorization, request.headers['x-workspace-id']);
    try {
      const url = new URL(request.url, 'http://localhost'), route = url.pathname;
      if (route === '/status') {
        method('GET');
        return json(200, { status: 'ok', mode: 'authenticated', emailAvailable: Boolean(mail), githubAvailable: Boolean(github) });
      }
      const githubRoute = /^\/auth\/github\/(start|poll|repositories|complete)$/.exec(route);
      if (githubRoute) {
        method('POST');
        if (!github) throw new ApiError(503, 'GitHub sign-in is not configured on this server.');
        const operation = githubRoute[1];
        const ip = request.socket.remoteAddress;
        if (operation === 'start') {
          auth.limit('github-start:' + ip, 8, 60000);
          return json(200, await github.start());
        }
        auth.limit('github-' + operation + ':' + ip, operation === 'poll' ? 120 : 20, 60000);
        const body = await readJson(request, 2048);
        return json(200, await github[operation](body));
      }
      if (route === '/auth/register' || route === '/auth/login') {
        method('POST'); auth.limit('identity:' + request.socket.remoteAddress);
        const body = await readJson(request);
        auth.limit('account:' + String(body?.email).slice(0, 254).toLowerCase(), 10, 300000);
        return json(route.endsWith('register') ? 201 : 200,
          route.endsWith('register') ? await auth.register(body) : await auth.login(body));
      }
      if (route === '/auth/verify/confirm') {
        method('POST'); identity();
        const body = await readJson(request);
        auth.limit('verify-code:' + identity().user.id, 10, 60000);
        return json(200, await auth.redeem(body, 'verify', identity()));
      }
      if (route === '/auth/reset' || route === '/auth/reset/confirm') {
        method('POST'); auth.limit('recovery:' + request.socket.remoteAddress, 5, 300000);
        const body = await readJson(request);
        return json(200, route === '/auth/reset' ? await auth.requestMail('reset', body?.email) :
          await auth.redeem(body, 'reset'));
      }
      if (route === '/auth/verify') {
        method('POST'); const current = identity();
        auth.limit('verify:' + current.user.id, 2, 60000);
        return json(200, await auth.requestMail('verify', current.user.email));
      }
      if (route === '/auth/me') { method('GET'); return json(200, auth.me(identity())); }
      if (route === '/auth/logout' || route === '/auth/logout-all') {
        method('POST'); return json(200, auth.logout(identity(), route.endsWith('logout-all')));
      }
      if (route === '/auth/profile') {
        method('PATCH'); const body = await readJson(request); return json(200, auth.profile(identity(), body));
      }
      if (route === '/auth/profile/avatar') {
        method('PUT', 'DELETE');
        const current = auth.requireVerified(identity());
        auth.limit('avatar:' + current.user.id, 10, 60000);
        if (request.method === 'DELETE') return json(200, auth.changeAvatar(current));
        if (request.headers['content-type']?.toLowerCase() !== 'image/jpeg') {
          throw new ApiError(415, 'Upload the avatar as image/jpeg');
        }
        const bytes = await readRaw(request, MAX_AVATAR_BYTES);
        return json(200, auth.changeAvatar(identity(), bytes));
      }
      const memberAvatar = /^\/members\/([A-Za-z0-9_-]+)\/avatar$/.exec(route);
      if (memberAvatar) {
        method('GET');
        const avatar = auth.memberAvatar(context(), memberAvatar[1], url.searchParams.get('v'));
        response.writeHead(200, { 'Content-Type': 'image/jpeg', 'Content-Length': avatar.length,
          'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' });
        return response.end(avatar);
      }
      if (route === '/auth/sessions') { method('GET'); return json(200, auth.sessionsView(identity())); }
      const sessionRoute = /^\/auth\/sessions\/([A-Za-z0-9_-]+)$/.exec(route);
      if (sessionRoute) {
        method('DELETE'); const current = identity();
        if (!auth.sessions().some(item => item.id === sessionRoute[1] && item.userId === current.user.id)) throw new ApiError(404, 'Session not found');
        database.replace({ ...database.data, sessions: auth.sessions().filter(item => item.id !== sessionRoute[1]) });
        return json(200, { status: 'revoked' });
      }
      if (route === '/workspaces') {
        method('GET', 'POST');
        if (request.method === 'GET') return json(200, auth.listWorkspaces(auth.requireVerified(identity()).user.id));
        const body = await readJson(request); return json(201, auth.createWorkspace(identity(), body));
      }
      if (route === '/workspaces/join') {
        method('POST'); const body = await readJson(request); return json(200, auth.join(identity(), body));
      }
      if (route === '/workspaces/invites') { method('POST'); return json(201, auth.createInvite(context())); }
      if (route === '/members') { method('GET'); return json(200, auth.members(context())); }
      const roleRoute = /^\/members\/([A-Za-z0-9_-]+)\/role$/.exec(route);
      if (roleRoute) { method('PATCH'); const body = await readJson(request); return json(200, auth.role(context(), roleRoute[1], body)); }
      const webhook = /^\/webhooks\/([A-Za-z0-9_-]+)$/.exec(route);
      if (webhook) {
        method('POST'); auth.limit('webhook:' + request.socket.remoteAddress, 120);
        const raw = await readRaw(request); return json(200, content.receiveWebhook(webhook[1], raw, request.headers));
      }
      if (route === '/channels') {
        method('GET', 'POST');
        if (request.method === 'GET') return json(200, service.channels(context()));
        auth.requireRole(context(), ['admin']);
        const body = await readJson(request);
        return json(201, service.createChannel(context(), body));
      }
      const stream = /^\/channels\/([A-Za-z0-9_-]+)\/events$/.exec(route);
      if (stream) {
        method('GET');
        return events.open(stream[1], context, response);
      }
      const manageChannel = /^\/channels\/([A-Za-z0-9_-]+)$/.exec(route);
      if (manageChannel) {
        method('PATCH', 'DELETE');
        if (request.method === 'DELETE') return json(200, service.deleteChannel(manageChannel[1], context()));
        auth.requireRole(context(), ['admin']);
        const body = await readJson(request);
        return json(200, service.pinChannel(manageChannel[1], context(), body));
      }
      const manageMessage = /^\/messages\/([A-Za-z0-9_-]+)$/.exec(route);
      if (manageMessage) {
        method('DELETE');
        return json(200, service.deleteMessage(manageMessage[1], context()));
      }
      const channelMembersRoute = /^\/channels\/([A-Za-z0-9_-]+)\/members$/.exec(route);
      if (channelMembersRoute) {
        method('GET');
        return json(200, service.channelMembers(channelMembersRoute[1], context()));
      }
      if (route === '/activity') {
        method('GET'); const ids = new Set(service.channels(context()).map(channel => channel.id));
        return json(200, database.data.messages.filter(item => ids.has(item.channelId)).slice(-100).reverse().map(item => service.view(item)));
      }
      if (route === '/search') { method('GET'); return json(200, discovery.search(url.searchParams, context())); }
      const directRoute = /^\/direct\/([A-Za-z0-9_-]+)$/.exec(route);
      if (directRoute) { method('POST'); return json(200, discovery.direct(directRoute[1], context())); }
      const integrationRoute = /^\/integrations\/([A-Za-z0-9_-]+)(?:\/(rotate|test))?$/.exec(route);
      if (integrationRoute) {
        const [, id, operation] = integrationRoute;
        method(operation ? 'POST' : 'DELETE');
        const current = context();
        if (operation === 'rotate') return json(200, content.rotate(current, id));
        if (operation === 'test') return json(200, content.testIntegration(current, id));
        return json(200, content.removeIntegration(current, id));
      }
      if (route === '/integrations') {
        method('GET', 'POST');
        if (request.method === 'GET') return json(200, content.integrations(context()));
        const body = await readJson(request); return json(201, content.createIntegration(context(), body));
      }
      if (route === '/export') {
        method('POST'); auth.requireRole(context(), ['admin']);
        const body = await readJson(request), result = await content.export(context(), body);
        auth.requireRole(context(), ['admin']);
        return json(200, result);
      }
      const fileRoute = /^\/files\/([A-Za-z0-9_-]+)$/.exec(route);
      if (fileRoute) {
        method('GET'); const file = content.file(context(), fileRoute[1]);
        response.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': file.size,
          'Content-Disposition': "attachment; filename*=UTF-8''" + encodeURIComponent(file.name),
          'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' });
        return response.end(Buffer.from(file.data, 'base64'));
      }
      const uploadRoute = /^\/(channels|messages)\/([^/]+)\/files$/.exec(route);
      if (uploadRoute) {
        method('POST'); context();
        const body = await readJson(request, 1500000), current = context();
        const destination = uploadRoute[1] === 'channels' ? service.destination(uploadRoute[2], null, current) : service.destination(null, uploadRoute[2], current);
        return json(201, content.upload(current, destination, body, request.headers['idempotency-key']));
      }
      const channelRoute = /^\/channels\/([^/]+)\/messages$/.exec(route);
      const threadRoute = /^\/messages\/([^/]+)\/replies$/.exec(route);
      if (!channelRoute && !threadRoute) throw new ApiError(404, 'Route not found');
      method('GET', 'POST');
      const destination = () => channelRoute ? service.destination(channelRoute[1], null, context()) : service.destination(null, threadRoute[1], context());
      if (request.method === 'GET') return json(200, service.messages(destination()));
      destination(); const body = await readJson(request);
      json(201, service.send(destination(), body, request.headers['idempotency-key'], context()));
    } catch (error) {
      if (!(error instanceof ApiError)) logger.error('API request failed:', error.message);
      json(error instanceof ApiError ? error.status : 500,
        { error: error instanceof ApiError ? error.message : 'Unable to complete request' });
    }
  });
  server.closeEventStreams = () => events.disconnectAll();
  server.once('close', () => { events.close(); github?.close(); });
  server.requestTimeout = 15000; server.headersTimeout = 10000; server.maxRequestsPerSocket = 100;
  return server;
}
module.exports = { createServer };
