// SPDX-License-Identifier: Apache-2.0
'use strict';
const { githubAvatarUrl, validStoredAvatar } = require('./avatar');
const validGitHubId = value => typeof value === 'string' && /^[1-9]\d{0,19}$/.test(value);
const validGitHubRepository = value => value && typeof value === 'object' &&
  validGitHubId(value.id) && typeof value.fullName === 'string' &&
  /^[A-Za-z0-9_-]{1,100}\/[A-Za-z0-9_.-]{1,100}$/.test(value.fullName) &&
  !/\/\.{1,2}$/.test(value.fullName) && typeof value.private === 'boolean';

function validateIdentities(store, fail, isId) {
  if (store.schemaVersion === undefined) return;
  if (store.schemaVersion !== 2 || !['users', 'sessions', 'workspaces', 'memberships'].every(key => Array.isArray(store[key]))) fail();
  const unique = (items, field) => {
    const values = items.map(item => item?.[field]);
    if (values.some(value => !isId(value)) || new Set(values).size !== values.length) fail();
    return new Set(values);
  };
  const users = unique(store.users, 'id'), workspaces = unique(store.workspaces, 'id');
  const emails = new Set(), handles = new Set(), githubIds = new Set();
  for (const user of store.users) {
    const github = user.githubId !== undefined;
    const hasCredential = github ? validGitHubId(user.githubId) && !githubIds.has(user.githubId) &&
      user.verified === true && user.password === undefined : user.password?.algorithm === 'argon2id' &&
      /^[a-f0-9]{32}$/.test(user.password.salt) && /^[a-f0-9]{64}$/.test(user.password.hash);
    if (typeof user.email !== 'string' || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(user.email) ||
        emails.has(user.email) || typeof user.name !== 'string' || user.name.length < 2 || user.name.length > 80 ||
        typeof user.handle !== 'string' || !/^[A-Za-z0-9_]{3,30}$/.test(user.handle) || handles.has(user.handle.toLowerCase()) ||
        !['Online', 'Away', 'Do not disturb'].includes(user.status) || typeof user.verified !== 'boolean' ||
        !hasCredential || !validStoredAvatar(user.avatar) ||
        (user.githubAvatarUrl !== undefined && (!github || githubAvatarUrl(user.githubId, user.githubAvatarUrl) !== user.githubAvatarUrl))) fail();
    emails.add(user.email); handles.add(user.handle.toLowerCase());
    if (github) githubIds.add(user.githubId);
  }
  for (const workspace of store.workspaces) {
    if (typeof workspace.name !== 'string' || workspace.name.trim().length < 2 || workspace.name.length > 100 ||
        (workspace.githubRepository !== undefined && !validGitHubRepository(workspace.githubRepository))) fail();
  }
  const memberships = new Set();
  for (const item of store.memberships) {
    const key = item?.userId + '/' + item?.workspaceId;
    if (!users.has(item?.userId) || !workspaces.has(item?.workspaceId) || memberships.has(key) ||
        !['developer', 'lead', 'admin'].includes(item.role)) fail();
    memberships.add(key);
  }
  for (const id of workspaces) if (!store.memberships.some(item => item.workspaceId === id && item.role === 'admin')) fail();
  unique(store.sessions, 'id');
  const hashes = new Set();
  for (const item of store.sessions) {
    if (!users.has(item.userId) || !/^[a-f0-9]{64}$/.test(item.tokenHash) || hashes.has(item.tokenHash) ||
        !Number.isFinite(item.createdAt) || !Number.isFinite(item.expiresAt) || item.expiresAt <= item.createdAt) fail();
    hashes.add(item.tokenHash);
  }
  for (const channel of store.channels) {
    if (!workspaces.has(channel.workspaceId) || (channel.direct !== undefined && typeof channel.direct !== 'boolean')) fail();
    if (channel.direct && (!Array.isArray(channel.participantIds) || channel.participantIds.length < 1 ||
        channel.participantIds.length > 2 || new Set(channel.participantIds).size !== channel.participantIds.length ||
        channel.participantIds.some(id => !memberships.has(id + '/' + channel.workspaceId)))) fail();
  }
  for (const name of ['invites', 'actions']) {
    if (store[name] === undefined) continue;
    if (!Array.isArray(store[name])) fail();
    unique(store[name], 'id');
    for (const item of store[name]) {
      if (!/^[a-f0-9]{64}$/.test(item.codeHash) || !Number.isFinite(item.expiresAt)) fail();
      if (name === 'actions' && ((item.attempts !== undefined && (!Number.isInteger(item.attempts) || item.attempts < 0 || item.attempts > 4)) ||
          (item.sentAt !== undefined && (!Number.isFinite(item.sentAt) || item.sentAt >= item.expiresAt)))) fail();
      if (name === 'invites' ? !workspaces.has(item.workspaceId) : !users.has(item.userId) || !['verify', 'reset'].includes(item.kind)) fail();
      if (name === 'actions' && item.kind === 'reset' && !store.users.some(user => user.id === item.userId && user.password)) fail();
    }
  }
}
module.exports = { validateIdentities, validGitHubId, validGitHubRepository };
