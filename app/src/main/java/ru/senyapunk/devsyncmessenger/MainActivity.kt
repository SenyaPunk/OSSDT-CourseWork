// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ru.senyapunk.devsyncmessenger.data.LocalPreferencesStore
import ru.senyapunk.devsyncmessenger.data.SecureLocalStore
import ru.senyapunk.devsyncmessenger.data.SessionStore
import ru.senyapunk.devsyncmessenger.data.remote.ApiFactory
import ru.senyapunk.devsyncmessenger.data.remote.backendStorageBucket
import ru.senyapunk.devsyncmessenger.data.repository.RemoteAccountRepository
import ru.senyapunk.devsyncmessenger.data.repository.RemoteWorkspaceRepository
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceViewModel
import ru.senyapunk.devsyncmessenger.ui.theme.DevSyncMessengerTheme

class MainActivity : ComponentActivity() {
    private val session by lazy {
        SessionStore(
            SecureLocalStore(
                applicationContext,
                backendStorageBucket("account", BuildConfig.API_BASE_URL),
            )
        )
    }
    private val workspace: WorkspaceViewModel by viewModels {
        viewModelFactory {
            initializer {
                WorkspaceViewModel(
                    RemoteWorkspaceRepository(
                        ApiFactory.workspace(BuildConfig.API_BASE_URL, session)
                    ),
                    LocalPreferencesStore(applicationContext),
                    createSavedStateHandle(),
                    RemoteAccountRepository(
                        ApiFactory.account(BuildConfig.API_BASE_URL, session),
                        session,
                    ),
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DevSyncMessengerTheme {
                ru.senyapunk.devsyncmessenger.ui.AuthenticatedApp(workspace, session)
            }
        }
    }
}
