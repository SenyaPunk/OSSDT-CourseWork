/* SPDX-License-Identifier: Apache-2.0 */
'use strict';

const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const { createHash, randomBytes } = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const { performance } = require('node:perf_hooks');
const { setTimeout: sleep } = require('node:timers/promises');

const clients = 500;
const cycles = 7;
const intervalMs = 2500;
const workspaceId = 'performance-workspace';
const channelId = 'performance-channel';
const routes = ['/channels', `/channels/${channelId}/messages`];
const projectRoot = path.resolve(__dirname, '..');
const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'devsync-cw-latency-'));
const storePath = path.join(directory, 'store.json');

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

const report = {
  config: { clients, cycles, intervalMs, workspaces: 1, channels: 1, initialMessages: 50,
    protocol: 'HTTP/1.1 TCP keep-alive via loopback, without Caddy and Android UI',
    host: { os: os.version(), arch: os.arch(), cpu: os.cpus()[0].model, logicalCpus: os.cpus().length,
      ramGiB: +(os.totalmem() / 2 ** 30).toFixed(1), node: process.version },
  },
  results: {},
};

function percentile(values, p) {
  const sorted = [...values].sort((a, b) => a - b);
  return +(sorted[Math.ceil(p * sorted.length) - 1] ?? NaN).toFixed(2);
}

function summarize(values) {
  return { samples: values.length, p50Ms: percentile(values, .5), p95Ms: percentile(values, .95),
    p99Ms: percentile(values, .99), maxMs: percentile(values, 1) };
}

async function main() {
  fs.writeFileSync(storePath, JSON.stringify(store), { flag: 'wx' });
  const serverFactory = path.join(projectRoot, 'server', 'src', 'http-app.js');
  const child = spawn(process.execPath, ['-e', `
    const api = require(process.argv[1]).createServer({ storePath: process.argv[2] });
    api.listen(0, '127.0.0.1', () => process.send({ port: api.address().port }));
    process.on('disconnect', () => { api.close(); api.closeAllConnections(); });
  `, serverFactory, storePath], { stdio: ['ignore', 'ignore', 'inherit', 'ipc'] });
  const agents = tokens.map(() => new http.Agent({ keepAlive: true, maxSockets: 1 }));
  const writerAgent = new http.Agent({ keepAlive: true, maxSockets: 1 });
  try {
    const port = await new Promise((resolve, reject) => {
      child.once('message', data => resolve(data.port));
      child.once('error', reject);
      child.once('exit', code => reject(new Error(`Probe server exited (${code})`)));
    });
    async function request(index, route, payload, agent = agents[index]) {
      const start = performance.now();
      return new Promise((resolve, reject) => {
        const body = payload && JSON.stringify(payload);
        const headers = { Authorization: `Bearer ${tokens[index]}`, 'X-Workspace-Id': workspaceId };
        if (body) {
          headers['Content-Type'] = 'application/json';
          headers['Content-Length'] = Buffer.byteLength(body);
        }
        const req = http.request({ host: '127.0.0.1', port, path: route,
          method: body ? 'POST' : 'GET', headers, agent, timeout: 5000 }, res => {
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

    // Warm up outside the measured interval, one reusable TCP socket for each reader.
    for (let i = 0; i < clients; i += 50) {
      await Promise.all(agents.slice(i, i + 50).map((_, j) => request(i + j, routes[0])));
    }
    report.results.connectionsAtStart = agents.reduce((count, agent) => count +
      Object.values(agent.freeSockets).flat().length, 0);
    assert.equal(report.results.connectionsAtStart, clients);

    const latencies = [[], []];
    const refreshLatency = [];
    const postLatency = [];
    const seen = new Map();
    const markers = new Map();
    const errors = [];
    const runStart = performance.now();
    const readers = tokens.map(async (_, i) => {
      const phaseMs = Math.floor(((i * 193) % clients) * intervalMs / clients);
      await sleep(phaseMs);
      for (let poll = 0; poll < cycles; poll++) {
        const refreshStart = performance.now();
        try {
          const list = await request(i, routes[0]);
          latencies[0].push(list.duration);
          assert.ok(list.value.some(ch => ch.id === channelId));
          const snapshot = await request(i, routes[1]);
          latencies[1].push(snapshot.duration);
          const receivedAt = performance.now();
          refreshLatency.push(receivedAt - refreshStart);
          for (const msg of snapshot.value) {
            if (markers.has(msg.text) && !seen.get(msg.text).has(i)) {
              seen.get(msg.text).set(i, receivedAt - markers.get(msg.text));
            }
          }
        } catch (error) { errors.push(error.message); }
        if (poll + 1 < cycles) await sleep(intervalMs);
      }
    });
    const writer = (async () => {
      for (const elapsed of [3300, 7135, 10730]) {
        await sleep(Math.max(0, elapsed - (performance.now() - runStart)));
        const text = `Latency marker ${elapsed}`;
        seen.set(text, new Map());
        markers.set(text, performance.now());
        try {
          const posted = await request(0, routes[1], { text }, writerAgent);
          postLatency.push(posted.duration);
          assert.equal(posted.value.text, text);
        } catch (error) { errors.push(error.message); }
      }
    })();
    await Promise.all([...readers, writer]);
    Object.assign(report.results, {
      elapsedMs: Math.round(performance.now() - runStart), getChannels: summarize(latencies[0]),
      getMessages: summarize(latencies[1]), refresh: summarize(refreshLatency), post: summarize(postLatency),
      delivery: summarize([...seen.values()].flatMap(values => [...values.values()])),
      receivedMarkers: [...seen.values()].map(values => values.size), errors: errors.length,
      firstError: errors[0],
    });
    console.log(JSON.stringify(report, null, 2));
    assert.deepEqual(report.results.receivedMarkers, [clients, clients, clients]);
    assert.equal(errors.length, 0);
  } finally {
    agents.forEach(agent => agent.destroy());
    writerAgent.destroy();
    if (child.connected) child.disconnect();
    await new Promise(resolve => {
      if (child.exitCode !== null || child.signalCode !== null) resolve();
      else child.once('exit', resolve);
    });
    for (const name of ['store.json', 'store.json.secrets-key']) {
      fs.rmSync(path.join(directory, name), { force: true });
    }
    fs.rmdirSync(directory);
  }
}

main().catch(error => { console.error(error.message); process.exitCode = 1; });
