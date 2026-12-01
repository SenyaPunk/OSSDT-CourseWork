// SPDX-License-Identifier: Apache-2.0
'use strict';

const { randomBytes } = require('node:crypto');
const { ApiError } = require('./errors');
const { githubAvatarUrl } = require('./avatar');

const GITHUB = 'https://github.com';
const GITHUB_API = 'https://api.github.com';
const VERIFICATION_URI = `${GITHUB}/login/device`;
const DEVICE_GRANT = 'urn:ietf:params:oauth:grant-type:device_code';
const SELECTION_WINDOW = 10 * 60 * 1000;
const MAX_FLOWS = 100;
const MAX_REPOSITORIES = 500;
const PAGE_SIZE = 100;
const MAX_INSTALLATIONS = 20;
const flowIdPattern = /^[A-Za-z0-9_-]{43}$/;
const githubIdPattern = /^[1-9][0-9]{0,15}$/;
const repoPathPattern = /^[A-Za-z0-9-]{1,39}\/[A-Za-z0-9_.-]{1,100}$/;
const githubId = value => Number.isSafeInteger(value) && value > 0 ? String(value) : null;
const validObject = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const upstreamError = () => new ApiError(502, 'GitHub is unavailable. Try again.');
const expiredFlow = () => new ApiError(410, 'GitHub sign-in has expired. Start again.');

class GitHubProvider {
  constructor({ clientId, slug, transport = globalThis.fetch }) {
    this.clientId = clientId;
    this.installationUrl = `${GITHUB}/apps/${slug}/installations/new`;
    this.transport = transport;
  }

  async request(url, { token, parameters, signal } = {}) {
    const headers = token ? {
      Accept: 'application/vnd.github+json',
      Authorization: `Bearer ${token}`,
      'User-Agent': 'DevSync-Messenger',
      'X-GitHub-Api-Version': '2022-11-28',
    } : { Accept: 'application/json' };
    const timeout = AbortSignal.timeout(8000);
    const init = { headers, redirect: 'error', signal: signal ? AbortSignal.any([signal, timeout]) : timeout };
    if (parameters) {
      init.method = 'POST';
      init.body = new URLSearchParams({ client_id: this.clientId, ...parameters });
    }
    let response;
    try { response = await this.transport(url, init); }
    catch { throw upstreamError(); }
    if (!response.ok) {
      await response.body?.cancel().catch(() => {});
      if (token && response.status === 401) throw expiredFlow();
      if (token && response.status === 404) throw new ApiError(404, 'GitHub resource is unavailable.');
      if (token && response.status === 403 && !response.headers.get('retry-after') &&
          response.headers.get('x-ratelimit-remaining') !== '0') {
        throw new ApiError(403, 'Allow the required GitHub App access and try again.');
      }
      throw upstreamError();
    }
    try { return await response.json(); }
    catch { throw upstreamError(); }
  }

  async start() {
    const data = await this.request(`${GITHUB}/login/device/code`, { parameters: {} });
    if (!data || typeof data.device_code !== 'string' || !/^[A-Za-z0-9_-]{20,256}$/.test(data.device_code) ||
        typeof data.user_code !== 'string' || !/^[A-Z0-9]{4}-[A-Z0-9]{4}$/.test(data.user_code) ||
        data.verification_uri !== VERIFICATION_URI || !Number.isInteger(data.expires_in) ||
        data.expires_in < 1 || !Number.isInteger(data.interval) || data.interval < 1 || data.interval > 60) {
      throw upstreamError();
    }
    return {
      deviceCode: data.device_code,
      userCode: data.user_code,
      verificationUri: VERIFICATION_URI,
      expiresIn: Math.min(900, data.expires_in),
      interval: data.interval,
    };
  }

  async exchange(deviceCode) {
    const data = await this.request(`${GITHUB}/login/oauth/access_token`, {
      parameters: { device_code: deviceCode, grant_type: DEVICE_GRANT },
    });
    if (!data) throw upstreamError();
    switch (data.error) {
      case 'authorization_pending': return { status: 'pending' };
      case 'slow_down': return { status: 'slow_down', interval: data.interval };
      case 'access_denied': throw new ApiError(403, 'GitHub sign-in was declined.');
      case 'token_expired':
      case 'expired_token':
      case 'incorrect_device_code': throw expiredFlow();
      default: break;
    }
    if (data.error || typeof data.access_token !== 'string' || !/^[A-Za-z0-9_]{20,256}$/.test(data.access_token) ||
        typeof data.token_type !== 'string' || data.token_type.toLowerCase() !== 'bearer') {
      throw upstreamError();
    }
    return { status: 'authorized', token: data.access_token };
  }

