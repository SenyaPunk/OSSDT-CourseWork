// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data

import com.google.gson.Gson
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.senyapunk.devsyncmessenger.domain.*

class RequestCredentials(val token: String, val workspaceId: String) {
    override fun toString() = "RequestCredentials([redacted])"
}

interface SessionSource {
    fun credentials(): RequestCredentials?

    fun invalidate(token: String)
}

/** A single instance is constructor-injected into API clients and repositories, never global. */
class SessionStore(private val storage: SecureLocalStore) : SessionSource {
    private class Record(val token: String, val account: AccountSession)

    private val gson = Gson()
    @Volatile
    private var record: Record? =
        try {
            storage
                .read("session")
                ?.let { gson.fromJson(it.toString(Charsets.UTF_8), Record::class.java) }
                ?.takeIf {
                    it.token.matches(Regex("[A-Za-z0-9_-]{43}")) &&
                        it.account.user.id.isNotBlank() &&
                        it.account.workspaces.any { workspace ->
                            workspace.id == it.account.workspaceId
                        }
                }
        } catch (_: Exception) {
            null
        }
    private val mutableAccount = MutableStateFlow(record?.account)
    val account = mutableAccount.asStateFlow()

    override fun credentials(): RequestCredentials? =
        record?.let { RequestCredentials(it.token, it.account.workspaceId) }

    @Synchronized
    override fun invalidate(token: String) {
        if (record?.token == token) clear()
    }

    @Synchronized
    fun clear() {
        storage.delete("session")
        record = null
        mutableAccount.value = null
    }

    @Synchronized
    fun activate(
        token: String,
        user: AccountUser,
        workspaces: List<TeamWorkspace>,
        selected: String? = null,
    ) {
        val previous = record?.account
        val workspaceId =
            selected?.takeIf { id -> workspaces.any { it.id == id } }
                ?: previous?.workspaceId?.takeIf { id ->
                    previous.user.id == user.id && workspaces.any { it.id == id }
                }
                ?: workspaces.first().id
        val scope =
            previous?.takeIf { it.user.id == user.id && record?.token == token }?.scopeId
                ?: UUID.randomUUID().toString()
        val next = Record(token, AccountSession(user, workspaces, workspaceId, scope))
        storage.write("session", gson.toJson(next).toByteArray())
        record = next
        mutableAccount.value = next.account
    }

    @Synchronized
    fun updateIfCurrent(
        token: String,
        user: AccountUser,
        workspaces: List<TeamWorkspace>,
        selected: String? = null,
    ) {
        if (record?.token == token) activate(token, user, workspaces, selected)
    }

    @Synchronized
    fun select(id: String) {
        val current = record ?: return
        require(current.account.workspaces.any { it.id == id })
        activate(current.token, current.account.user, current.account.workspaces, id)
    }
}
