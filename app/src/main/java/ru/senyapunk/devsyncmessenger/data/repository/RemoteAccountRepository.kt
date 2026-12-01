// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.repository

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import ru.senyapunk.devsyncmessenger.data.SessionStore
import ru.senyapunk.devsyncmessenger.data.remote.*
import ru.senyapunk.devsyncmessenger.domain.*

class RemoteAccountRepository(private val api: AccountApi, private val store: SessionStore) :
    AccountRepository {
    override val account = store.account

    override suspend fun register(name: String, email: String, password: String) =
        activate(api.register(RegisterBody(name, email, password)))

    override suspend fun login(email: String, password: String) =
        activate(api.login(LoginBody(email, password)))

    override suspend fun startGitHub() = api.startGitHub().domain()

    override suspend fun pollGitHub(flowId: String) =
        api.pollGitHub(GitHubFlowBody(flowId)).domain()

    override suspend fun gitHubRepositories(flowId: String) =
        api.gitHubRepositories(GitHubFlowBody(flowId))
            .map { it.domain() }
            .also { repositories ->
                if (repositories.distinctBy { it.id }.size != repositories.size)
                    throw IOException("Duplicate GitHub repository")
            }

    override suspend fun completeGitHub(
        flowId: String,
        repositoryId: String?,
        inviteCode: String?,
    ) {
        val response = api.completeGitHub(GitHubCompleteBody(flowId, repositoryId, inviteCode))
        if (response.user?.verified != true || response.workspaceId.isNullOrBlank())
            throw IOException("Missing GitHub workspace or confirmed identity")
        activate(response)
    }

    private suspend fun activate(response: IdentityDto) {
        val token =
            response.token?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) }
                ?: throw IOException("Invalid session")
        val user = response.user?.domain() ?: throw IOException("Missing account")
        val workspaces =
            response.workspaces?.map { it.domain() }?.takeIf { it.isNotEmpty() }
                ?: throw IOException("Missing workspace")
        val selected = response.workspaceId
        if (selected != null && workspaces.none { it.id == selected })
            throw IOException("Invalid selected workspace")
        withContext(Dispatchers.IO) { store.activate(token, user, workspaces, selected) }
    }

    override suspend fun refresh() {
        val credentials = store.credentials() ?: return
        val response =
            try {
                api.me()
            } catch (error: retrofit2.HttpException) {
                if (error.code() == 401) store.invalidate(credentials.token)
                throw error
            }
        val user = response.user?.domain() ?: throw IOException("Missing account")
        val teams =
            response.workspaces?.map { it.domain() }?.takeIf { it.isNotEmpty() }
                ?: throw IOException("Missing workspace")
        withContext(Dispatchers.IO) { store.updateIfCurrent(credentials.token, user, teams) }
    }

    override suspend fun logout(all: Boolean) {
        try {
            if (all) api.logoutAll() else api.logout()
        } catch (error: retrofit2.HttpException) {
            if (error.code() != 401) throw error
            // An expired/revoked server session is already signed out.
        }
        withContext(Dispatchers.IO) { store.clear() }
    }

    override fun forget() {
        store.clear()
    }

    override fun selectWorkspace(id: String) {
        store.select(id)
    }

    private suspend fun applyChange(response: WorkspaceChangeDto) {
        val credentials = store.credentials() ?: return
        val current = account.value ?: return
        val teams =
            response.workspaces?.map { it.domain() } ?: throw IOException("Invalid workspaces")
        val selected =
            response.workspaceId?.takeIf { id -> teams.any { it.id == id } }
                ?: throw IOException("Invalid workspace")
        withContext(Dispatchers.IO) {
            store.updateIfCurrent(credentials.token, current.user, teams, selected)
        }
    }

    override suspend fun createWorkspace(name: String) =
        applyChange(api.createWorkspace(NameBody(name)))

    override suspend fun joinWorkspace(code: String) = applyChange(api.join(CodeBody(code)))

    override suspend fun invite() = api.invite()

    override suspend fun members() = api.members().map { it.domain() }

    override suspend fun setRole(userId: String, role: String) =
        api.role(userId, RoleBody(role)).map { it.domain() }

    override suspend fun updateProfile(name: String, handle: String, status: String) {
        api.profile(ProfileBody(name, handle, status)).domain()
        refresh()
    }

    override suspend fun changeAvatar(bytes: ByteArray?) {
        val token = store.credentials()?.token ?: throw IOException("Sign in to change your photo")
        val response =
            if (bytes == null) api.removeAvatar()
            else api.putAvatar(bytes.toRequestBody("image/jpeg".toMediaType()))
        val user = response.domain()
        val current = account.value ?: return
        if (current.user.id == user.id) {
            withContext(Dispatchers.IO) {
                store.updateIfCurrent(token, user, current.workspaces, current.workspaceId)
            }
        }
    }

    override suspend fun sessions() = api.sessions()

    override suspend fun revoke(id: String) {
        api.revoke(id)
    }

    override suspend fun requestVerification() = api.requestVerification().status

    override suspend fun verify(code: String): String {
        val result = api.verify(CodeBody(code)).status
        refresh()
        return result
    }

    override suspend fun requestReset(email: String) = api.requestReset(EmailBody(email)).status

    override suspend fun reset(code: String, password: String) =
        api.reset(ResetBody(code, password)).status
}
