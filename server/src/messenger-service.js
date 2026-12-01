// SPDX-License-Identifier: Apache-2.0
'use strict';

const { randomUUID } = require('node:crypto');
const { ApiError } = require('./errors');
const { isId, validateMessage } = require('./validation');
const { avatarReference } = require('./avatar');

class MessengerService {
  constructor(store, clock = () => new Date(), auth) {
    this.store = store;
    this.clock = clock;
    this.auth = auth;
  }

  view(message) {
    const { clientRequestId, ...publicFields } = message;
    const author = message.authorId && this.auth?.users().find(user => user.id === message.authorId);
    return { ...publicFields, requestId: clientRequestId ?? null,
      authorAvatar: avatarReference(author),
      replies: this.store.data.messages.filter(item => item.parentId === message.id).length };
  }

  channels(context) {
    const workspaceCount = this.auth.workspaceMemberships(context.workspaceId).length;
    return this.store.data.channels.filter(channel => this.auth.canRead(channel, context))
      .map(channel => this.channelView(channel, workspaceCount));
  }

  channelView(channel, workspaceCount) {
    const count = this.store.data.messages.filter(item => item.channelId === channel.id && item.parentId !== null).length;
    const members = channel.direct ? channel.participantIds.length : workspaceCount;
    const subtitle = channel.subtitle
      .replace(/\b\d+ members?\b/, `${members} ${members === 1 ? 'member' : 'members'}`)
      .replace(/\d+ replies/, `${count} replies`);
    return { ...channel, members, subtitle };
  }

