// SPDX-License-Identifier: Apache-2.0
'use strict';

const { createHash } = require('node:crypto');
const { ApiError } = require('./errors');

const MAX_AVATAR_BYTES = 48 * 1024;
const frameMarkers = new Set([0xc0, 0xc1, 0xc2]); // Baseline, extended and progressive JPEG.

function jpegAvatar(bytes) {
  if (!Buffer.isBuffer(bytes) || bytes.length < 16 || bytes.length > MAX_AVATAR_BYTES ||
      bytes.readUInt16BE(0) !== 0xffd8 || bytes.readUInt16BE(bytes.length - 2) !== 0xffd9) return false;
  let hasFrame = false;
  for (let position = 2; position + 4 <= bytes.length - 2;) {
    if (bytes[position++] !== 0xff) return false;
    while (bytes[position] === 0xff) position++;
    if (position + 2 >= bytes.length - 2) return false;
    const marker = bytes[position++], length = bytes.readUInt16BE(position);
    if (length < 2 || position + length > bytes.length - 2) return false;
    if (frameMarkers.has(marker)) {
      if (length < 11 || hasFrame || bytes[position + 2] !== 8) return false;
      const height = bytes.readUInt16BE(position + 3), width = bytes.readUInt16BE(position + 5);
      const channels = bytes[position + 7];
      if (width < 1 || width > 512 || height < 1 || height > 512 || ![1, 3].includes(channels) ||
          length !== 8 + 3 * channels) return false;
      hasFrame = true;
    }
    if (marker === 0xda) return hasFrame && length >= 8 && position + length < bytes.length - 2;
    position += length;
  }
  return false;
}

function githubAvatarUrl(githubId, advertisedUrl) {
  if (typeof githubId !== 'string' || !/^[1-9]\d{0,19}$/.test(githubId)) return undefined;
  let url;
  try { url = new URL(advertisedUrl); } catch { /* Existing accounts have only the GitHub id. */ }
  const trusted = url?.origin === 'https://avatars.githubusercontent.com' && !url.username && !url.password &&
    url.pathname === '/u/' + githubId && !url.hash;
  const version = trusted && url.searchParams.get('v');
  const avatar = new URL(`https://avatars.githubusercontent.com/u/${githubId}?s=128`);
  if (version && /^\d{1,12}$/.test(version)) avatar.searchParams.set('v', version);
  return avatar.href;
}

function avatarReference(user) {
  if (!user) return undefined;
  const revision = user.avatar?.revision;
  const githubUrl = githubAvatarUrl(user.githubId, user.githubAvatarUrl);
  return revision || githubUrl ? { userId: user.id, revision, githubUrl } : undefined;
}

function makeAvatar(bytes) {
  if (!jpegAvatar(bytes)) throw new ApiError(400, 'Choose a JPEG avatar up to 512 pixels and 48 KiB');
  return { revision: createHash('sha256').update(bytes).digest('hex'), data: bytes.toString('base64') };
}

function validStoredAvatar(avatar) {
  if (avatar === undefined) return true;
  if (!avatar || typeof avatar.revision !== 'string' || !/^[a-f0-9]{64}$/.test(avatar.revision) ||
      typeof avatar.data !== 'string' || avatar.data.length > Math.ceil(MAX_AVATAR_BYTES / 3) * 4) return false;
  const bytes = Buffer.from(avatar.data, 'base64');
  return jpegAvatar(bytes) && bytes.toString('base64') === avatar.data &&
    createHash('sha256').update(bytes).digest('hex') === avatar.revision;
}

module.exports = { MAX_AVATAR_BYTES, avatarReference, githubAvatarUrl, makeAvatar, validStoredAvatar };
