// SPDX-License-Identifier: Apache-2.0
'use strict';

const { ApiError } = require('./errors');
const { validateIdentities } = require('./identity-validation');
const MAX_BODY_BYTES = 65536;
const isId = value => typeof value === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(value);
const githubRunPath = /^https:\/\/github\.com\/[A-Za-z0-9][A-Za-z0-9-]{0,38}\/(?!\.{1,2}\/)[A-Za-z0-9_.-]{1,100}\/actions\/runs\/[1-9][0-9]{0,19}$/;
const isGitHubRunUrl = value => typeof value === 'string' && value === value.trim() && githubRunPath.test(value);

function validateMessage(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) {
    throw new ApiError(400, 'Expected a JSON object');
  }
  if (typeof body.text !== 'string' || body.text.length > 4000) {
    throw new ApiError(400, 'Text must be a string of at most 4000 characters');
  }
  const kind = body.kind ?? 'text';
  if (!['text', 'code'].includes(kind)) throw new ApiError(400, 'Kind must be text or code');
  if (kind === 'text' && !body.text.trim()) throw new ApiError(400, 'Text must not be blank');
  if (kind === 'code' && (typeof body.code !== 'string' || !body.code.trim() || body.code.length > 40000)) {
    throw new ApiError(400, 'Code must contain 1 to 40000 characters');
  }
  return { text: body.text.trim(), kind, code: kind === 'code' ? body.code : null };
}

/** Validate persisted data before accepting traffic; never silently repair a damaged history. */
function validateStore(store) {
  const fail = () => { throw new Error('Invalid store: malformed records, duplicate ids or dangling references'); };
  if (!store || !Array.isArray(store.channels) || !Array.isArray(store.messages)) fail();
  const channels = new Set();
  for (const channel of store.channels) {
    if (!channel || !isId(channel.id) || channels.has(channel.id) ||
        typeof channel.name !== 'string' || !channel.name.trim() || typeof channel.subtitle !== 'string' ||
        !Number.isInteger(channel.members) || channel.members < 0 ||
        !Number.isInteger(channel.unread) || channel.unread < 0 || typeof channel.pinned !== 'boolean') fail();
    channels.add(channel.id);
  }
  const messages = new Map();
  const requests = new Set();
  for (const message of store.messages) {
    if (!message || !isId(message.id) || messages.has(message.id) || !channels.has(message.channelId) ||
        !(message.parentId === null || isId(message.parentId)) ||
        typeof message.author !== 'string' || !message.author.trim() || typeof message.initials !== 'string' ||
        typeof message.text !== 'string' || typeof message.time !== 'string' ||
        !/^\d{2}:\d{2}$/.test(message.time) || !['text', 'code', 'build', 'file'].includes(message.kind) ||
        !(message.code === null || typeof message.code === 'string') ||
        !(message.fileName === null || typeof message.fileName === 'string') ||
        (message.kind === 'code' && typeof message.code !== 'string') ||
        (message.githubRunUrl !== undefined && (message.kind !== 'build' || !isGitHubRunUrl(message.githubRunUrl))) ||
        (message.createdAt !== undefined && (typeof message.createdAt !== 'string' || !Number.isFinite(Date.parse(message.createdAt))))) fail();
    if (message.clientRequestId !== undefined) {
      const key = (message.authorId ?? 'legacy') + '/' + message.clientRequestId;
      if (!isId(message.clientRequestId) || requests.has(key)) fail();
      requests.add(key);
    }
    messages.set(message.id, message);
  }
  for (const message of messages.values()) {
    if (message.parentId === null) continue;
    const parent = messages.get(message.parentId);
    if (!parent || parent.parentId !== null || parent.channelId !== message.channelId) fail();
  }
  if (store.integrations !== undefined) {
    if (!Array.isArray(store.integrations)) fail();
    const ids = new Set();
    for (const item of store.integrations) {
      if (!item || !isId(item.id) || ids.has(item.id) || typeof item.name !== 'string' ||
          !item.name.trim() || item.name.length > 80 || !channels.has(item.channelId) ||
          !['unconfigured', 'active'].includes(item.state) ||
          [item.lastReceivedAt, item.lastTestAt].some(value => value !== undefined &&
            (typeof value !== 'string' || !Number.isFinite(Date.parse(value)))) ||
          (item.state === 'active' && (!['github', 'gitlab', 'generic'].includes(item.provider) ||
            !item.secret || typeof item.secret.data !== 'string' || typeof item.secret.iv !== 'string' || typeof item.secret.tag !== 'string'))) fail();
      ids.add(item.id);
    }
  }
  if (store.files !== undefined) {
    if (!Array.isArray(store.files)) fail();
    const ids = new Set();
    for (const file of store.files) {
      if (!file || !isId(file.id) || ids.has(file.id) || !channels.has(file.channelId) ||
          typeof file.name !== 'string' || !file.name || /[\\/\u0000-\u001f\u007f]/.test(file.name) ||
          file.name.length > 120 || file.mime !== 'application/octet-stream' ||
          !Number.isInteger(file.size) || file.size < 1 || file.size > 1048576 || typeof file.data !== 'string' ||
          file.data.length > 1398104 || Buffer.from(file.data, 'base64').length !== file.size ||
          require('node:crypto').createHash('sha256').update(Buffer.from(file.data, 'base64')).digest('hex') !== file.sha256) fail();
      ids.add(file.id);
    }
    for (const message of messages.values()) {
      if (message.kind !== 'file') continue;
      const file = store.files.find(item => item.id === message.attachmentId);
      if (!file || file.channelId !== message.channelId || message.fileName !== file.name || message.fileSize !== file.size) fail();
    }
  } else if ([...messages.values()].some(message => message.kind === 'file')) fail();
  if (store.deliveries !== undefined) {
    if (!Array.isArray(store.deliveries) || store.deliveries.length > 1000) fail();
    const keys = new Set();
    for (const item of store.deliveries) {
      const key = item?.integrationId + '/' + item?.deliveryId;
      if (!isId(item?.integrationId) || !isId(item?.deliveryId) || keys.has(key) ||
          (item.messageId !== null && !messages.has(item.messageId)) || !/^[a-f0-9]{64}$/.test(item.bodyHash)) fail();
      keys.add(key);
    }
  }
  if (store.deletedRequests !== undefined) {
    if (!Array.isArray(store.deletedRequests) || store.deletedRequests.length > 1000) fail();
    const keys = new Set();
    for (const item of store.deletedRequests) {
      const key = item?.authorId + '/' + item?.clientRequestId;
      if (!isId(item?.authorId) || !isId(item?.clientRequestId) || keys.has(key) || requests.has(key)) fail();
      keys.add(key);
    }
  }
  validateIdentities(store, fail, isId);
}

module.exports = { MAX_BODY_BYTES, isId, isGitHubRunUrl, validateMessage, validateStore };
