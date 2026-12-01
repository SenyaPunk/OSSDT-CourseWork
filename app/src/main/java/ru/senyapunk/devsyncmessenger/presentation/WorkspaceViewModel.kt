// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import retrofit2.HttpException
import ru.senyapunk.devsyncmessenger.domain.*
import ru.senyapunk.devsyncmessenger.domain.model.*

enum class WorkspaceScreen(val title: String) {
    SEARCH("Search"),
    INTEGRATIONS("Integrations"),
    CHATS("Chats"),
    WELCOME("DevSync"),
    SIGN_IN("Sign in"),
    CREATE_ACCOUNT("Create account"),
    VERIFY_EMAIL("Verify email"),
    RESET_PASSWORD("Reset password"),
    WORKSPACE_PICKER("Choose workspace"),
    PROFILE("Profile"),
    EDIT_PROFILE("Edit profile"),
    SETTINGS("Settings"),
    NOTIFICATIONS("Notifications"),
    MEMBERS("Workspace members"),
    CREATE_CHANNEL("Create channel"),
    GITHUB_CONNECT("Connect GitHub"),
    GITHUB_WORKSPACE("Set up your workspace"),
}

data class ChannelMembersState(
    val channelId: String,
    val members: List<WorkspaceMember> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
)

data class WorkspaceState(
    val screen: WorkspaceScreen? = null,
    val preferences: LocalPreferences = LocalPreferences(),
    val query: String = "",
    val filter: String = "all",
    val results: List<Message> = emptyList(),
    val activity: List<Message> = emptyList(),
    val integrations: List<Integration> = emptyList(),
    val loading: Boolean = false,
    val mutating: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val pendingEmail: String = "",
    val pendingChannel: Channel? = null,
    val accountMode: Boolean = false,
    val account: AccountSession? = null,
    val members: List<WorkspaceMember> = emptyList(),
    val channelMembers: ChannelMembersState? = null,
    val sessions: List<DeviceSession> = emptyList(),
    val invite: InviteCode? = null,
    val newIntegration: Integration? = null,
    val integrationTestNotice: String? = null,
    val document: DownloadDocument? = null,
    val verificationSent: Boolean = false,
    val verificationError: String? = null,
    val verificationResendAt: Long = 0,
    val gitHubChallenge: GitHubChallenge? = null,
    val gitHubAuthorization: GitHubAuthorization.Authorized? = null,
    val gitHubRepositories: List<GitHubRepository>? = null,
) {
    val scopeKey: String
        get() = account?.scopeKey ?: "anonymous"

    val isAdmin: Boolean
        get() = account?.user?.verified == true && account.workspace?.role == "admin"

    val canManageIntegrations: Boolean
        get() =
            !accountMode ||
                (account?.user?.verified == true &&
                    account.workspace?.role in setOf("admin", "lead"))

    val canChangeMemberRoles: Boolean
        get() = members.any { it.id == account?.user?.id && it.role == "admin" }
}

internal fun validChannelName(name: String): Boolean =
    name.length in 2..40 && name.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*"))

