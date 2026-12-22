/* SPDX-License-Identifier: Apache-2.0 */
'use strict';

const assert = require('node:assert/strict');
const { performance } = require('node:perf_hooks');
const { setTimeout: sleep } = require('node:timers/promises');
const { clients, channelId, routes, config, summarize, withFixture } = require('./delivery-fixture');

const sends = 12;
const pauseMs = 1000;
const targetMs = 200;
const timeoutMs = 5000;

// Only dispatch complete UTF-8 SSE records. A TCP chunk may split or combine events.
function subscribe(http, options, onMessage, onError) {
  const ready = Promise.withResolvers();
  let connected = false;
  const fail = error => connected ? onError(error) : ready.reject(error);
  const req = http.get({ ...options, path: '/channels/' + channelId + '/events',
    headers: { ...options.headers, Accept: 'text/event-stream' } }, res => {
    res.on('error', fail);
    res.on('end', () => fail(new Error('Event stream ended unexpectedly')));
    if (res.statusCode !== 200 || !/^text\/event-stream(?:;|$)/i.test(res.headers['content-type'] ?? '')) {
      req.destroy(new Error('Unexpected event stream response: HTTP ' + res.statusCode));
      return;
    }
    res.setEncoding('utf8');
    let pending = '';
    res.on('data', chunk => {
      try {
        const records = (pending + chunk).split(/\r?\n\r?\n/);
        pending = records.pop();
        for (const record of records) {
          const lines = record.split(/\r?\n/);
          const type = lines.find(line => line.startsWith('event:'))?.slice(6).trim();
          if (type === 'ready') {
            assert.ok(!connected, 'Repeated ready event');
            connected = true;
            ready.resolve();
          } else if (type === 'message') {
            assert.ok(connected, 'Message before ready');
            const json = lines.filter(line => line.startsWith('data:')).map(line => line.slice(5)).join('\n');
            onMessage(JSON.parse(json));
          }
        }
      } catch (error) {
        req.destroy(error);
      }
    });
  });
  req.on('error', fail);
  const timer = setTimeout(() => req.destroy(new Error('No ready event')), timeoutMs);
  return ready.promise.finally(() => clearTimeout(timer));
}

async function measure({ agents, writerAgent, request, connection, http }) {
  const markers = new Map();
  const errors = [];
  let duplicates = 0;
  let finished = false;
  const onError = error => { if (!finished) errors.push(error.message); };

  function receive(index, message) {
    const marker = markers.get(message.text);
    assert.ok(marker && message.channelId === channelId && message.parentId === null, 'Unexpected message');
    assert.ok(typeof message.id === 'string' && message.id.length > 0, 'Missing message ID');
    // An event may arrive before the POST response. Verify both IDs even in that order.
    marker.id ??= message.id;
    assert.equal(message.id, marker.id, 'Inconsistent event ID');
    if (marker.samples.has(index)) {
      duplicates++;
      return;
    }
    marker.samples.set(index, performance.now() - marker.start);
    if (marker.samples.size === clients) marker.done.resolve();
  }

  // Every subscriber must see the initial history and receive its own ready event before POST #1.
  for (let offset = 0; offset < clients; offset += 50) {
    await Promise.all(agents.slice(offset, offset + 50).map(async (_, j) => {
      const index = offset + j;
      const channels = await request(index, routes[0]);
      assert.ok(channels.value.some(ch => ch.id === channelId));
      const history = await request(index, routes[1]);
      assert.equal(history.value.length, config.initialMessages);
      await subscribe(http, connection(index), message => receive(index, message), onError);
    }));
  }
  const connectionsAtStart = agents.reduce((n, agent) => n + Object.values(agent.sockets).flat().length, 0);
  assert.equal(connectionsAtStart, clients);
  assert.equal(errors.length, 0, 'Reader disconnected during setup');

  const start = performance.now();
  const ids = new Set();
  for (let i = 1; i <= sends; i++) {
    const text = 'Latency marker ' + i;
    const marker = { samples: new Map(), done: Promise.withResolvers() };
    markers.set(text, marker);
    marker.start = performance.now();
    const post = await request(0, routes[1], { text }, writerAgent);
    marker.postMs = post.duration;
    assert.equal(post.value.text, text);
    assert.ok(post.value.id && !ids.has(post.value.id), 'Missing or repeated POST ID');
    ids.add(post.value.id);
    marker.id ??= post.value.id;
    assert.equal(marker.id, post.value.id, 'Event ID differs from POST ID');
    await Promise.race([marker.done.promise, sleep(timeoutMs, null, { ref: false })]);
    // Include a final quiet period to detect late duplicate events as well.
    await sleep(pauseMs);
  }
  finished = true;

  const rounds = [...markers.values()];
  const samples = rounds.flatMap(marker => [...marker.samples.values()]);
  const missed = sends * clients - samples.length;
  const overLimit = samples.filter(ms => ms >= targetMs).length;
  const passed = !missed && !duplicates && !errors.length && !overLimit;
  console.log(JSON.stringify({
    config: { ...config, sends, pauseMs, timeoutMs, targetMs,
      metric: 'Start of POST to parsed SSE message on each subscribed connection' },
    results: {
      connectionsAtStart, elapsedMs: Math.round(performance.now() - start),
      post: summarize(rounds.map(marker => marker.postMs)), delivery: summarize(samples),
      perSend: rounds.map(marker => summarize([...marker.samples.values()])),
      missed, duplicates, errors: errors.length, firstError: errors[0], overLimit, passed,
    },
  }, null, 2));
  if (!passed) process.exitCode = 1;
}

withFixture(measure).catch(error => { console.error(error.message); process.exitCode = 1; });
