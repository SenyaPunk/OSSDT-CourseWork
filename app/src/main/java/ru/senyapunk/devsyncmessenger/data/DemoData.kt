// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data

import ru.senyapunk.devsyncmessenger.domain.model.Channel
import ru.senyapunk.devsyncmessenger.domain.model.Message
import ru.senyapunk.devsyncmessenger.domain.model.MessageKind

object DemoData {
    val channels =
        listOf(
            Channel("backend-core", "backend-core", "12 members · 3 replies", 12, 0, true),
            Channel("devops-alerts", "devops-alerts", "GitHub Actions · 4 unread", 6, 4, false),
            Channel("mobile-client", "mobile-client", "8 members · quiet", 8, 0, false),
            Channel("release-room", "release-room", "Pinned · 1 file", 5, 0, false),
        )
    val messages =
        listOf(
            Message(
                "m1",
                "backend-core",
                author = "Arjun Rao",
                initials = "AR",
                time = "09:41",
                text = "PR #482 is ready for review.\nIt refactors the cache layer.",
            ),
            Message(
                "m2",
                "backend-core",
                author = "Meera Kapoor",
                initials = "MK",
                time = "09:56",
                text = "Nice improvement! Let's tune TTL per environment.",
                replies = 3,
            ),
            Message(
                "m3",
                "backend-core",
                author = "Dev Patel",
                initials = "DP",
                time = "10:05",
                text = "Here's the config change:",
                kind = MessageKind.CODE,
                fileName = "cache.ts",
                code =
                    "import getConfig from config;\nconst cacheTTL = 300;\nexport const cache = new InMemoryCache();",
            ),
            Message(
                "m4",
                "backend-core",
                author = "GitHub Actions",
                initials = "",
                time = "10:12",
                text = "Build #842 · backend-core\nCommit: a9f3c7d",
                kind = MessageKind.BUILD,
            ),
        )
    val replies =
        listOf(
            Message(
                "r1",
                "backend-core",
                "m2",
                "Arjun Rao",
                "AR",
                "10:01",
                "I'll update the cache config and add a test.",
            ),
            Message(
                "r2",
                "backend-core",
                "m2",
                "Dev Patel",
                "DP",
                "10:05",
                "I pushed the first version to the branch.",
            ),
            Message(
                "r3",
                "backend-core",
                "m2",
                "Meera Kapoor",
                "MK",
                "10:08",
                "Thanks! Ready for another review.",
            ),
        )
}
