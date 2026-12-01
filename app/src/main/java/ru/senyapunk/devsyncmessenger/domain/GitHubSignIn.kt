// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.domain

class GitHubChallenge(
    val flowId: String,
    val userCode: String,
    val verificationUri: String,
    val expiresIn: Int,
    val interval: Int,
) {
    override fun toString() = "GitHubChallenge([redacted])"
}

sealed interface GitHubAuthorization {
    data class Pending(val interval: Int) : GitHubAuthorization

    data class Authorized(
        val login: String,
        val hasWorkspaces: Boolean,
        val installationUrl: String,
    ) : GitHubAuthorization
}

data class GitHubRepository(val id: String, val fullName: String, val private: Boolean)
