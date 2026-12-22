// SPDX-License-Identifier: Apache-2.0
'use strict';
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { promisify } = require('node:util');
const { ApiError } = require('./errors');
const { digest, randomToken } = require('./auth-service');
const { isId, isGitHubRunUrl } = require('./validation');
const pbkdf2 = promisify(crypto.pbkdf2);
const MAX_FILE = 1024 * 1024;
const sha256 = value => crypto.createHash('sha256').update(value).digest('hex');
const webhookSignature = (secret, raw) => 'sha256=' + crypto.createHmac('sha256', secret).update(raw).digest('hex');
const gitlabKey = secret => Buffer.from(secret, 'base64url');
const gitlabSignature = (secret, id, timestamp, raw) => 'v1,' +
  crypto.createHmac('sha256', gitlabKey(secret)).update(`${id}.${timestamp}.`).update(raw).digest('base64');
const safeEqual = (actual, expected) => {
  if (typeof actual !== 'string') return false;
  const left = Buffer.from(actual), right = Buffer.from(expected);
  return left.length === right.length && crypto.timingSafeEqual(left, right);
};
const eventString = (value, limit) => typeof value === 'string' ? value.trim().slice(0, limit) : '';

function webhookMessage(provider, body, headers, test) {
  if (test) return { status: 'info', text: 'DevSync test delivery · ' + ({ github: 'GitHub', gitlab: 'GitLab', generic: 'Generic' }[provider]) };
  const run = body.workflow_run;
  const pipeline = body.object_kind === 'pipeline' ? body.object_attributes : null;
  const conclusion = run?.conclusion ?? pipeline?.status ?? body.build_status ?? body.status;
  const status = ['success', 'passed'].includes(conclusion) ? 'passed' :
    ['failure', 'failed', 'canceled', 'cancelled', 'timed_out', 'startup_failure'].includes(conclusion) ? 'failed' : 'info';
  if (provider === 'github' && headers['x-github-event'] === 'ping') {
    return { status: 'info', text: 'GitHub webhook connected' };
  }
  const githubEvent = headers['x-github-event'];
  const githubRunUrl = provider === 'github' && (githubEvent === undefined || githubEvent === 'workflow_run') &&
    isGitHubRunUrl(run?.html_url) ? run.html_url : undefined;
  if (typeof body.text === 'string') return { status, text: body.text.trim(), githubRunUrl };
  if (run && typeof run === 'object') {
    const commit = eventString(run.head_sha, 40);
    return { status, githubRunUrl,
      text: `Workflow ${eventString(run.name, 80) || 'build'} · ${status}${commit ? '\nCommit: ' + commit : ''}` };
  }
  if (body.object_kind === 'pipeline' || body.object_kind === 'build') {
    const name = eventString(pipeline?.name ?? body.build_name, 80);
    const ref = eventString(pipeline?.ref ?? body.ref, 100);
    const type = body.object_kind === 'pipeline' ? 'Pipeline' : 'Job';
    return { status, text: `${type}${name ? ' ' + name : ''}${ref ? ' · ' + ref : ''} · ${status}` };
  }
  if (eventString(body.ref, 100) && (headers['x-github-event'] === 'push' || body.object_kind === 'push')) {
    const ref = eventString(body.ref, 100).replace(/^refs\/(heads|tags)\//, '');
    const repository = eventString(body.repository?.full_name ?? body.project?.path_with_namespace, 100);
    return { status: 'info', text: `Push · ${ref}${repository ? ' · ' + repository : ''}` };
  }
  const kind = eventString(body.object_kind ?? headers['x-github-event'] ?? body.action, 100);
  return { status, text: 'Git/CI event · ' + (kind || status) };
}
function seal(data, key) {
  const iv = crypto.randomBytes(12), cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const encrypted = Buffer.concat([cipher.update(data), cipher.final()]);
  return { iv: iv.toString('base64'), data: encrypted.toString('base64'), tag: cipher.getAuthTag().toString('base64') };
}
function unseal(value, key) {
  const cipher = crypto.createDecipheriv('aes-256-gcm', key, Buffer.from(value.iv, 'base64'));
  cipher.setAuthTag(Buffer.from(value.tag, 'base64'));
  return Buffer.concat([cipher.update(Buffer.from(value.data, 'base64')), cipher.final()]);
}
function loadKey(store) {
  if (!store.storePath) return crypto.randomBytes(32); // In-memory failure-injection fixtures only.
  const file = store.storePath + '.secrets-key';
  try {
    const key = fs.readFileSync(file);
    if (key.length !== 32) throw new Error('Invalid secrets key; do not replace it');
    return key;
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    fs.mkdirSync(path.dirname(file), { recursive: true });
    const key = crypto.randomBytes(32);
    try { fs.writeFileSync(file, key, { flag: 'wx', mode: 0o600 }); return key; }
    catch (error) { if (error.code === 'EEXIST') return loadKey(store); throw error; }
  }
}
async function decryptExport(envelope, password) {
  if (envelope.format !== 'devsync-encrypted-json-v1' || envelope.iterations !== 600000 ||
      envelope.kdf !== 'PBKDF2-SHA256' || !/^[a-f0-9]{32}$/.test(envelope.salt)) throw new Error('Unsupported export');
  const key = await pbkdf2(password, Buffer.from(envelope.salt, 'hex'), envelope.iterations, 32, 'sha256');
  return JSON.parse(unseal(envelope, key).toString('utf8'));
}

class ContentService {
  constructor(store, auth, messenger, key) {
    this.store = store; this.auth = auth; this.messenger = messenger;
    this.key = key ?? loadKey(store); this.exporting = false;
  }
  integrations(context) {
    const visible = new Set(this.messenger.channels(context).filter(channel => !channel.direct).map(channel => channel.id));
    return (this.store.data.integrations ?? []).filter(item => visible.has(item.channelId)).map(item => this.publicIntegration(item));
  }
  publicIntegration({ id, name, channelId, state, provider, lastReceivedAt, lastTestAt }) {
    return { id, name, channelId, state, provider: provider ?? 'github', lastReceivedAt, lastTestAt,
      webhookPath: '/webhooks/' + id };
  }
  integrationCredentials(item, secret) {
    const signingToken = item.provider === 'gitlab' ? 'whsec_' + gitlabKey(secret).toString('base64') : undefined;
    return { ...this.publicIntegration(item), secret, signingToken };
  }
  integration(id, context) {
    const item = (this.store.data.integrations ?? []).find(value => value.id === id);
    if (!item) throw new ApiError(404, 'Integration not found');
    this.auth.channel(item.channelId, context);
    return item;
  }
  createIntegration(context, body) {
    this.auth.requireRole(context);
    if (!body || typeof body.name !== 'string' || body.name.trim().length < 1 || body.name.trim().length > 80 ||
        !['github', 'gitlab', 'generic'].includes(body.provider ?? 'github')) throw new ApiError(400, 'Invalid integration');
    const channel = this.auth.channel(body.channelId, context);
    if (channel.direct) throw new ApiError(400, 'Choose a project channel');
    if (this.integrations(context).length >= 30) throw new ApiError(409, 'Integration limit reached');
    const secret = randomToken();
    const item = { id: crypto.randomUUID(), name: body.name.trim(), channelId: channel.id, state: 'active',
      provider: body.provider ?? 'github', secret: seal(Buffer.from(secret), this.key) };
    this.store.replace({ ...this.store.data, integrations: [...(this.store.data.integrations ?? []), item] });
    return this.integrationCredentials(item, secret);
  }
  rotate(context, id) {
    this.auth.requireRole(context);
    const item = this.integration(id, context), secret = randomToken();
    const next = { ...item, provider: item.provider ?? 'github', state: 'active',
      secret: seal(Buffer.from(secret), this.key) };
    delete next.lastReceivedAt;
    delete next.lastTestAt;
    this.store.replace({ ...this.store.data, integrations: this.store.data.integrations.map(value => value.id === id ? next : value) });
    return this.integrationCredentials(next, secret);
  }
  removeIntegration(context, id) {
    this.auth.requireRole(context); this.integration(id, context);
    this.store.replace({ ...this.store.data, integrations: this.store.data.integrations.filter(item => item.id !== id) });
    return { status: 'deleted' };
  }
  testIntegration(context, id) {
    this.auth.requireRole(context);
    const item = this.integration(id, context);
    if (item.state !== 'active' || !item.secret) throw new ApiError(409, 'Generate a webhook secret before testing');
    this.auth.limit('integration-test:' + context.user.id, 10, 60000);
    const deliveryId = crypto.randomUUID();
    const secret = unseal(item.secret, this.key).toString('utf8');
    const raw = Buffer.from(JSON.stringify({ text: 'DevSync connection test' }));
    let headers;
    if (item.provider === 'gitlab') {
      const timestamp = String(Math.floor(Date.now() / 1000));
      headers = { 'webhook-id': deliveryId, 'webhook-timestamp': timestamp,
        'webhook-signature': gitlabSignature(secret, deliveryId, timestamp, raw) };
    } else {
      headers = { [item.provider === 'github' ? 'x-github-delivery' : 'x-delivery-id']: deliveryId,
        'x-hub-signature-256': webhookSignature(secret, raw) };
    }
    this.receiveWebhook(id, raw, headers, true);
    return this.publicIntegration(this.integration(id, context));
  }
  receiveWebhook(id, raw, headers, test = false) {
    const item = (this.store.data.integrations ?? []).find(value => value.id === id && value.state === 'active' && value.secret);
    const channel = item && this.store.data.channels.find(channel => channel.id === item.channelId);
    if (!item || !channel || channel.direct) throw new ApiError(404, 'Webhook not found');
    const secret = unseal(item.secret, this.key).toString('utf8');
    let deliveryId;
    if (item.provider === 'gitlab') {
      deliveryId = headers['webhook-id'] ?? headers['idempotency-key'] ?? headers['x-gitlab-event-uuid'];
      const signature = headers['webhook-signature'];
      if (signature !== undefined) {
        const timestamp = headers['webhook-timestamp'];
        if (!isId(headers['webhook-id']) || typeof timestamp !== 'string' || !/^\d{1,12}$/.test(timestamp) ||
            Math.abs(Date.now() / 1000 - Number(timestamp)) > 300 || typeof signature !== 'string') {
          throw new ApiError(401, 'Invalid or expired webhook signature');
        }
        const expected = gitlabSignature(secret, deliveryId, timestamp, raw);
        if (!signature.split(/\s+/).some(value => safeEqual(value, expected))) {
          throw new ApiError(401, 'Invalid or expired webhook signature');
        }
      } else if (typeof headers['x-gitlab-token'] !== 'string' ||
          !safeEqual(digest(headers['x-gitlab-token']), digest(secret))) {
        throw new ApiError(401, 'Invalid webhook signature');
      }
    } else {
      deliveryId = item.provider === 'generic' ? headers['x-delivery-id'] ?? headers['x-github-delivery'] :
        headers['x-github-delivery'] ?? headers['x-delivery-id'];
      if (!safeEqual(headers['x-hub-signature-256'], webhookSignature(secret, raw))) throw new ApiError(401, 'Invalid webhook signature');
    }
    if (!isId(deliveryId)) throw new ApiError(400, 'A delivery id is required');
    const deliveries = this.store.data.deliveries ?? [], bodyHash = sha256(raw);
    const previous = deliveries.find(value => value.integrationId === id && value.deliveryId === deliveryId);
    if (previous) {
      if (previous.bodyHash !== bodyHash) throw new ApiError(409, 'Delivery id content conflict');
      return { status: 'duplicate', messageId: previous.messageId };
    }
    let body;
    try { body = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(raw)); } catch { throw new ApiError(400, 'Invalid UTF-8 JSON'); }
    if (!body || typeof body !== 'object' || Array.isArray(body)) throw new ApiError(400, 'Invalid event');
    const { status, text, githubRunUrl } = webhookMessage(item.provider, body, headers, test);
    if (text.length < 1 || text.length > 4000) throw new ApiError(400, 'Event text must contain 1–4000 characters');
    const now = new Date().toISOString();
    const message = { id: crypto.randomUUID(), channelId: item.channelId, parentId: null,
      author: item.name, initials: 'CI', time: now.slice(11, 16), createdAt: now,
      text, kind: 'build', buildStatus: status, code: null, fileName: null, integrationId: id,
      ...(githubRunUrl ? { githubRunUrl } : {}) };
    this.store.replace({ ...this.store.data, messages: [...this.store.data.messages, message],
      integrations: this.store.data.integrations.map(value => value.id === id ? {
        ...value, [test ? 'lastTestAt' : 'lastReceivedAt']: now,
      } : value),
      deliveries: [...deliveries, { integrationId: id, deliveryId, bodyHash, messageId: message.id }].slice(-1000) });
    return { status: 'accepted', messageId: message.id };
  }
  upload(context, destination, body, requestId) {
    this.auth.channel(destination.channelId, context);
    if (!isId(requestId) || !body || typeof body.name !== 'string' || body.name.length < 1 ||
        body.name.length > 120 || /[\\/\u0000-\u001f\u007f]/.test(body.name) || typeof body.data !== 'string' ||
        body.data.length > Math.ceil(MAX_FILE / 3) * 4 || !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(body.data) ||
        typeof body.text !== 'string' || body.text.length > 4000) throw new ApiError(400, 'Invalid attachment');
    const bytes = Buffer.from(body.data, 'base64');
    if (!bytes.length || bytes.length > MAX_FILE) throw new ApiError(413, 'Attachment must contain 1 byte to 1 MiB');
    this.messenger.assertRequestNotDeleted(requestId, context);
    const hash = sha256(bytes), previous = this.store.data.messages.find(item =>
      item.authorId === context.user.id && item.clientRequestId === requestId);
    if (previous) {
      const file = (this.store.data.files ?? []).find(item => item.id === previous.attachmentId);
      if (!file || file.sha256 !== hash || file.name !== body.name || previous.text !== body.text.trim() ||
          previous.channelId !== destination.channelId || previous.parentId !== destination.parentId) {
        throw new ApiError(409, 'Idempotency-Key content conflict');
      }
      return this.messenger.view(previous);
    }
    const files = this.store.data.files ?? [];
    const workspaceIds = new Set(this.store.data.channels.filter(item => item.workspaceId === context.workspaceId).map(item => item.id));
    if (files.filter(item => workspaceIds.has(item.channelId)).reduce((sum, file) => sum + file.size, 0) + bytes.length > 20 * MAX_FILE) {
      throw new ApiError(409, 'Workspace attachment quota is 20 MiB');
    }
    const file = { id: crypto.randomUUID(), channelId: destination.channelId, name: body.name,
      mime: 'application/octet-stream', size: bytes.length, data: body.data, sha256: hash };
    const now = new Date().toISOString();
    const message = { id: crypto.randomUUID(), ...destination, authorId: context.user.id, author: context.user.name,
      initials: context.user.name.split(/\s+/).slice(0, 2).map(part => part[0].toUpperCase()).join(''),
      time: now.slice(11, 16), createdAt: now, text: body.text.trim(), kind: 'file',
      code: null, fileName: file.name, attachmentId: file.id, fileSize: file.size, clientRequestId: requestId };
    this.store.replace({ ...this.store.data, files: [...files, file], messages: [...this.store.data.messages, message] });
    return this.messenger.view(message);
  }
  file(context, id) {
    const file = (this.store.data.files ?? []).find(item => item.id === id);
    if (!file) throw new ApiError(404, 'File not found');
    this.auth.channel(file.channelId, context);
    return file;
  }
  async export(context, body) {
    this.auth.requireRole(context, ['admin']);
    if (!body || typeof body.password !== 'string' || body.password.length < 12 || body.password.length > 128 ||
        !/^\d{4}-\d{2}-\d{2}$/.test(body.start ?? '') || !/^\d{4}-\d{2}-\d{2}$/.test(body.end ?? '') ||
        !Number.isFinite(Date.parse(body.start)) || !Number.isFinite(Date.parse(body.end)) ||
        new Date(body.start).toISOString().slice(0, 10) !== body.start || new Date(body.end).toISOString().slice(0, 10) !== body.end ||
        body.start > body.end) throw new ApiError(400, 'Choose a valid date range and password of 12–128 characters');
    if (this.exporting) throw new ApiError(429, 'An export is already running. Try again later.');
    this.exporting = true;
    try {
      const channels = this.messenger.channels(context), ids = new Set(channels.map(item => item.id));
      const selected = this.store.data.messages.filter(item => ids.has(item.channelId) &&
        (item.createdAt ? item.createdAt.slice(0, 10) >= body.start && item.createdAt.slice(0, 10) <= body.end : body.includeUndated === true));
      const fileIds = new Set(selected.map(item => item.attachmentId).filter(Boolean));
      const files = (this.store.data.files ?? []).filter(item => fileIds.has(item.id));
      const data = Buffer.from(JSON.stringify({ format: 'devsync-history-v1', exportedAt: new Date().toISOString(),
        workspace: this.auth.workspaces().find(item => item.id === context.workspaceId),
        range: { start: body.start, end: body.end }, channels, messages: selected.map(item => this.messenger.view(item)), files }));
      if (data.length > 32 * MAX_FILE) throw new ApiError(413, 'Export is too large; shorten the date range');
      const salt = crypto.randomBytes(16);
      const key = await pbkdf2(body.password, salt, 600000, 32, 'sha256');
      // Identity/role is checked again by the route after the awaited operation.
      return { format: 'devsync-encrypted-json-v1', kdf: 'PBKDF2-SHA256', iterations: 600000,
        salt: salt.toString('hex'), ...seal(data, key) };
    } finally { this.exporting = false; }
  }
}
module.exports = { ContentService, decryptExport, MAX_FILE };
