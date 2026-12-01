// SPDX-License-Identifier: Apache-2.0
'use strict';
const { randomUUID } = require('node:crypto');
const { ApiError } = require('./errors');
const { isId } = require('./validation');

// These are local configuration records. No URL/token is issued until a delivery adapter exists.
class DiscoveryService {
  constructor(store, messenger) {
    this.store = store;
    this.messenger = messenger;
  }

  search(parameters, context) {
    const query = parameters.get('q') ?? '';
    const filter = parameters.get('filter') ?? 'all';
    if (query.length > 200 || !['all', 'code', 'files', 'author'].includes(filter)) {
      throw new ApiError(400, 'Invalid search query or filter');
    }
    const terms = query.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean);
    if (!terms.length) return [];
    const visible = new Set(this.messenger.channels(context).map(channel => channel.id));
    return this.store.data.messages.filter(message => {
      if (!visible.has(message.channelId)) return false;
      if (filter === 'code' && message.kind !== 'code') return false;
      if (filter === 'files' && !message.fileName) return false;
      const text = (filter === 'author' ? message.author :
        filter === 'files' ? message.fileName :
        [message.author, message.text, message.code, message.fileName].filter(Boolean).join(' ')).toLocaleLowerCase();
      return terms.every(term => text.includes(term));
    }).slice(0, 100).map(message => this.messenger.view(message));
  }

  direct(person, context) {
    const target = this.messenger.auth.members(context).find(user => user.id === person && user.id !== context.user.id);
    if (!target) throw new ApiError(404, 'Workspace member not found');
    const participants = [context.user.id, person].sort();
    const existing = this.store.data.channels.find(channel => channel.workspaceId === context.workspaceId &&
      channel.direct && !channel.legacy && channel.participantIds?.length === 2 &&
      participants.every(id => channel.participantIds.includes(id)));
    if (existing) return existing;
    const channel = { id: randomUUID(), name: context.user.name + ' / ' + target.name,
      subtitle: 'Direct conversation', members: 2, unread: 0, pinned: false,
      workspaceId: context.workspaceId, participantIds: participants, direct: true };
    this.store.replace({ ...this.store.data, channels: [...this.store.data.channels, channel] });
    return channel;
  }

}
module.exports = { DiscoveryService };
