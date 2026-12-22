// SPDX-License-Identifier: Apache-2.0
'use strict';

const { ApiError } = require('./errors');

const heartbeatMs = 12000;
const maxQueuedBytes = 256 * 1024;
const frame = (type, data = {}) => Buffer.from('event: ' + type + '\ndata: ' + JSON.stringify(data) + '\n\n');
const refresh = frame('refresh');

// Store records are immutable. Only compare the collections changed by this commit.
function changed(before, after) {
  if (before === after) return [];
  const old = new Set(before);
  const added = after.filter(record => !old.delete(record));
  return [...old, ...added];
}

class ChannelEvents {
  constructor(store, auth, service, logger) {
    this.auth = auth;
    this.service = service;
    this.clients = new Set();
    this.unsubscribe = store.onCommit((before, after) => {
      try {
        if (this.clients.size) this.publish(before, after);
      } catch (error) {
        // The commit already succeeded. Reconnect and reconcile from REST instead of
        // returning a failed POST or leaving clients on an incomplete stream.
        logger.error('Channel stream update failed:', error.message);
        this.disconnectAll();
      }
    });
    this.timer = setInterval(() => {
      for (const client of this.clients) {
        if (this.authorized(client)) this.write(client, ': keep-alive\n\n');
      }
    }, heartbeatMs).unref();
  }

  open(channelId, context, response) {
    const current = context();
    this.auth.channel(channelId, current);
    const sessionId = current.session.id;
    let active = 0;
    for (const client of this.clients) if (client.sessionId === sessionId) active++;
    if (active >= 5 || this.clients.size >= 2000) throw new ApiError(429, 'Too many open streams');

    const client = { channelId, sessionId, context, response };
    response.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'private, no-store, no-transform',
      'X-Content-Type-Options': 'nosniff',
      'X-Accel-Buffering': 'no',
    });
    response.once('close', () => this.clients.delete(client));
    response.once('error', () => this.disconnect(client));
    this.clients.add(client);
    // The client takes its REST snapshot after this barrier, including on reconnect.
    this.write(client, frame('ready'));
  }

  authorized(client) {
    try {
      const current = client.context();
      this.auth.channel(client.channelId, current);
      return current;
    } catch {
      this.disconnect(client);
      return null;
    }
  }

  write(client, bytes) {
    const { response } = client;
    // A slow device must not accumulate unbounded history in server memory.
    if (response.destroyed || response.writableEnded || response.writableLength > maxQueuedBytes) {
      this.clients.delete(client);
      response.destroy();
      return;
    }
    response.write(bytes);
  }

  publish(before, after) {
    const channels = changed(before.channels, after.channels);
    const members = changed(before.memberships, after.memberships);
    const recheck = before.sessions !== after.sessions || before.users !== after.users;
    const removed = new Set();
    const frames = new Map();
    if (before.messages !== after.messages) {
      const old = new Set(before.messages);
      for (const message of after.messages) {
        if (old.delete(message)) continue;
        const view = this.service.view(message);
        if (message.parentId) {
          view.parentReplies = after.messages.filter(item => item.parentId === message.parentId).length;
        }
        if (!frames.has(message.channelId)) frames.set(message.channelId, []);
        frames.get(message.channelId).push(frame('message', view));
      }
      for (const message of old) removed.add(message.channelId);
    }
    for (const client of this.clients) {
      const updates = frames.get(client.channelId);
      const deleted = removed.has(client.channelId);
      if (!updates && !deleted && !recheck && !channels.length && !members.length) continue;
      const current = this.authorized(client);
      if (!current) continue;
      if (updates) for (const bytes of updates) this.write(client, bytes);
      if (deleted || channels.some(item => this.auth.canRead(item, current)) ||
          members.some(item => item.workspaceId === current.workspaceId)) this.write(client, refresh);
    }
  }

  disconnect(client) {
    this.clients.delete(client);
    client.response.end();
  }

  disconnectAll() {
    for (const client of this.clients) this.disconnect(client);
  }

  close() {
    clearInterval(this.timer);
    this.unsubscribe();
    this.disconnectAll();
  }
}

module.exports = { ChannelEvents };
