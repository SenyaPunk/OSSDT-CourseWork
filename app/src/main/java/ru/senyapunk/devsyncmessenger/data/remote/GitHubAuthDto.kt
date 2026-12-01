// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import java.io.IOException
import ru.senyapunk.devsyncmessenger.domain.GitHubAuthorization
import ru.senyapunk.devsyncmessenger.domain.GitHubChallenge
import ru.senyapunk.devsyncmessenger.domain.GitHubRepository

private val githubId = Regex("[1-9][0-9]{0,19}")
private val githubRepo = Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")
private val installationUri = Regex("https://github\\.com/apps/[a-z0-9-]+/installations/new")

data class GitHubFlowBody(val flowId: String)

data class GitHubCompleteBody(
    val flowId: String,
    val repositoryId: String?,
    val inviteCode: String?,
)

data class GitHubChallengeDto(
    val flowId: String?,
    val userCode: String?,
    val verificationUri: String?,
    val expiresIn: Int?,
    val interval: Int?,
) {
    fun domain(): GitHubChallenge {
        if (
            flowId == null ||
                !flowId.matches(Regex("[A-Za-z0-9_-]{43}")) ||
                userCode == null ||
                !userCode.matches(Regex("[A-Z0-9]{4}-[A-Z0-9]{4}")) ||
                verificationUri != "https://github.com/login/device" ||
                expiresIn == null ||
                expiresIn !in 1..1800 ||
                interval == null ||
                interval !in 1..1800
        )
            throw IOException("Invalid GitHub device challenge")
        return GitHubChallenge(flowId, userCode, verificationUri, expiresIn, interval)
    }
}

data class GitHubAuthorizationDto(
    val status: String?,
    val interval: Int?,
    val login: String?,
    val hasWorkspaces: Boolean?,
    val installationUrl: String?,
) {
    fun domain(): GitHubAuthorization {
        if (status == "pending" && interval != null && interval in 1..1800)
            return GitHubAuthorization.Pending(interval)
        if (
            status == "authorized" &&
                login != null &&
                login.matches(Regex("[A-Za-z0-9-]{1,39}")) &&
                hasWorkspaces != null &&
                installationUrl != null &&
                installationUrl.matches(installationUri)
        )
            return GitHubAuthorization.Authorized(login, hasWorkspaces, installationUrl)
        throw IOException("Invalid GitHub authorization status")
    }
}

data class GitHubRepositoryDto(val id: String?, val fullName: String?, val private: Boolean?) {
    fun domain(): GitHubRepository {
        if (
            id == null ||
                !id.matches(githubId) ||
                fullName == null ||
                fullName.length > 160 ||
                !fullName.matches(githubRepo) ||
                private == null
        )
            throw IOException("Invalid GitHub repository metadata")
        return GitHubRepository(id, fullName, private)
    }
}
