// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.domain

import kotlinx.coroutines.flow.StateFlow

data class UserAvatar(val userId: String, val revision: String?, val githubUrl: String?)

data class AccountUser(
    val id: String,
    val name: String,
    val email: String,
    val handle: String,
    val status: String,
    val verified: Boolean,
    val avatar: UserAvatar? = null,
)

data class TeamWorkspace(
    val id: String,
    val name: String,
    val role: String,
    val members: Int,
    val githubRepository: GitHubRepository? = null,
)

data class WorkspaceMember(
    val id: String,
    val name: String,
    val handle: String,
    val role: String,
    val avatar: UserAvatar? = null,
)

data class AccountSession(
    val user: AccountUser,
    val workspaces: List<TeamWorkspace>,
    val workspaceId: String,
    val scopeId: String,
) {
    val scopeKey: String
        get() = user.id + "/" + workspaceId + "/" + scopeId

    val workspace: TeamWorkspace?
        get() = workspaces.find { it.id == workspaceId }
}

data class DeviceSession(
    val id: String,
    val createdAt: Long,
    val expiresAt: Long,
    val current: Boolean,
)

data class InviteCode(val code: String, val expiresIn: Int)

interface AccountRepository {
    val account: StateFlow<AccountSession?>

    suspend fun register(name: String, email: String, password: String)

    suspend fun login(email: String, password: String)

    suspend fun startGitHub(): GitHubChallenge = throw UnsupportedOperationException()

    suspend fun pollGitHub(flowId: String): GitHubAuthorization =
        throw UnsupportedOperationException()

    suspend fun gitHubRepositories(flowId: String): List<GitHubRepository> =
        throw UnsupportedOperationException()

    suspend fun completeGitHub(flowId: String, repositoryId: String?, inviteCode: String?) {
        throw UnsupportedOperationException()
    }

    suspend fun refresh()

    suspend fun logout(all: Boolean = false)

    fun forget()

    fun selectWorkspace(id: String)

    suspend fun createWorkspace(name: String)

    suspend fun joinWorkspace(code: String)

    suspend fun invite(): InviteCode

    suspend fun members(): List<WorkspaceMember>

    suspend fun setRole(userId: String, role: String): List<WorkspaceMember>

    suspend fun updateProfile(name: String, handle: String, status: String)

    suspend fun changeAvatar(bytes: ByteArray?): Unit = throw UnsupportedOperationException()

    suspend fun sessions(): List<DeviceSession>

    suspend fun revoke(id: String)

    suspend fun requestVerification(): String

    suspend fun verify(code: String): String

    suspend fun requestReset(email: String): String

    suspend fun reset(code: String, password: String): String
}
