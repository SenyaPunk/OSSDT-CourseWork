/* SPDX-License-Identifier: Apache-2.0 */
'use strict';

const assert = require('node:assert/strict');
const { performance } = require('node:perf_hooks');
const { setTimeout: sleep } = require('node:timers/promises');
const { clients, channelId, routes, config, summarize, withFixture } = require('./delivery-fixture');

const cycles = 7;
const intervalMs = 2500;
const report = { config: { ...config, cycles, intervalMs }, results: {} };

async function measure({ agents, writerAgent, request }) {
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
  const readers = agents.map(async (_, i) => {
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
}

withFixture(measure).catch(error => { console.error(error.message); process.exitCode = 1; });
