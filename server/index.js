// SPDX-License-Identifier: Apache-2.0
'use strict';

const path = require('node:path');
const { createServer } = require('./src/http-app');
const { smtpMailFromEnvironment } = require('./src/smtp-mail');
const { githubProviderFromEnvironment } = require('./src/github-device');

if (require.main === module) {
  const port = Number(process.env.PORT || 3000);
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('PORT must be 1..65535');
  const storePath = process.env.STORE_PATH ? path.resolve(process.env.STORE_PATH) : undefined;
  const server = createServer({
    storePath, mail: smtpMailFromEnvironment(), githubProvider: githubProviderFromEnvironment(),
  });
  server.listen(port, '127.0.0.1', () => console.log(`DevSync local demo API: http://127.0.0.1:${port}`));
  server.on('error', error => { console.error(`Server failed: ${error.message}`); process.exitCode = 1; });
  for (const signal of ['SIGINT', 'SIGTERM']) {
    process.once(signal, () => {
      server.close(() => { process.exitCode = 0; });
      server.closeEventStreams();
      server.closeIdleConnections();
    });
  }
}

module.exports = { createServer };