  createChannel(context, body) {
    this.auth.requireRole(context, ['admin']);
    const input = typeof body?.name === 'string' ? body.name.trim() : '';
    if (input.length < 2 || input.length > 40 || !/^[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*$/.test(input)) {
      throw new ApiError(400, 'Use 2–40 letters or digits separated by single hyphens');
    }
    const name = input.toLowerCase();
    const channels = this.store.data.channels;
    if (channels.some(channel => channel.workspaceId === context.workspaceId && !channel.direct &&
        channel.name.trim().toLowerCase() === name)) {
      throw new ApiError(409, 'A channel with this name already exists in the workspace');
    }
    const channel = {
      id: randomUUID(), name, subtitle: 'Team conversation', workspaceId: context.workspaceId,
      members: this.auth.workspaceMemberships(context.workspaceId).length, unread: 0, pinned: false,
    };
    this.store.replace({ ...this.store.data, channels: [...channels, channel] });
    return channel;
  }

  sharedChannelForAdmin(id, context) {
    this.auth.requireRole(context, ['admin']);
    const channel = this.auth.channel(id, context);
    if (channel.direct) throw new ApiError(400, 'Only shared channels can be pinned or deleted');
    return channel;
  }

  pinChannel(id, context, body) {
    const channel = this.sharedChannelForAdmin(id, context);
    if (typeof body?.pinned !== 'boolean') throw new ApiError(400, 'Provide pinned as true or false');
    const updated = { ...channel, pinned: body.pinned };
    if (updated.pinned !== channel.pinned) {
      this.store.replace({ ...this.store.data, channels: this.store.data.channels.map(item => item.id === id ? updated : item) });
    }
    return this.channelView(updated, this.auth.workspaceMemberships(context.workspaceId).length);
  }

  deleteChannel(id, context) {
    this.sharedChannelForAdmin(id, context);
    this.deleteHistory(message => message.channelId === id, id);
    return { status: 'deleted' };
  }

  deleteMessage(id, context) {
    this.auth.requireRole(context, ['admin']);
    const { messages, channels } = this.store.data;
    const target = messages.find(item => item.id === id);
    const channel = target && channels.find(item => item.id === target.channelId && this.auth.canRead(item, context));
    if (!channel) throw new ApiError(404, 'Message not found');
    this.deleteHistory(item => item.id === id || item.parentId === id);
    return { status: 'deleted' };
  }

  deleteHistory(shouldDelete, channelId) {
    const data = this.store.data;
    const removed = data.messages.filter(shouldDelete);
    const removedIds = new Set(removed.map(item => item.id));
    const messages = data.messages.filter(item => !removedIds.has(item.id));
    const filesRemoved = new Set(removed.map(item => item.attachmentId).filter(Boolean));
    for (const message of messages) filesRemoved.delete(message.attachmentId);
    const integrationsRemoved = new Set((data.integrations ?? [])
      .filter(item => item.channelId === channelId).map(item => item.id));
    // Keep a short record of deleted sends and webhook receipts, so delayed retries stay deleted.
    const requests = removed.filter(item => item.authorId && item.clientRequestId)
      .map(({ authorId, clientRequestId }) => ({ authorId, clientRequestId }));
    this.store.replace({ ...data, messages,
      channels: data.channels.filter(item => item.id !== channelId),
      files: (data.files ?? []).filter(item => item.channelId !== channelId && !filesRemoved.has(item.id)),
      integrations: (data.integrations ?? []).filter(item => !integrationsRemoved.has(item.id)),
      deliveries: (data.deliveries ?? []).filter(item => !integrationsRemoved.has(item.integrationId) &&
        !(channelId && removedIds.has(item.messageId)))
        .map(item => removedIds.has(item.messageId) ? { ...item, messageId: null } : item),
      deletedRequests: [...(data.deletedRequests ?? []), ...requests].slice(-1000),
    });
  }

  assertRequestNotDeleted(requestId, context) {
    if (context && requestId && (this.store.data.deletedRequests ?? [])
      .some(item => item.authorId === context.user.id && item.clientRequestId === requestId)) {
      throw new ApiError(409, 'The previous message for this Idempotency-Key was deleted');
    }
  }

  channelMembers(id, context) {
    const channel = this.auth.channel(id, context);
    return this.auth.members(context)
      .filter(member => !channel.direct || channel.participantIds.includes(member.id))
      .map(({ id, name, handle, role, avatar }) => ({ id, name, handle, role, avatar }));
  }

  destination(channelId, parentId = null, context) {
    if (parentId !== null) {
      const parent = this.store.data.messages.find(item => item.id === parentId && item.parentId === null);
      if (!parent) throw new ApiError(404, 'Thread not found');
      this.auth?.channel(parent.channelId, context);
      return { channelId: parent.channelId, parentId };
    }
    if (!this.store.data.channels.some(item => item.id === channelId)) throw new ApiError(404, 'Channel not found');
    this.auth?.channel(channelId, context);
    return { channelId, parentId: null };
  }

  messages(destination) {
    return this.store.data.messages.filter(item => item.channelId === destination.channelId && item.parentId === destination.parentId)
      .map(item => this.view(item));
  }

  send(destination, body, requestId, context) {
    const payload = validateMessage(body);
    if (requestId !== undefined && !isId(requestId)) throw new ApiError(400, 'Invalid Idempotency-Key');
    this.assertRequestNotDeleted(requestId, context);
    const previous = requestId && this.store.data.messages.find(item => item.clientRequestId === requestId &&
      (context ? item.authorId === context.user.id : !item.authorId));
    if (previous) {
      if (previous.channelId !== destination.channelId || previous.parentId !== destination.parentId ||
          previous.text !== payload.text || previous.kind !== payload.kind || previous.code !== payload.code) {
        throw new ApiError(409, 'Idempotency-Key was already used for another message');
      }
      return this.view(previous);
    }
    const now = this.clock().toISOString();
    const message = {
      id: randomUUID(), ...destination, author: 'Arseniy Kubinskiy', initials: 'AK',
      time: now.slice(11, 16), createdAt: now, ...payload,
      fileName: payload.kind === 'code' ? 'snippet.txt' : null,
      ...(requestId ? { clientRequestId: requestId } : {}),
    };
    if (context) {
      message.authorId = context.user.id;
      message.author = context.user.name;
      message.initials = context.user.name.split(/\s+/).slice(0, 2).map(part => part[0].toUpperCase()).join('');
    }
    this.store.append(message);
    return this.view(message);
  }
}

module.exports = { MessengerService };
