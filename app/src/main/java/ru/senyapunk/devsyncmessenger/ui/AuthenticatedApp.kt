// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ru.senyapunk.devsyncmessenger.BuildConfig
import ru.senyapunk.devsyncmessenger.data.*
import ru.senyapunk.devsyncmessenger.data.remote.ApiFactory
import ru.senyapunk.devsyncmessenger.data.remote.AvatarLoader
import ru.senyapunk.devsyncmessenger.data.remote.backendStorageBucket
import ru.senyapunk.devsyncmessenger.data.repository.*
import ru.senyapunk.devsyncmessenger.presentation.*
import ru.senyapunk.devsyncmessenger.ui.components.LocalAvatarLoader

class AccountMessengerHolder : ViewModel() {
    private var scope: String? = null
    private var owner: ViewModelStoreOwner? = null

    fun ownerFor(key: String): ViewModelStoreOwner {
        if (scope != key) {
            owner?.viewModelStore?.clear()
            scope = key
            owner =
                object : ViewModelStoreOwner {
                    override val viewModelStore = ViewModelStore()
                }
        }
        return owner!!
    }

    override fun onCleared() {
        owner?.viewModelStore?.clear()
    }
}

@Composable
internal fun AuthenticatedApp(
    workspace: WorkspaceViewModel,
    session: SessionStore,
    baseUrl: String = BuildConfig.API_BASE_URL,
) {
    val state by workspace.state.collectAsStateWithLifecycle()
    val context = LocalContext.current.applicationContext
    val activity = LocalContext.current as ComponentActivity
    val holder =
        remember(activity) { ViewModelProvider(activity)[AccountMessengerHolder::class.java] }
    if (state.account?.user?.verified != true) {
        // No messenger ViewModel, cache reader, outbox sender or polling before verification.
        remember(state.scopeKey) { holder.ownerFor("locked/" + state.scopeKey) }
        WorkspaceHost(workspace, null, emptyList())
        return
    }
    // Each authenticated session/workspace gets a private ViewModelStore. Leaving it clears jobs
    // and memory; encrypted drafts/history are reloaded under the user's distinct storage scope.
    key(state.scopeKey) {
        val owner = remember(state.scopeKey) { holder.ownerFor(state.scopeKey) }
        val account = state.account
        val messenger =
            remember(owner) {
                ViewModelProvider(
                    owner,
                    viewModelFactory {
                        initializer {
                            val expected = session.credentials()
                            val scopedSession =
                                object : SessionSource {
                                    override fun credentials(): RequestCredentials? {
                                        val current = session.credentials()
                                        if (
                                            expected == null ||
                                                current?.token != expected.token ||
                                                current.workspaceId != expected.workspaceId
                                        )
                                            throw java.io.IOException("Account scope changed")
                                        return expected
                                    }

                                    override fun invalidate(token: String) =
                                        session.invalidate(token)
                                }
                            val remote =
                                RemoteMessengerRepository(
                                    ApiFactory.create(baseUrl, scopedSession),
                                    ApiFactory.files(baseUrl, scopedSession),
                                    ApiFactory.events(baseUrl, scopedSession),
                                )
                            val repository =
                                if (account == null) remote
                                else
                                    CachedMessengerRepository(
                                        remote,
                                        EncryptedMessengerStorage(
                                            SecureLocalStore(
                                                context,
                                                backendStorageBucket("messenger", baseUrl),
                                            ),
                                            account.user.id + "/" + account.workspaceId,
                                        ),
                                        account.user,
                                    )
                            MessengerViewModel(repository, SavedStateHandle(), authenticated = true)
                        }
                    },
                )[MessengerViewModel::class.java]
            }
        val avatars =
            remember(state.scopeKey, baseUrl) { AvatarLoader(ApiFactory.account(baseUrl, session)) }
        CompositionLocalProvider(LocalAvatarLoader provides avatars) {
            DevSyncApp(messenger, workspace, baseUrl)
        }
    }
}