  async profile(token) {
    const [user, emails] = await Promise.all([
      this.request(`${GITHUB_API}/user`, { token }),
      this.request(`${GITHUB_API}/user/emails?per_page=100`, { token }),
    ]);
    const id = githubId(user?.id);
    if (!id || typeof user.login !== 'string' || !/^[A-Za-z0-9-]{1,39}$/.test(user.login) || !Array.isArray(emails)) {
      throw upstreamError();
    }
    const email = emails.find(item => item?.primary === true && item.verified === true)?.email;
    if (typeof email !== 'string' || email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      throw new ApiError(403, 'Verify your primary email on GitHub, then start again.');
    }
    const name = typeof user.name === 'string' ? user.name.replace(/[\x00-\x1F\x7F]/g, ' ').trim().slice(0, 80) : '';
    return { id, login: user.login, name: name.length >= 2 ? name : user.login,
      email: email.toLowerCase(), avatarUrl: githubAvatarUrl(id, user.avatar_url) };
  }

  async repositoryPage(token, installationId, page, signal) {
    const data = await this.request(
      `${GITHUB_API}/user/installations/${installationId}/repositories?per_page=${PAGE_SIZE}&page=${page}`,
      { token, signal },
    );
    if (!Array.isArray(data?.repositories)) throw upstreamError();
    return { items: data.repositories, hasMore: data.repositories.length === PAGE_SIZE };
  }

  repository(raw) {
    const id = githubId(raw?.id);
    if (!id || typeof raw.full_name !== 'string' || !repoPathPattern.test(raw.full_name) ||
        raw.name !== raw.full_name.split('/')[1] || typeof raw.private !== 'boolean') throw upstreamError();
    return { id, name: raw.name, fullName: raw.full_name, private: raw.private };
  }

  async repositories(token) {
    // A single deadline covers GitHub pagination even if the user has many installations.
    const signal = AbortSignal.timeout(15000);
    const data = await this.request(`${GITHUB_API}/user/installations?per_page=${MAX_INSTALLATIONS}`, { token, signal });
    if (!Array.isArray(data?.installations)) throw upstreamError();
    const repositories = new Map();
    for (const installation of data.installations.slice(0, MAX_INSTALLATIONS)) {
      const installationId = githubId(installation?.id);
      if (!installationId) throw upstreamError();
      for (let page = 1; page <= Math.ceil(MAX_REPOSITORIES / PAGE_SIZE); page++) {
        let result;
        try { result = await this.repositoryPage(token, installationId, page, signal); }
        catch (error) {
          // Removed installations may vanish between the installation and repository requests.
          if (error instanceof ApiError && error.status === 404) break;
          throw error;
        }
        for (const item of result.items) {
          const repository = this.repository(item);
          repositories.set(repository.id, { repository, installationId });
          if (repositories.size === MAX_REPOSITORIES) return repositories;
        }
        if (!result.hasMore) break;
      }
    }
    return repositories;
  }

  async revalidate(token, selection) {
    const signal = AbortSignal.timeout(10000);
    for (let page = 1; page <= Math.ceil(MAX_REPOSITORIES / PAGE_SIZE); page++) {
      let result;
      try { result = await this.repositoryPage(token, selection.installationId, page, signal); }
      catch (error) {
        if (error instanceof ApiError && error.status === 404) break;
        throw error;
      }
      const match = result.items.find(item => githubId(item?.id) === selection.repository.id);
      if (match) return this.repository(match);
      if (!result.hasMore) break;
    }
    throw new ApiError(403, 'You no longer have access to this GitHub repository.');
  }
}

class GitHubDeviceFlow {
  constructor({ provider, auth, clock = () => Date.now() }) {
    this.provider = provider;
    this.auth = auth;
    this.clock = clock;
    this.flows = new Map();
    this.starting = 0;
    this.cleanup = setInterval(() => this.prune(), 30000).unref();
  }

  prune() {
    const now = this.clock();
    for (const [id, flow] of this.flows) if (flow.expiresAt <= now) this.flows.delete(id);
  }

  close() {
    clearInterval(this.cleanup);
    this.flows.clear();
  }

  async start() {
    this.prune();
    if (this.flows.size + this.starting >= MAX_FLOWS || this.starting >= 8) {
      throw new ApiError(429, 'GitHub sign-in is busy. Try again in a moment.');
    }
    this.starting++;
    try {
      const { deviceCode, ...display } = await this.provider.start();
      const flowId = randomBytes(32).toString('base64url');
      const now = this.clock();
      this.flows.set(flowId, {
        deviceCode, interval: display.interval, expiresAt: now + display.expiresIn * 1000,
        nextAt: now + display.interval * 1000,
      });
      return { flowId, ...display };
    } finally { this.starting--; }
  }

