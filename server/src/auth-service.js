// SPDX-License-Identifier: Apache-2.0
'use strict';
const crypto = require('node:crypto');
const { promisify } = require('node:util');
const { ApiError } = require('./errors');
const { seed } = require('../seed');
const { accountEmail } = require('./mail-template');
const { validGitHubId, validGitHubRepository } = require('./identity-validation');
const { avatarReference, githubAvatarUrl, makeAvatar } = require('./avatar');
const derive = promisify(crypto.argon2);
const digest = value => crypto.createHash('sha256').update(value).digest('hex');
const randomToken = () => crypto.randomBytes(32).toString('base64url');
const inviteAlphabet = '23456789ABCDEFGHJKLMNPQRSTUVWXYZ';
const shortInvite = new RegExp(`^[${inviteAlphabet}]{4}[ -]?[${inviteAlphabet}]{4}$`, 'i');
const legacyInvite = /^[A-Za-z0-9_-]{43}$/;
const cleanEmail = value => typeof value === 'string' && value.length <= 254 &&
  /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value.trim()) ? value.trim().toLowerCase() : null;
const object = value => value && typeof value === 'object' && !Array.isArray(value);
const validPassword = value => typeof value === 'string' && value.length >= 8 && value.length <= 128;
const roles = ['developer', 'lead', 'admin'];

