// SPDX-License-Identifier: Apache-2.0
'use strict';

function seed() {
  const message = (id, author, initials, time, text, extra = {}) => ({
    id, channelId: 'backend-core', parentId: null, author, initials, time,
    text, kind: 'text', code: null, fileName: null, ...extra,
  });
  return {
    channels: [
      { id: 'backend-core', name: 'backend-core', subtitle: '12 members · 3 replies', members: 12, unread: 0, pinned: true },
      { id: 'devops-alerts', name: 'devops-alerts', subtitle: 'GitHub Actions · 4 unread', members: 12, unread: 4, pinned: false },
      { id: 'mobile-client', name: 'mobile-client', subtitle: '8 members · quiet', members: 8, unread: 0, pinned: false },
      { id: 'release-room', name: 'release-room', subtitle: 'Pinned · 1 file', members: 12, unread: 0, pinned: false },
    ],
    messages: [
      message('m1', 'Arjun Rao', 'AR', '09:41', 'PR #482 is ready for review.\nIt refactors the cache layer.'),
      message('m2', 'Meera Kapoor', 'MK', '09:56', "Nice improvement! Let's tune TTL per environment."),
      message('m3', 'Dev Patel', 'DP', '10:05', "Here's the config change:", { kind: 'code', fileName: 'cache.ts', code: 'import getConfig from config;\nconst cacheTTL = 300;\nexport const cache = new InMemoryCache();' }),
      message('m4', 'GitHub Actions', 'GH', '10:12', 'Build #842 · backend-core\nCommit: a9f3c7d', { kind: 'build' }),
      message('r1', 'Arjun Rao', 'AR', '10:01', "I'll update the cache config and add a test.", { parentId: 'm2' }),
      message('r2', 'Dev Patel', 'DP', '10:05', 'I pushed the first version to the branch.', { parentId: 'm2' }),
      message('r3', 'Meera Kapoor', 'MK', '10:08', 'Thanks! Ready for another review.', { parentId: 'm2' }),
    ],
  };
}

module.exports = { seed };
