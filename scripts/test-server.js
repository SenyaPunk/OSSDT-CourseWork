// SPDX-License-Identifier: Apache-2.0
'use strict';

const path = require('node:path');
const { createServer } = require('../server');

if (!process.argv[2]) throw new Error('Provide an isolated test store path');
// Disposable Android-test mailbox only. Never used by server/index.js or a real deployment.
const mailbox = new Map();
let githubAttempt = 0;
const repository = { id: '4321', name: 'release', fullName: 'octocat/release', private: true };
const githubProvider = {
  installationUrl: 'https://github.com/apps/devsync-test/installations/new',
  start: async () => ({ deviceCode: String(++githubAttempt), userCode: 'OCTO-CATS',
    verificationUri: 'https://github.com/login/device', expiresIn: 900, interval: 2 }),
  exchange: async deviceCode => ({ status: 'authorized', token: deviceCode }),
  profile: async token => ({ id: token, login: `octocat-${token}`, name: `Octo Cat ${token}`,
    email: `octocat-${token}@example.test` }),
  repositories: async token => token === '1' ?
    new Map([[repository.id, { repository, installationId: '100' }]]) : new Map(),
  revalidate: async (_token, selection) => selection.repository,
};
const server = createServer({ storePath: path.resolve(process.argv[2]), githubProvider, mail: async message => {
  mailbox.set(message.to, message.text.match(/\b\d{6}\b/)?.[0]);
} });
const apiHandler = server.listeners('request')[0];
server.removeAllListeners('request');
server.on('request', (request, response) => {
  const url = new URL(request.url, 'http://localhost');
  if (request.method === 'GET' && url.pathname === '/__test__/mail') {
    response.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    response.end(JSON.stringify({ code: mailbox.get(url.searchParams.get('email')) || null }));
  } else apiHandler(request, response);
});
server.on('error', error => { console.error(error.message); process.exitCode = 1; });
server.listen(3001, '127.0.0.1', () => console.log('Isolated Android test API ready on 3001'));
