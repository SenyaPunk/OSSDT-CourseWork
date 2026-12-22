/* SPDX-License-Identifier: Apache-2.0 */
'use strict';

const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const { createHash, randomBytes } = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
// Optional, isolated HTTPS proxy. Never target a real workspace or trust a global test CA.
const ca = process.argv[2] === '--ca' ? fs.readFileSync(process.argv[3]) : null;
const http = ca ? require('node:https') : require('node:http');
const { performance } = require('node:perf_hooks');

const clients = 500;
const workspaceId = 'performance-workspace';
const channelId = 'performance-channel';
const routes = ['/channels', `/channels/${channelId}/messages`];
const projectRoot = path.resolve(__dirname, '..');

const tokens = Array.from({ length: clients }, () => randomBytes(32).toString('base64url'));
const now = Date.now();
const users = tokens.map((_, i) => ({
  id: `u-${i}`, email: `test-${i}@example.test`, handle: `load_${i}`, name: `Load test user ${i}`,
  status: 'Online', verified: true, githubId: String(10000 + i),
}));
const store = {
  schemaVersion: 2,
  users,
  sessions: tokens.map((t, i) => ({
    id: `s-${i}`, userId: users[i].id, createdAt: now, expiresAt: now + 3600000,
    tokenHash: createHash('sha256').update(t).digest('hex'),
  })),
  workspaces: [{ id: workspaceId, name: 'Isolated load test' }],
  memberships: users.map((u, i) => ({ userId: u.id, workspaceId, role: i === 0 ? 'admin' : 'developer' })),
  channels: [{ id: channelId, workspaceId, name: 'load-test', subtitle: 'Isolated benchmark',
    members: clients, unread: 0, pinned: false }],
  messages: Array.from({ length: 50 }, (_, i) => ({
    id: `m-${i}`, channelId, parentId: null, authorId: users[i].id, author: users[i].name,
    initials: 'LT', time: '10:00', text: `Synthetic message ${i}`, kind: 'text', code: null, fileName: null,
  })),
};

const config = {
  clients, workspaces: 1, channels: 1, initialMessages: store.messages.length,
  protocol: ca ? 'HTTP/1.1 over TLS via local proxy, no Android UI' :
    'HTTP/1.1 TCP keep-alive via loopback, without Caddy and Android UI',
  host: { os: os.version(), arch: os.arch(), cpu: os.cpus()[0].model, logicalCpus: os.cpus().length,
    ramGiB: +(os.totalmem() / 2 ** 30).toFixed(1), node: process.version },
};

function percentile(values, p) {
  return +values[Math.ceil(p * values.length) - 1].toFixed(2);
}

function summarize(values) {
  if (!values.length) return { samples: 0 };
  const sorted = [...values].sort((a, b) => a - b);
  return { samples: values.length, p50Ms: percentile(sorted, .5), p95Ms: percentile(sorted, .95),
    p99Ms: percentile(sorted, .99), maxMs: percentile(sorted, 1) };
}

// Both benchmarks use the production HTTP server in a separate process with the same data.
async function withFixture(run) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'devsync-cw-latency-'));
  const storePath = path.join(directory, 'store.json');
  fs.writeFileSync(storePath, JSON.stringify(store), { flag: 'wx' });
  const serverFactory = path.join(projectRoot, 'server', 'src', 'http-app.js');
  const child = spawn(process.execPath, ['-e', `
    const api = require(process.argv[1]).createServer({ storePath: process.argv[2] });
    api.listen(Number(process.argv[3]), '127.0.0.1', () => process.send({ port: api.address().port }));
    process.on('disconnect', () => { api.close(); api.closeAllConnections(); });
  `, serverFactory, storePath, ca ? '18441' : '0'], { stdio: ['ignore', 'ignore', 'inherit', 'ipc'] });
  const agents = tokens.map(() => new http.Agent({ keepAlive: true, maxSockets: 1 }));
  const writerAgent = new http.Agent({ keepAlive: true, maxSockets: 1 });
  try {
    const port = await new Promise((resolve, reject) => {
      const deadline = setTimeout(() => reject(new Error('Probe server startup timed out')), 10000);
      child.once('message', data => { clearTimeout(deadline); resolve(data.port); });
      child.once('exit', () => clearTimeout(deadline));
      child.once('error', reject);
      child.once('exit', code => reject(new Error(`Probe server exited (${code})`)));
    });
    function connection(index, agent = agents[index]) {
      return { host: '127.0.0.1', port: ca ? 18443 : port, agent, ...(ca ? { ca } : {}),
        headers: { Authorization: `Bearer ${tokens[index]}`, 'X-Workspace-Id': workspaceId } };
    }
    async function request(index, route, payload, agent) {
      const start = performance.now();
      return new Promise((resolve, reject) => {
        const body = payload && JSON.stringify(payload);
        const options = connection(index, agent);
        const headers = options.headers;
        if (body) {
          headers['Content-Type'] = 'application/json';
          headers['Content-Length'] = Buffer.byteLength(body);
        }
        const req = http.request({ ...options, path: route,
          method: body ? 'POST' : 'GET', timeout: 5000 }, res => {
          const parts = [];
          res.on('data', part => parts.push(part));
          res.on('error', reject);
          res.on('end', () => {
            const duration = performance.now() - start;
            try {
              assert.equal(res.statusCode, body ? 201 : 200);
              resolve({ value: JSON.parse(Buffer.concat(parts)), duration });
            } catch (error) { reject(error); }
          });
        });
        req.on('timeout', () => req.destroy(new Error('Request timed out')));
        req.on('error', reject);
        req.end(body);
      });
    }

    return await run({ agents, writerAgent, request, connection, http });
  } finally {
    agents.forEach(agent => agent.destroy());
    writerAgent.destroy();
    if (child.connected) child.disconnect();
    const shutdown = setTimeout(() => child.kill(), 3000);
    await new Promise(resolve => {
      if (child.exitCode !== null || child.signalCode !== null) resolve();
      else child.once('exit', resolve);
    });
    clearTimeout(shutdown);
    for (const name of ['store.json', 'store.json.secrets-key']) {
      fs.rmSync(path.join(directory, name), { force: true });
    }
    fs.rmdirSync(directory);
  }
}

module.exports = { clients, channelId, routes, config, summarize, withFixture };
