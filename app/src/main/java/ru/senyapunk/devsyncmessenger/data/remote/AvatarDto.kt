// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import ru.senyapunk.devsyncmessenger.domain.UserAvatar

internal val githubAvatarPattern =
    Regex("https://avatars\\.githubusercontent\\.com/u/[1-9][0-9]{0,19}\\?s=128(?:&v=[0-9]{1,12})?")

data class AvatarDto(val userId: String?, val revision: String?, val githubUrl: String?) {
    fun domain(): UserAvatar? {
        val id = userId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) } ?: return null
        val version = revision?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        val external = githubUrl?.takeIf(githubAvatarPattern::matches)
        return if (version != null || external != null) UserAvatar(id, version, external) else null
    }
}