class WorkspaceViewModel(
    private val repository: WorkspaceRepository,
    private val preferencesStore: PreferencesStore,
    private val savedState: SavedStateHandle,
    private val accounts: AccountRepository? = null,
) : ViewModel() {
    private val initialAccount = accounts?.account?.value
    private var lastScope = initialAccount?.scopeKey ?: "anonymous"
    private val routes =
        if (accounts != null && initialAccount == null) mutableListOf(WorkspaceScreen.WELCOME)
        else if (initialAccount?.user?.verified == false)
            mutableListOf(WorkspaceScreen.VERIFY_EMAIL)
        else
            savedState
                .get<ArrayList<String>>("workspace.routes")
                ?.mapNotNull { name -> WorkspaceScreen.entries.find { it.name == name } }
                ?.toMutableList() ?: mutableListOf()
    private val mutableState =
        MutableStateFlow(
            WorkspaceState(
                screen = routes.lastOrNull(),
                preferences = preferencesStore.read(),
                query = savedState["workspace.query"] ?: "",
                filter = savedState["workspace.filter"] ?: "all",
                pendingEmail = initialAccount?.user?.email ?: savedState["workspace.email"] ?: "",
                accountMode = accounts != null,
                account = initialAccount,
            )
        )
    val state = mutableState.asStateFlow()
    private var readJob: Job? = null
    private var generation = 0
    private var channelMembersJob: Job? = null
    private var channelMembersGeneration = 0

    private val githubScreens =
        setOf(WorkspaceScreen.GITHUB_CONNECT, WorkspaceScreen.GITHUB_WORKSPACE)

    init {
        if (accounts != null) {
            viewModelScope.launch { accounts.account.collect(::applyAccount) }
            if (initialAccount != null) viewModelScope.launch { refreshMembership() }
        }
        reload()
    }

    suspend fun refreshMembership() {
        try {
            accounts?.refresh()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Keep the cached account offline. The API still enforces the current role.
        }
    }

    private fun applyAccount(account: AccountSession?) {
        val scope = account?.scopeKey ?: "anonymous"
        if (scope != lastScope) {
            ++generation
            readJob?.cancel()
            closeChannelMembers()
            lastScope = scope
            routes.clear()
            routes.add(
                if (account == null) WorkspaceScreen.WELCOME
                else if (!account.user.verified) WorkspaceScreen.VERIFY_EMAIL
                else WorkspaceScreen.WORKSPACE_PICKER
            )
            // Remove private route/query/form state on account/workspace change.
            savedState
                .keys()
                .filter { it.startsWith("workspace.") }
                .forEach { savedState.remove<Any>(it) }
            mutableState.value =
                WorkspaceState(
                    screen = routes.last(),
                    accountMode = true,
                    account = account,
                    mutating = state.value.mutating,
                    preferences = preferencesStore.read(),
                    pendingEmail = account?.user?.email.orEmpty(),
                )
        }
        val justVerified =
            state.value.account?.user?.verified == false && account?.user?.verified == true
        mutableState.update { current ->
            current.copy(
                account = account,
                preferences =
                    account?.user?.let { user ->
                        current.preferences.copy(
                            name = user.name,
                            handle = user.handle,
                            status = user.status,
                        )
                    } ?: current.preferences,
            )
        }
        if (
            account != null &&
                !account.user.verified &&
                routes.lastOrNull() != WorkspaceScreen.VERIFY_EMAIL
        )
            routeAfter(WorkspaceScreen.VERIFY_EMAIL)
        else if (
            justVerified ||
                account?.user?.verified == true &&
                    routes.lastOrNull() == WorkspaceScreen.VERIFY_EMAIL
        )
            routeAfter(WorkspaceScreen.WORKSPACE_PICKER)
    }

    fun open(screen: WorkspaceScreen) {
        if (state.value.mutating) return
        if (
            accounts != null &&
                state.value.account?.user?.verified == false &&
                screen != WorkspaceScreen.VERIFY_EMAIL
        ) {
            routeAfter(WorkspaceScreen.VERIFY_EMAIL)
            return
        }
        if (
            accounts != null &&
                state.value.account == null &&
                screen !in
                    listOf(
                        WorkspaceScreen.WELCOME,
                        WorkspaceScreen.SIGN_IN,
                        WorkspaceScreen.CREATE_ACCOUNT,
                        WorkspaceScreen.RESET_PASSWORD,
                    )
        ) {
            notify("Sign in to access your workspace.")
            return
        }
        val existing = routes.indexOf(screen)
        if (existing >= 0) while (routes.lastIndex > existing) routes.removeAt(routes.lastIndex)
        else routes.add(screen)
        publishRoute()
    }

    fun openMembers() {
        val current = state.value
        if (current.mutating || current.account?.user?.verified != true) return
        mutableState.update { it.copy(members = emptyList()) }
        open(WorkspaceScreen.MEMBERS)
    }

    fun openChannelMembers(channelId: String) {
        val current = state.value
        if (current.screen != null || current.mutating || current.account?.user?.verified != true)
            return
        val version = ++channelMembersGeneration
        channelMembersJob?.cancel()
        mutableState.update { it.copy(channelMembers = ChannelMembersState(channelId)) }
        channelMembersJob =
            viewModelScope.launch {
                try {
                    val members = repository.channelMembers(channelId)
                    updateChannelMembers(version) { it.copy(members = members, loading = false) }
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (error: Exception) {
                    updateChannelMembers(version) {
                        it.copy(loading = false, error = errorText(error))
                    }
                }
            }
    }

    fun closeChannelMembers() {
        ++channelMembersGeneration
        channelMembersJob?.cancel()
        channelMembersJob = null
        mutableState.update { it.copy(channelMembers = null) }
    }

    private fun updateChannelMembers(
        version: Int,
        update: (ChannelMembersState) -> ChannelMembersState,
    ) {
        if (version != channelMembersGeneration) return
        mutableState.update { state ->
            state.copy(channelMembers = state.channelMembers?.let(update))
        }
    }

    fun back() {
        if (state.value.mutating) return
        if (state.value.screen in githubScreens) {
            routeAfter(WorkspaceScreen.WELCOME)
            return
        }
        if (routes.isNotEmpty()) routes.removeAt(routes.lastIndex)
        if (routes.isEmpty() && accounts != null && state.value.account == null)
            routes.add(WorkspaceScreen.WELCOME)
        publishRoute()
    }

    fun close() {
        if (state.value.mutating) return
        routes.clear()
        if (accounts != null && state.value.account == null) routes.add(WorkspaceScreen.WELCOME)
        publishRoute()
    }

    private fun routeAfter(screen: WorkspaceScreen?) {
        routes.clear()
        screen?.let(routes::add)
        publishRoute()
    }

    private fun publishRoute() {
        if (accounts != null && state.value.account?.user?.verified == false) {
            routes.clear()
            routes.add(WorkspaceScreen.VERIFY_EMAIL)
        }
        val next = routes.lastOrNull()
        if (next != null) closeChannelMembers()
        savedState["workspace.routes"] = ArrayList(routes.map { it.name })
        mutableState.update {
            val leavingMembers = it.screen == WorkspaceScreen.MEMBERS && next != it.screen
            it.copy(
                screen = next,
                error = null,
                notice = null,
                pendingChannel = null,
                newIntegration = it.newIntegration.takeIf { next == WorkspaceScreen.INTEGRATIONS },
                integrationTestNotice = null,
                members = if (leavingMembers) emptyList() else it.members,
                gitHubChallenge = it.gitHubChallenge.takeIf { next in githubScreens },
                gitHubAuthorization = it.gitHubAuthorization.takeIf { next in githubScreens },
                gitHubRepositories = it.gitHubRepositories.takeIf { next in githubScreens },
            )
        }
        reload()
    }

    fun search(query: String = state.value.query, filter: String = state.value.filter) {
        if (query.length > 200 || filter !in listOf("all", "code", "files", "author")) return
        savedState["workspace.query"] = query
        savedState["workspace.filter"] = filter
        mutableState.update { it.copy(query = query, filter = filter, results = emptyList()) }
        reload(true)
    }

    fun reload(debounce: Boolean = false) {
        if (state.value.mutating) return
        val current = state.value
        val version = ++generation
        readJob?.cancel()
        mutableState.update { it.copy(loading = false, error = null) }
        val networkScreens =
            listOf(
                WorkspaceScreen.SEARCH,
                WorkspaceScreen.INTEGRATIONS,
                WorkspaceScreen.NOTIFICATIONS,
                WorkspaceScreen.CHATS,
                WorkspaceScreen.SETTINGS,
                WorkspaceScreen.MEMBERS,
            )
        if (
            current.screen !in networkScreens ||
                accounts != null && current.account?.user?.verified != true
        )
            return
        if (current.screen == WorkspaceScreen.SEARCH && current.query.isBlank()) {
            mutableState.update { it.copy(results = emptyList()) }
            return
        }
        if (accounts == null && current.screen == WorkspaceScreen.SETTINGS) return
        mutableState.update { it.copy(loading = true) }
        readJob =
            viewModelScope.launch {
                try {
                    if (debounce) delay(250)
                    when (current.screen) {
                        WorkspaceScreen.SEARCH -> {
                            val value = repository.search(current.query, current.filter)
                            if (version == generation)
                                mutableState.update { it.copy(results = value, loading = false) }
                        }
                        WorkspaceScreen.INTEGRATIONS -> {
                            val value = repository.integrations()
                            if (version == generation)
                                mutableState.update {
                                    it.copy(integrations = value, loading = false)
                                }
                        }
                        WorkspaceScreen.SETTINGS -> {
                            val value = accounts?.sessions().orEmpty()
                            if (version == generation)
                                mutableState.update { it.copy(sessions = value, loading = false) }
                        }
                        WorkspaceScreen.MEMBERS -> {
                            val members = accounts?.members().orEmpty()
                            if (version == generation)
                                mutableState.update { it.copy(members = members, loading = false) }
                        }
                        else -> {
                            val members = accounts?.members().orEmpty()
                            val activity = repository.activity()
                            if (version == generation)
                                mutableState.update {
                                    it.copy(members = members, activity = activity, loading = false)
                                }
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (version == generation)
                        mutableState.update { it.copy(loading = false, error = errorText(error)) }
                }
            }
    }

    fun saveProfile(name: String, handle: String, status: String) {
        val clean = handle.trim().removePrefix("@")
        if (
            name.trim().length !in 2..80 ||
                !clean.matches(Regex("[A-Za-z0-9_]{3,30}")) ||
                status !in listOf("Online", "Away", "Do not disturb")
        ) {
            notify(
                "Use a name of 2–80 characters and a handle of 3–30 letters, digits or underscores."
            )
            return
        }
        if (accounts != null)
            mutate {
                accounts.updateProfile(name.trim(), clean, status)
                applyAccount(accounts.account.value)
                routeAfter(WorkspaceScreen.PROFILE)
            }
        else {
            savePreferences(
                state.value.preferences.copy(name = name.trim(), handle = clean, status = status)
            )
            back()
        }
    }

    fun changeAvatar(bytes: ByteArray?) {
        val repository = accounts ?: return
        mutate {
            repository.changeAvatar(bytes)
            applyAccount(repository.account.value)
        }
    }

    fun setCompact(value: Boolean) = savePreferences(state.value.preferences.copy(compact = value))

    fun setNotifications(value: Boolean) =
        savePreferences(state.value.preferences.copy(notifications = value))

    private fun savePreferences(value: LocalPreferences) {
        preferencesStore.write(value)
        mutableState.update { it.copy(preferences = value) }
    }

    fun registerPreview(name: String, email: String, password: String, confirmation: String) {
        val minimum = 8
        if (
            !validEmail(email) ||
                name.trim().length !in 2..80 ||
                password.length !in minimum..128 ||
                password != confirmation
        ) {
            notify(
                "Enter your name, a valid email and matching passwords of $minimum-128 characters."
            )
            return
        }
        if (accounts != null)
            mutate {
                accounts.register(name.trim(), email.trim(), password)
                applyAccount(accounts.account.value)
                routeAfter(WorkspaceScreen.VERIFY_EMAIL)
                sendVerification()
            }
        else {
            savedState["workspace.email"] = email.trim()
            mutableState.update { it.copy(pendingEmail = email.trim()) }
            open(WorkspaceScreen.VERIFY_EMAIL)
        }
    }

    fun signIn(email: String, password: String) {
        if (!validEmail(email) || password.isEmpty()) {
            notify("Enter a valid email and your password.")
            return
        }
        if (accounts == null)
            notify(
                "Account sign-in is not connected to an identity server yet. No session was created."
            )
        else
            mutate {
                accounts.login(email.trim(), password)
                applyAccount(accounts.account.value)
                if (accounts.account.value?.user?.verified == true)
                    routeAfter(WorkspaceScreen.WORKSPACE_PICKER)
                else {
                    routeAfter(WorkspaceScreen.VERIFY_EMAIL)
                    // Existing accounts may still have a usable email. Sending is an explicit
                    // action.
                }
            }
    }

    fun startGitHub() {
        val repository = accounts ?: return
        if (state.value.account != null || state.value.mutating) return
        routeAfter(WorkspaceScreen.GITHUB_CONNECT)
        mutableState.update {
            it.copy(gitHubChallenge = null, gitHubAuthorization = null, gitHubRepositories = null)
        }
        mutate(onError = ::gitHubErrorText) {
            val challenge = repository.startGitHub()
            mutableState.update { it.copy(gitHubChallenge = challenge) }
        }
    }

    suspend fun pollGitHub(challenge: GitHubChallenge) {
        val repository = accounts ?: return
        var interval = challenge.interval
        fun isCurrent() =
            state.value.screen == WorkspaceScreen.GITHUB_CONNECT &&
                state.value.gitHubChallenge === challenge
        try {
            while (isCurrent()) {
                delay(interval * 1000L)
                if (!isCurrent()) return
                val result = repository.pollGitHub(challenge.flowId)
                if (!isCurrent()) return
                when (result) {
                    is GitHubAuthorization.Pending -> interval = result.interval
                    is GitHubAuthorization.Authorized -> {
                        mutableState.update { it.copy(gitHubAuthorization = result) }
                        routeAfter(WorkspaceScreen.GITHUB_WORKSPACE)
                        refreshGitHubRepositories()
                        return
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isCurrent()) {
                val startOver = error is HttpException && error.code() in listOf(403, 409, 410)
                mutableState.update {
                    it.copy(
                        error = gitHubErrorText(error),
                        gitHubChallenge = if (startOver) null else challenge,
                    )
                }
            }
        }
    }

    fun resumeGitHubPolling() {
        if (state.value.screen == WorkspaceScreen.GITHUB_CONNECT)
            mutableState.update { it.copy(error = null) }
    }

    fun refreshGitHubRepositories() {
        val repository = accounts ?: return
        val current = state.value
        val challenge = current.gitHubChallenge ?: return
        if (current.screen != WorkspaceScreen.GITHUB_WORKSPACE) return
        mutate(onError = ::gitHubErrorText) {
            val repositories = repository.gitHubRepositories(challenge.flowId)
            mutableState.update { it.copy(gitHubRepositories = repositories) }
        }
    }

    fun completeGitHub(repositoryId: String? = null, inviteCode: String? = null) {
        val repository = accounts ?: return
        val current = state.value
        val challenge = current.gitHubChallenge ?: return
        if (current.screen != WorkspaceScreen.GITHUB_WORKSPACE) return
        val code = inviteCode?.let(::normalizeInviteCode)
        if (inviteCode != null && code == null) {
            mutableState.update {
                it.copy(error = "Paste the complete invite code from your team.")
            }
            return
        }
        if (
            repositoryId != null &&
                current.gitHubRepositories.orEmpty().none { it.id == repositoryId }
        )
            return
        if (
            repositoryId == null &&
                code == null &&
                current.gitHubAuthorization?.hasWorkspaces != true
        )
            return
        mutate(onError = { error -> gitHubErrorText(error, code != null) }) {
            repository.completeGitHub(challenge.flowId, repositoryId, code)
            applyAccount(repository.account.value)
            routeAfter(
                if (repositoryId == null && code == null) WorkspaceScreen.WORKSPACE_PICKER else null
            )
        }
    }

    private fun gitHubErrorText(error: Exception, invite: Boolean = false): String =
        when ((error as? HttpException)?.code()) {
            403 ->
                "GitHub could not authorize this action. Check your verified email and repository access."
            404 ->
                if (invite) "This invite is invalid or expired."
                else "Repository unavailable. Refresh the list."
            409 ->
                "GitHub sign-in could not finish. If you have an account with this email, sign in with your password."
            410 -> "This GitHub sign-in has expired. Start again."
            429 -> "Too many attempts. Wait a moment and try again."
            502 -> "GitHub is temporarily unavailable. Try again in a moment."
            503 -> "GitHub sign-in is not configured on this server. You can continue with email."
            else -> "Unable to reach the server. Check your connection and try again."
        }

    fun resetPassword(email: String) {
        if (!validEmail(email)) notify("Enter a valid work email.")
        else if (accounts == null)
            notify("Email delivery is not configured. No reset email was sent.")
        else mutate { notify(accounts.requestReset(email.trim())) }
    }

    fun confirmReset(code: String, password: String) = mutate {
        val repository = accounts ?: return@mutate
        val result = repository.reset(code.trim(), password)
        repository.forget()
        routeAfter(WorkspaceScreen.SIGN_IN)
        notify(result)
    }

    fun requestVerification() = mutate { sendVerification() }

    private suspend fun sendVerification() {
        val repository = accounts ?: return
        mutableState.update { it.copy(verificationError = null) }
        try {
            repository.requestVerification()
            mutableState.update {
                it.copy(
                    verificationSent = true,
                    verificationResendAt = System.currentTimeMillis() + 60000,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableState.update { it.copy(verificationError = verificationErrorText(error)) }
        }
    }

    fun verifyEmail(code: String) {
        if (!code.matches(Regex("[0-9]{6}"))) {
            mutableState.update {
                it.copy(verificationError = "Enter the 6-digit code from your email.")
            }
            return
        }
        mutate {
            mutableState.update { it.copy(verificationError = null) }
            try {
                accounts?.verify(code)
                applyAccount(accounts?.account?.value)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update { it.copy(verificationError = verificationErrorText(error)) }
            }
        }
    }

    private fun verificationErrorText(error: Exception): String =
        if (error is HttpException)
            when (error.code()) {
                400 ->
                    "The code is incorrect or expired. Check your latest email or request a new code."
                429 -> "Please wait one minute before trying again."
                503 -> "We couldn't send the email. Please try again later."
                401 -> "Your session has expired. Sign in again to verify your email."
                else -> "Verification is unavailable. Please try again."
            }
        else "Unable to connect. Check your connection and try again."

    fun signOut() {
        if (accounts == null) {
            if (!state.value.mutating) routeAfter(WorkspaceScreen.WELCOME)
        } else
            mutate {
                accounts.logout()
                applyAccount(null)
            }
    }

    fun signOutAll() = mutate {
        accounts?.logout(true)
        applyAccount(null)
    }

    fun forgetLocalSession() {
        if (!state.value.mutating) {
            accounts?.forget()
            applyAccount(null)
        }
    }

    fun selectWorkspace(id: String) {
        if (accounts != null && state.value.account?.user?.verified != true) return
        if (!state.value.mutating) {
            accounts?.selectWorkspace(id)
            applyAccount(accounts?.account?.value)
            close()
        }
    }

    fun joinWorkspace(code: String) {
        val normalized = normalizeInviteCode(code)
        if (normalized == null) {
            mutableState.update {
                it.copy(error = "Enter the complete invite code from your team.")
            }
            return
        }
        mutate {
            accounts?.joinWorkspace(normalized)
            applyAccount(accounts?.account?.value)
            routeAfter(null)
        }
    }

    fun createWorkspace(name: String) = mutate {
        accounts?.createWorkspace(name.trim())
        applyAccount(accounts?.account?.value)
        routeAfter(null)
    }

    fun createInvite() = mutate {
        val value = accounts?.invite()
        mutableState.update { it.copy(invite = value) }
    }

    fun dismissInvite() {
        mutableState.update { it.copy(invite = null) }
    }

    fun setRole(userId: String, role: String) {
        val current = state.value
        if (current.mutating || current.account?.user?.verified != true) return
        val popup = current.channelMembers.takeIf { current.screen == null }
        val visibleMembers =
            popup?.members
                ?: current.members.takeIf { current.screen == WorkspaceScreen.MEMBERS }
                ?: return
        if (visibleMembers.none { it.id == current.account.user.id && it.role == "admin" }) return
        val target = visibleMembers.find { it.id == userId } ?: return
        if (role !in listOf("admin", "lead", "developer") || target.role == role) return
        val version = channelMembersGeneration
        if (popup != null) updateChannelMembers(version) { it.copy(error = null) }
        mutate(
            onError = { error ->
                val message =
                    if (error is HttpException && error.code() == 409) {
                        "Keep at least one administrator in the workspace."
                    } else errorText(error)
                if (popup != null) updateChannelMembers(version) { it.copy(error = message) }
                message
            }
        ) {
            val members = accounts?.setRole(userId, role).orEmpty()
            if (popup != null) {
                val visibleIds = visibleMembers.mapTo(mutableSetOf()) { it.id }
                updateChannelMembers(version) { state ->
                    state.copy(members = members.filter { it.id in visibleIds })
                }
            } else {
                mutableState.update {
                    if (it.scopeKey != current.scopeKey) it else it.copy(members = members)
                }
            }
            refreshMembership()
        }
    }

    fun revokeSession(id: String) = mutate {
        accounts?.revoke(id)
        accounts?.refresh()
        val value = accounts?.sessions().orEmpty()
        mutableState.update { it.copy(sessions = value) }
    }

    fun createChannel(name: String) {
        val current = state.value
        if (current.screen != WorkspaceScreen.CREATE_CHANNEL || !current.isAdmin) return
        val clean = name.trim()
        if (!validChannelName(clean)) return
        mutate(
            onError = { error ->
                if (error is HttpException && error.code() == 409)
                    "A channel with this name already exists. Try a different name."
                else errorText(error)
            }
        ) {
            val channel = repository.createChannel(clean)
            mutableState.update {
                if (it.scopeKey == current.scopeKey) it.copy(pendingChannel = channel) else it
            }
        }
    }

    fun openDirect(person: String) {
        val scope = state.value.scopeKey
        mutate {
            val channel = repository.openDirect(person)
            mutableState.update {
                if (it.scopeKey == scope) it.copy(pendingChannel = channel) else it
            }
        }
    }

    fun consumeChannel() {
        mutableState.update { it.copy(pendingChannel = null) }
    }

    fun addIntegration(name: String, channelId: String, provider: String = "github") =
        changeIntegration { current ->
            val created = repository.addIntegration(name, channelId, provider)
            updateIntegration(current, created, showSecret = true)
        }

    fun rotateIntegration(id: String) = changeIntegration { current ->
        val value = repository.rotateIntegration(id)
        updateIntegration(current, value, showSecret = true)
    }

    fun testIntegration(id: String) =
        changeIntegration(action = "test") { current ->
            val value = repository.testIntegration(id)
            updateIntegration(
                current,
                value,
                testNotice = "Test event posted to the destination channel.",
            )
        }

    fun dismissIntegrationSecret() {
        mutableState.update { it.copy(newIntegration = null) }
    }

    fun removeIntegration(id: String) = changeIntegration { current ->
        repository.removeIntegration(id)
        mutableState.update {
            if (it.scopeKey == current)
                it.copy(integrations = it.integrations.filterNot { item -> item.id == id })
            else it
        }
    }

    private fun changeIntegration(action: String? = null, operation: suspend (String) -> Unit) {
        val current = state.value
        if (
            !current.canManageIntegrations ||
                current.mutating ||
                current.screen != WorkspaceScreen.INTEGRATIONS
        )
            return
        mutate(
            onError = { error ->
                if (action == "test" && error is HttpException && error.code() == 409)
                    "The webhook needs a new secret before it can be tested."
                else errorText(error)
            }
        ) {
            mutableState.update { it.copy(integrationTestNotice = null) }
            operation(current.scopeKey)
        }
    }

    private fun updateIntegration(
        scope: String,
        value: Integration,
        showSecret: Boolean = false,
        testNotice: String? = null,
    ) {
        val public = value.copy(secret = null, signingToken = null)
        mutableState.update { current ->
            if (current.scopeKey != scope || current.screen != WorkspaceScreen.INTEGRATIONS)
                return@update current
            current.copy(
                integrations =
                    if (current.integrations.any { it.id == value.id })
                        current.integrations.map { if (it.id == value.id) public else it }
                    else current.integrations + public,
                newIntegration = value.takeIf { showSecret && it.secret != null },
                integrationTestNotice = testNotice,
            )
        }
    }

    fun export(start: String, end: String, password: String, undated: Boolean) = mutate {
        val file = repository.export(start, end, password, undated)
        mutableState.update { it.copy(document = file) }
    }

    fun consumeDocument() {
        mutableState.update { it.copy(document = null) }
    }

    private fun mutate(onError: (Exception) -> String = ::errorText, block: suspend () -> Unit) {
        if (state.value.mutating) return
        ++generation
        readJob?.cancel()
        mutableState.update { it.copy(mutating = true, loading = false, error = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update { it.copy(error = onError(error)) }
            } finally {
                mutableState.update { it.copy(mutating = false) }
            }
        }
    }

    private fun errorText(error: Exception): String =
        if (error is HttpException)
            when (error.code()) {
                400 -> "Check the entered values."
                401 -> "Email or password is incorrect, or your session has expired."
                403 -> "Your role does not allow this action."
                404 -> "The item or invitation no longer exists."
                409 -> "The account, handle or request conflicts with existing data."
                413 -> "The file or request is too large."
                429 -> "Too many requests. Wait and try again."
                503 -> "Email delivery is not configured on this server. No message was sent."
                else -> "Server error. Your input is preserved; try again."
            }
        else "Unable to connect. Check the server and try again."

    fun notify(message: String) {
        mutableState.update { it.copy(notice = message) }
    }

    fun dismissNotice() {
        mutableState.update { it.copy(notice = null) }
    }

    private fun validEmail(value: String) =
        value.trim().length <= 254 && value.trim().matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))
}