  get(id) {
    const flow = this.flows.get(id);
    if (!flow || flow.expiresAt <= this.clock()) {
      this.flows.delete(id);
      throw expiredFlow();
    }
    return flow;
  }

  async run(body, step, { needsProfile = false, pendingWhenBusy = false } = {}) {
    if (!validObject(body) || typeof body.flowId !== 'string' || !flowIdPattern.test(body.flowId)) {
      throw new ApiError(400, 'Invalid GitHub sign-in request.');
    }
    const id = body.flowId;
    const flow = this.get(id);
    if (flow.busy) {
      if (pendingWhenBusy && !flow.profile) return { status: 'pending', interval: flow.interval };
      throw new ApiError(409, 'A GitHub request is already in progress.');
    }
    if (needsProfile && !flow.profile) throw new ApiError(403, 'Finish GitHub sign-in first.');
    flow.busy = true;
    try { return await step(flow, id); }
    catch (error) {
      if (error instanceof ApiError && error.status === 410) this.flows.delete(id);
      throw error;
    } finally { flow.busy = false; }
  }

  poll(body) {
    return this.run(body, async (flow, id) => {
      if (!flow.token) {
        const wait = Math.ceil((flow.nextAt - this.clock()) / 1000);
        if (wait > 0) return { status: 'pending', interval: wait };
        flow.nextAt = this.clock() + flow.interval * 1000;
        let result;
        try { result = await this.provider.exchange(flow.deviceCode); }
        catch (error) {
          if (error instanceof ApiError && error.status === 403) this.flows.delete(id);
          throw error;
        }
        this.get(id);
        if (result.status !== 'authorized') {
          if (result.status === 'slow_down') {
            const providerInterval = Number.isInteger(result.interval) ? result.interval : 0;
            flow.interval = Math.min(900, Math.max(flow.interval + 5, providerInterval));
          }
          flow.nextAt = this.clock() + flow.interval * 1000;
          return { status: 'pending', interval: flow.interval };
        }
        flow.token = result.token;
        flow.deviceCode = undefined;
        flow.expiresAt = this.clock() + SELECTION_WINDOW;
      }
      if (!flow.profile) {
        try {
          const profile = await this.provider.profile(flow.token);
          this.get(id);
          this.auth.githubAccount(profile);
          flow.profile = profile;
        } catch (error) {
          if (error instanceof ApiError && [403, 409].includes(error.status)) this.flows.delete(id);
          throw error;
        }
      }
      const user = this.auth.githubAccount(flow.profile);
      return {
        status: 'authorized', login: flow.profile.login,
        hasWorkspaces: Boolean(user && this.auth.listWorkspaces(user.id).length),
        installationUrl: this.provider.installationUrl,
      };
    }, { pendingWhenBusy: true });
  }

  repositories(body) {
    return this.run(body, async (flow, id) => {
      flow.repositories = await this.provider.repositories(flow.token);
      this.get(id);
      return [...flow.repositories.values()]
        .map(value => value.repository)
        .sort((a, b) => a.fullName.localeCompare(b.fullName, 'en'));
    }, { needsProfile: true });
  }

  complete(body) {
    return this.run(body, async (flow, id) => {
      const { repositoryId, inviteCode } = body;
      if ((repositoryId !== undefined && (typeof repositoryId !== 'string' || !githubIdPattern.test(repositoryId))) ||
          (inviteCode !== undefined && typeof inviteCode !== 'string') ||
          (repositoryId !== undefined && inviteCode !== undefined)) {
        throw new ApiError(400, 'Choose one GitHub repository or enter an invitation code.');
      }
      let repository;
      if (repositoryId !== undefined) {
        const selection = flow.repositories?.get(repositoryId);
        if (!selection) throw new ApiError(404, 'Select a repository from your GitHub list.');
        repository = await this.provider.revalidate(flow.token, selection);
        this.get(id);
      }
      const result = this.auth.completeGitHub(flow.profile, { repository, inviteCode });
      this.flows.delete(id);
      return result;
    }, { needsProfile: true });
  }
}

function githubProviderFromEnvironment(env = process.env, transport) {
  const clientId = env.GITHUB_APP_CLIENT_ID?.trim();
  const slug = env.GITHUB_APP_SLUG?.trim();
  if (!clientId && !slug) return null;
  if (!clientId || !/^[A-Za-z0-9_.-]{8,100}$/.test(clientId) || !slug ||
      !/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(slug) || slug.length > 100) {
    throw new Error('Set GITHUB_APP_CLIENT_ID and GITHUB_APP_SLUG to valid GitHub App settings.');
  }
  return new GitHubProvider({ clientId, slug, transport });
}

module.exports = { GitHubDeviceFlow, githubProviderFromEnvironment };