class AuthService {
  constructor(store, { clock = () => Date.now(), mail = null } = {}) {
    this.store = store;
    this.clock = clock;
    this.mail = mail;
    this.attempts = new Map();
    this.hashJobs = 0;
    this.mailInFlight = new Set();
  }
  users() { return this.store.data.users ?? []; }
  workspaces() { return this.store.data.workspaces ?? []; }
  memberships() { return this.store.data.memberships ?? []; }
  workspaceMemberships(workspaceId) {
    return this.memberships().filter(item => item.workspaceId === workspaceId);
  }
  sessions() { return this.store.data.sessions ?? []; }
  publicUser(user) {
    return { id: user.id, name: user.name, email: user.email, handle: user.handle,
      status: user.status, verified: user.verified, avatar: avatarReference(user) };
  }
  listWorkspaces(userId) {
    return this.memberships().filter(item => item.userId === userId).map(member => ({
      ...this.workspaces().find(item => item.id === member.workspaceId), role: member.role,
      members: this.workspaceMemberships(member.workspaceId).length,
    }));
  }
  limit(key, maximum = 15, window = 60000) {
    const now = this.clock();
    const entry = this.attempts.get(key);
    const next = !entry || entry.until <= now ? { count: 1, until: now + window } :
      { ...entry, count: entry.count + 1 };
    this.attempts.set(key, next);
    if (this.attempts.size > 2000) this.attempts.delete(this.attempts.keys().next().value);
    if (next.count > maximum) throw new ApiError(429, 'Too many attempts. Try again later.');
  }
  async passwordHash(password, salt = crypto.randomBytes(16).toString('hex')) {
    if (this.hashJobs >= 2) throw new ApiError(429, 'Authentication is busy. Try again.');
    this.hashJobs++;
    try {
      const result = await derive('argon2id', { message: password, nonce: Buffer.from(salt, 'hex'),
        parallelism: 1, memory: 65536, passes: 3, tagLength: 32 });
      return { algorithm: 'argon2id', salt, hash: result.toString('hex') };
    } finally { this.hashJobs--; }
  }
  async matches(password, record) {
    const encoded = await this.passwordHash(password, record?.salt ?? '00'.repeat(16));
    return record != null && crypto.timingSafeEqual(Buffer.from(encoded.hash, 'hex'), Buffer.from(record.hash, 'hex'));
  }
  newSession(userId) {
    const token = randomToken();
    return { token, record: { id: crypto.randomUUID(), userId, tokenHash: digest(token),
      createdAt: this.clock(), expiresAt: this.clock() + 7 * 86400000 } };
  }
  sessionRecords(userId, record) {
    const current = this.sessions().filter(item => item.expiresAt > this.clock());
    const own = current.filter(item => item.userId === userId).slice(-4);
    return [...current.filter(item => item.userId !== userId), ...own, record];
  }
  response(user, token) { return { token, user: this.publicUser(user), workspaces: this.listWorkspaces(user.id) }; }
  async register(body) {
    if (!object(body) || typeof body.name !== 'string' || body.name.trim().length < 2 ||
        body.name.trim().length > 80 || !cleanEmail(body.email) || !validPassword(body.password)) {
      throw new ApiError(400, 'Enter a name, valid email and password of 8-128 characters');
    }
    const email = cleanEmail(body.email);
    if (this.users().some(user => user.email === email)) throw new ApiError(409, 'Account already exists');
    const password = await this.passwordHash(body.password);
    // Recheck after async hashing: two requests cannot claim the same email or legacy history.
    if (this.users().some(user => user.email === email)) throw new ApiError(409, 'Account already exists');
    const first = this.users().length === 0;
    const user = { id: crypto.randomUUID(), email, name: body.name.trim(), password,
      handle: 'user_' + crypto.randomBytes(4).toString('hex'), status: 'Online', verified: false };
    const workspace = { id: crypto.randomUUID(), name: first ? 'DevSync Engineering' : user.name + "'s workspace" };
    const channels = first ? this.store.data.channels.map(channel => ({
      ...channel, workspaceId: workspace.id,
      ...(channel.direct ? { participantIds: [user.id], legacy: true } : {}),
    })) : [...this.store.data.channels, ...seed().channels.map(channel => ({
      ...channel, id: crypto.randomUUID(), workspaceId: workspace.id,
      unread: 0, subtitle: 'New project channel',
    }))];
    const session = this.newSession(user.id);
    this.store.replace({ ...this.store.data, schemaVersion: 2, channels,
      users: [...this.users(), user], workspaces: [...this.workspaces(), workspace],
      memberships: [...this.memberships(), { userId: user.id, workspaceId: workspace.id, role: 'admin' }],
      sessions: this.sessionRecords(user.id, session.record) });
    return this.response(user, session.token);
  }
  async login(body) {
    if (!object(body) || !cleanEmail(body.email) || typeof body.password !== 'string' || body.password.length > 128) {
      throw new ApiError(400, 'Enter a valid email and password');
    }
    const user = this.users().find(item => item.email === cleanEmail(body.email));
    if (!await this.matches(body.password, user?.password)) throw new ApiError(401, 'Email or password is incorrect');
    // Password may have changed while hashing.
    if (!this.users().some(item => item.id === user.id && item.password?.hash === user.password.hash)) {
      throw new ApiError(401, 'Account changed. Sign in again.');
    }
    const session = this.newSession(user.id);
    this.store.replace({ ...this.store.data, sessions: this.sessionRecords(user.id, session.record) });
    return this.response(user, session.token);
  }
  githubAccount(profile) {
    if (!validGitHubId(profile?.id)) throw new ApiError(502, 'Invalid GitHub account');
    const existing = this.users().find(user => user.githubId === profile.id);
    if (existing) return existing;
    const email = cleanEmail(profile.email);
    if (!email) throw new ApiError(403, 'Verify an email address on GitHub before continuing');
    if (this.users().some(user => user.email === email)) {
      throw new ApiError(409, 'This email already has a DevSync account. Sign in using email.');
    }
    return null;
  }
  completeGitHub(profile, { repository, inviteCode } = {}) {
    if (repository != null && inviteCode != null) throw new ApiError(400, 'Choose a repository or use an invite code');
    const existing = this.githubAccount(profile);
    const name = [profile.name, profile.login].find(value => typeof value === 'string' && value.trim().length >= 2);
    const user = { ...(existing ?? {
      id: crypto.randomUUID(), githubId: profile.id, email: cleanEmail(profile.email),
      name: name?.trim().slice(0, 80) ?? 'GitHub user', handle: 'user_' + crypto.randomBytes(8).toString('hex'),
      status: 'Online', verified: true,
    }), githubAvatarUrl: githubAvatarUrl(profile.id, profile.avatarUrl ?? existing?.githubAvatarUrl) };
    const teams = this.listWorkspaces(user.id);
    const data = this.store.data;
    let workspaces = this.workspaces(), memberships = this.memberships(), channels = data.channels;
    let invites = data.invites ?? [];
    let workspaceId;
    if (inviteCode != null) {
      const invite = this.findInvite(inviteCode);
      workspaceId = invite.workspaceId;
      if (!teams.some(team => team.id === workspaceId)) {
        if (teams.length >= 20) throw new ApiError(409, 'Workspace limit reached');
        memberships = [...memberships, { userId: user.id, workspaceId, role: 'developer' }];
        invites = invites.filter(item => item.id !== invite.id);
      }
    } else if (repository != null) {
      if (!validGitHubRepository(repository)) throw new ApiError(502, 'Invalid GitHub repository');
      workspaceId = teams.find(team => team.githubRepository?.id === repository.id)?.id;
      if (!workspaceId) {
        if (teams.length >= 20) throw new ApiError(409, 'Workspace limit reached');
        workspaceId = crypto.randomUUID();
        const { id, fullName, private: isPrivate } = repository;
        workspaces = [...workspaces, { id: workspaceId, name: fullName.slice(0, 100),
          githubRepository: { id, fullName, private: isPrivate } }];
        memberships = [...memberships, { userId: user.id, workspaceId, role: 'admin' }];
        if (this.users().length === 0) {
          // The first account claims legacy history exactly as in email registration.
          channels = channels.map(channel => ({ ...channel, workspaceId,
            ...(channel.direct ? { participantIds: [user.id], legacy: true } : {}) }));
        }
        if (!channels.some(channel => channel.workspaceId === workspaceId && !channel.direct && channel.name === 'general')) {
          channels = [...channels, { id: crypto.randomUUID(), name: 'general', subtitle: 'Team conversation',
            workspaceId, members: 1, unread: 0, pinned: true }];
        }
      }
    } else {
      workspaceId = teams[0]?.id;
      if (!workspaceId) throw new ApiError(400, 'Choose a repository or enter an invite code');
    }
    const session = this.newSession(user.id);
    this.store.replace({ ...data, schemaVersion: 2, channels, workspaces, memberships, invites,
      users: existing ? this.users().map(item => item.id === user.id ? user : item) : [...this.users(), user],
      sessions: this.sessionRecords(user.id, session.record) });
    return { ...this.response(user, session.token), workspaceId };
  }
  authenticate(header) {
    const match = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(header ?? '');
    if (!match) throw new ApiError(401, 'Sign in to continue');
    const tokenHash = digest(match[1]);
    const session = this.sessions().find(item => item.tokenHash === tokenHash && item.expiresAt > this.clock());
    const user = session && this.users().find(item => item.id === session.userId);
    if (!user) throw new ApiError(401, 'Session expired. Sign in again.');
    return { user, session };
  }
  context(header, workspaceId) {
    const identity = this.authenticate(header);
    this.requireVerified(identity);
    const member = this.memberships().find(item => item.userId === identity.user.id &&
      (workspaceId ? item.workspaceId === workspaceId : true));
    if (!member) throw new ApiError(403, 'Workspace access denied');
    return { ...identity, workspaceId: member.workspaceId, role: member.role };
  }
  requireVerified(identity) {
    if (!identity.user.verified) throw new ApiError(403, 'Verify your email before accessing a workspace');
    return identity;
  }
  requireRole(context, allowed = ['admin', 'lead']) {
    if (!allowed.includes(context.role)) throw new ApiError(403, 'Your workspace role does not allow this action');
  }
  canRead(channel, context) {
    return channel.workspaceId === context.workspaceId &&
      (!channel.direct || channel.participantIds?.includes(context.user.id));
  }
  channel(id, context) {
    const channel = this.store.data.channels.find(item => item.id === id && this.canRead(item, context));
    if (!channel) throw new ApiError(404, 'Channel not found');
    return channel;
  }
  me(identity) { return { user: this.publicUser(identity.user), workspaces: this.listWorkspaces(identity.user.id) }; }
  logout(identity, all = false) {
    this.store.replace({ ...this.store.data, sessions: this.sessions().filter(item =>
      all ? item.userId !== identity.user.id : item.id !== identity.session.id) });
    return { status: 'signed-out' };
  }
  profile(identity, body) {
    if (!object(body) || typeof body.name !== 'string' || body.name.trim().length < 2 ||
        body.name.trim().length > 80 || typeof body.handle !== 'string' ||
        !/^[A-Za-z0-9_]{3,30}$/.test(body.handle) || !['Online', 'Away', 'Do not disturb'].includes(body.status)) {
      throw new ApiError(400, 'Invalid profile');
    }
    if (this.users().some(item => item.id !== identity.user.id && item.handle.toLowerCase() === body.handle.toLowerCase())) {
      throw new ApiError(409, 'Handle is already in use');
    }
    const user = { ...identity.user, name: body.name.trim(), handle: body.handle, status: body.status };
    this.store.replace({ ...this.store.data, users: this.users().map(item => item.id === user.id ? user : item) });
    return this.publicUser(user);
  }
  changeAvatar(identity, bytes) {
    this.requireVerified(identity);
    const user = { ...identity.user };
    if (bytes) user.avatar = makeAvatar(bytes);
    else delete user.avatar;
    this.store.replace({ ...this.store.data, users: this.users().map(item => item.id === user.id ? user : item) });
    return this.publicUser(user);
  }
  memberAvatar(context, userId, revision) {
    if (!this.workspaceMemberships(context.workspaceId).some(item => item.userId === userId)) {
      throw new ApiError(404, 'Avatar not found');
    }
    const avatar = this.users().find(item => item.id === userId)?.avatar;
    if (!avatar || avatar.revision !== revision) throw new ApiError(404, 'Avatar not found');
    return Buffer.from(avatar.data, 'base64');
  }
  members(context) {
    return this.workspaceMemberships(context.workspaceId).map(item => ({
      ...this.publicUser(this.users().find(user => user.id === item.userId)), role: item.role,
    }));
  }
  role(context, userId, body) {
    this.requireRole(context, ['admin']);
    if (!object(body) || !roles.includes(body.role)) throw new ApiError(400, 'Invalid role');
    const members = this.memberships();
    const target = members.find(item => item.workspaceId === context.workspaceId && item.userId === userId);
    if (!target) throw new ApiError(404, 'Member not found');
    if (target.role === 'admin' && body.role !== 'admin' &&
        members.filter(item => item.workspaceId === context.workspaceId && item.role === 'admin').length === 1) {
      throw new ApiError(409, 'The workspace must keep an administrator');
    }
    this.store.replace({ ...this.store.data, memberships: members.map(item => item === target ? { ...item, role: body.role } : item) });
    return this.members(context);
  }
  createInvite(context) {
    this.requireRole(context);
    const active = (this.store.data.invites ?? []).filter(item => item.expiresAt > this.clock());
    if (active.filter(item => item.workspaceId === context.workspaceId).length >= 10) throw new ApiError(409, 'Invite limit reached');
    let code, codeHash;
    do {
      code = Array.from({ length: 8 }, () => inviteAlphabet[crypto.randomInt(inviteAlphabet.length)]).join('');
      codeHash = digest(code);
    } while (active.some(item => item.codeHash === codeHash));
    this.store.replace({ ...this.store.data, invites: [...active, { id: crypto.randomUUID(), workspaceId: context.workspaceId,
      codeHash, expiresAt: this.clock() + 86400000 }] });
    return { code: `${code.slice(0, 4)}-${code.slice(4)}`, expiresIn: 86400 };
  }
  findInvite(code) {
    const value = typeof code === 'string' ? code.trim() : '';
    let normalized;
    if (shortInvite.test(value)) normalized = value.replace(/[ -]/, '').toUpperCase();
    else if (legacyInvite.test(value)) normalized = value;
    else throw new ApiError(400, 'Invalid invite');
    const codeHash = digest(normalized);
    const invite = (this.store.data.invites ?? []).find(item => item.codeHash === codeHash && item.expiresAt > this.clock());
    if (!invite) throw new ApiError(404, 'Invite is invalid or expired');
    return invite;
  }
  join(identity, body) {
    this.requireVerified(identity);
    this.limit('join-invite:' + identity.user.id, 10, 60000);
    const invite = this.findInvite(body?.code);
    if (this.memberships().some(item => item.workspaceId === invite.workspaceId && item.userId === identity.user.id)) {
      return { workspaces: this.listWorkspaces(identity.user.id), workspaceId: invite.workspaceId };
    }
    this.store.replace({ ...this.store.data,
      memberships: [...this.memberships(), { userId: identity.user.id, workspaceId: invite.workspaceId, role: 'developer' }],
      invites: this.store.data.invites.filter(item => item.id !== invite.id) });
    return { workspaces: this.listWorkspaces(identity.user.id), workspaceId: invite.workspaceId };
  }
  createWorkspace(identity, body) {
    this.requireVerified(identity);
    if (!object(body) || typeof body.name !== 'string' || body.name.trim().length < 2 || body.name.trim().length > 80) {
      throw new ApiError(400, 'Workspace name must contain 2–80 characters');
    }
    if (this.listWorkspaces(identity.user.id).length >= 20) throw new ApiError(409, 'Workspace limit reached');
    const workspace = { id: crypto.randomUUID(), name: body.name.trim() };
    this.store.replace({ ...this.store.data, workspaces: [...this.workspaces(), workspace],
      memberships: [...this.memberships(), { workspaceId: workspace.id, userId: identity.user.id, role: 'admin' }],
      channels: [...this.store.data.channels, { id: crypto.randomUUID(), name: 'general', subtitle: 'Team conversation',
        workspaceId: workspace.id, members: 1, unread: 0, pinned: true }] });
    return { workspaces: this.listWorkspaces(identity.user.id), workspaceId: workspace.id };
  }
  sessionsView(identity) {
    return this.sessions().filter(item => item.userId === identity.user.id && item.expiresAt > this.clock())
      .map(({ id, createdAt, expiresAt }) => ({ id, createdAt, expiresAt, current: id === identity.session.id }));
  }
  async requestMail(kind, email) {
    if (!this.mail) throw new ApiError(503, 'Email delivery is not configured on this server');
    if (!cleanEmail(email)) throw new ApiError(400, 'Enter a valid email');
    const user = this.users().find(item => item.email === cleanEmail(email));
    if (user && (kind !== 'reset' || user.password)) {
      if (kind === 'verify' && user.verified) return { status: 'Your email is already verified.' };
      const key = user.id + ':' + kind;
      const previous = (this.store.data.actions ?? []).find(item => item.userId === user.id && item.kind === kind);
      if (this.mailInFlight.has(key) || previous?.sentAt > this.clock() - 60000) {
        throw new ApiError(429, 'Wait one minute before requesting another code');
      }
      this.mailInFlight.add(key);
      try {
        const code = kind === 'verify' ? String(crypto.randomInt(0, 1000000)).padStart(6, '0') : randomToken();
        const minutes = kind === 'verify' ? 10 : 30;
        const action = { id: crypto.randomUUID(), userId: user.id, kind,
          codeHash: digest(kind === 'verify' ? user.id + ':' + code : code), attempts: 0,
          sentAt: this.clock(), expiresAt: this.clock() + minutes * 60000 };
        try { await this.mail({ to: user.email, ...accountEmail({ name: user.name, code, kind, minutes }) }); }
        catch { throw new ApiError(503, 'Unable to send the email. Try again later.'); }
        // Publish after SMTP accepts the message; acceptance is not proof of inbox delivery.
        this.store.replace({ ...this.store.data, actions: [
          ...(this.store.data.actions ?? []).filter(item => item.expiresAt > this.clock() && !(item.userId === user.id && item.kind === kind)), action] });
      } finally { this.mailInFlight.delete(key); }
    }
    return { status: kind === 'verify' ? 'Verification email sent. Enter the 6-digit code.' : 'If the account exists, a message has been sent.' };
  }
  async redeem(body, kind, identity) {
    if (kind === 'verify') {
      if (!identity) throw new ApiError(401, 'Sign in to verify your email');
      if (!object(body) || typeof body.code !== 'string' || !/^\d{6}$/.test(body.code)) {
        throw new ApiError(400, 'Enter the 6-digit code from your email');
      }
      const action = (this.store.data.actions ?? []).find(item => item.kind === 'verify' &&
        item.userId === identity.user.id && item.expiresAt > this.clock());
      if (!action) throw new ApiError(400, 'The code has expired. Request a new email');
      const expected = Buffer.from(action.codeHash, 'hex');
      const actual = Buffer.from(digest(identity.user.id + ':' + body.code), 'hex');
      if (!crypto.timingSafeEqual(expected, actual)) {
        const attempts = (action.attempts ?? 0) + 1;
        this.store.replace({ ...this.store.data, actions: this.store.data.actions.flatMap(item =>
          item.id !== action.id ? [item] : attempts >= 5 ? [] : [{ ...item, attempts }]) });
        throw new ApiError(400, attempts >= 5 ? 'Too many incorrect codes. Request a new email' : 'The code is incorrect. Check your email');
      }
      this.store.replace({ ...this.store.data,
        users: this.users().map(item => item.id === identity.user.id ? { ...item, verified: true } : item),
        actions: this.store.data.actions.filter(item => item.id !== action.id) });
      return { status: 'Email verified. Welcome to DevSync!' };
    }
    if (!object(body) || typeof body.code !== 'string' || body.code.length !== 43 ||
        (kind === 'reset' && !validPassword(body.password))) throw new ApiError(400, 'Invalid code or password');
    const action = (this.store.data.actions ?? []).find(item => item.kind === kind &&
      item.codeHash === digest(body.code) && item.expiresAt > this.clock());
    if (!action || (kind === 'reset' && !this.users().some(user => user.id === action.userId && user.password))) {
      throw new ApiError(400, 'Code is invalid or expired');
    }
    const password = kind === 'reset' ? await this.passwordHash(body.password) : null;
    if (!(this.store.data.actions ?? []).some(item => item.id === action.id)) throw new ApiError(400, 'Code was already used');
    this.store.replace({ ...this.store.data,
      users: this.users().map(item => item.id === action.userId ? { ...item,
        ...(password ? { password } : { verified: true }) } : item),
      actions: this.store.data.actions.filter(item => item.id !== action.id),
      sessions: kind === 'reset' ? this.sessions().filter(item => item.userId !== action.userId) : this.sessions() });
    return { status: kind === 'reset' ? 'Password changed. Sign in again.' : 'Email verified.' };
  }
}
module.exports = { AuthService, digest, randomToken };
