// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.*
import ru.senyapunk.devsyncmessenger.data.remote.ApiFactory
import ru.senyapunk.devsyncmessenger.data.repository.*
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceScreen
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceViewModel
import ru.senyapunk.devsyncmessenger.ui.AuthenticatedApp
import ru.senyapunk.devsyncmessenger.ui.theme.DevSyncMessengerTheme

class GitHubFlowTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun createsWorkspaceFromAuthorizedRepositoryAndJoinsByInviteWithoutRepositoryAccess() {
        // Android and Node run normally. Only GitHub's network responses are simulated.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = "http://10.0.2.2:3001/"
        val scope = UUID.randomUUID().toString()
        val session = SessionStore(SecureLocalStore(context, "github-ui-$scope"))
        val account = RemoteAccountRepository(ApiFactory.account(base, session), session)
        val model =
            WorkspaceViewModel(
                RemoteWorkspaceRepository(ApiFactory.workspace(base, session)),
                LocalPreferencesStore(context, "github-prefs-$scope"),
                SavedStateHandle(),
                account,
            )
        compose.setContent { DevSyncMessengerTheme { AuthenticatedApp(model, session, base) } }
        fun startSignIn() {
            compose.onNodeWithText("Continue with GitHub").performScrollTo().performClick()
            compose.waitUntil(12000) { model.state.value.gitHubChallenge != null }
            compose.onNodeWithText("Open GitHub").performScrollTo().assertExists()
            compose.waitUntil(15000) {
                model.state.value.gitHubRepositories != null && !model.state.value.mutating
            }
            assertNull(account.account.value)
            assertEquals(WorkspaceScreen.GITHUB_WORKSPACE, model.state.value.screen)
        }

        startSignIn()
        compose.onNodeWithText("octocat/release").performScrollTo().performClick()
        File(context.getExternalFilesDir(null), "github-repositories.png").outputStream().use {
            output ->
            compose
                .onRoot()
                .captureToImage()
                .asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        compose.onNodeWithText("Create workspace").performClick()
        compose.waitUntil(15000) {
            account.account.value != null && model.state.value.screen == null
        }
        val owner = account.account.value!!
        assertTrue(owner.user.verified)
        assertEquals("admin", owner.workspace!!.role)
        assertEquals("octocat/release", owner.workspace!!.githubRepository!!.fullName)
        val invite = runBlocking { account.invite().code }

        compose.runOnIdle { model.signOut() }
        compose.waitUntil(12000) { account.account.value == null && !model.state.value.mutating }
        startSignIn()
        assertTrue(model.state.value.gitHubRepositories!!.isEmpty())
        compose.onNodeWithText("Join with invite").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput(invite)
        compose.onNodeWithText("Join workspace").performClick()
        compose.waitUntil(15000) {
            account.account.value != null && model.state.value.screen == null
        }
        val teammate = account.account.value!!
        assertNotEquals(owner.user.id, teammate.user.id)
        assertEquals(owner.workspaceId, teammate.workspaceId)
        assertEquals("developer", teammate.workspace!!.role)
        assertTrue(teammate.user.verified)
    }
}
