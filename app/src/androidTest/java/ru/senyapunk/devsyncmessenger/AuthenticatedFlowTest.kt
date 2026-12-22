// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.*
import ru.senyapunk.devsyncmessenger.data.remote.*
import ru.senyapunk.devsyncmessenger.data.repository.*
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.*
import ru.senyapunk.devsyncmessenger.ui.AuthenticatedApp
import ru.senyapunk.devsyncmessenger.ui.theme.DevSyncMessengerTheme

class AuthenticatedFlowTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun realRegistrationProfileInvitePrivateReplyAutomaticRefreshAndLogout() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = "http://10.0.2.2:3001/"
        val session = SessionStore(SecureLocalStore(context, "ui-account-" + UUID.randomUUID()))
        val account = RemoteAccountRepository(ApiFactory.account(base, session), session)
        val model =
            WorkspaceViewModel(
                RemoteWorkspaceRepository(ApiFactory.workspace(base, session)),
                LocalPreferencesStore(context, "ui-prefs-" + UUID.randomUUID()),
                SavedStateHandle(),
                account,
            )
        compose.setContent { DevSyncMessengerTheme { AuthenticatedApp(model, session, base) } }
        compose.onNodeWithText("Create account", substring = false).performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Native UI User")
        val email = "ui-" + UUID.randomUUID().toString().take(8) + "@example.test"
        compose.onAllNodes(hasSetTextAction())[1].performTextInput(email)
        compose.onAllNodes(hasSetTextAction())[2].performTextInput("Native-UI-password-2026")
        compose.onAllNodes(hasSetTextAction())[3].performTextInput("Native-UI-password-2026")
        compose.onNodeWithText("Continue", substring = false).performScrollTo().performClick()
        compose.waitUntil(20000) {
            model.state.value.account != null && !model.state.value.mutating
        }
        assertEquals(email, account.account.value!!.user.email)
        compose.onAllNodesWithText("Continue to workspace").assertCountEquals(0)
        compose.runOnIdle {
            model.back()
            model.close()
            model.open(WorkspaceScreen.WORKSPACE_PICKER)
        }
        assertEquals(WorkspaceScreen.VERIFY_EMAIL, model.state.value.screen)
        compose.onNodeWithText("1  -  2  -  3").performScrollTo().assertExists()
        capture("verify-email")
        val verificationCode = fixtureEmailCode(email)
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput(verificationCode)
        compose
            .onNode(hasText("Verify email") and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.waitUntil(10000) { model.state.value.screen == WorkspaceScreen.WORKSPACE_PICKER }
        val team = account.account.value!!.workspace!!
        compose.onNodeWithText(team.name).performClick()
        compose.waitUntil(10000) { model.state.value.screen == null }
        compose.waitUntil(10000) {
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(hasSetTextAction()).performTextInput("Message from authenticated UI")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(15000) {
            compose
                .onAllNodesWithText("Message from authenticated UI")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        val otherSession = SessionStore(SecureLocalStore(context, "ui-member-" + UUID.randomUUID()))
        val other = RemoteAccountRepository(ApiFactory.account(base, otherSession), otherSession)
        runBlocking {
            other.register(
                "Other UI Member",
                "member-" + UUID.randomUUID() + "@example.test",
                "Native-UI-password-2026",
            )
            verifyFixtureAccount(other)
            val invite = account.invite()
            other.joinWorkspace(invite.code)
            val remote = RemoteMessengerRepository(ApiFactory.create(base, otherSession))
            val conversation = remote.load(Conversation("")).conversation!!
            // Verify the live transport itself, even if the UI can fall back to REST.
            withTimeout(15000) {
                val requestId = UUID.randomUUID().toString()
                var accepted: Message? = null
                val event =
                    ApiFactory.events(base, session).stream(conversation.channelId).first { update
                        ->
                        if (update == ChannelUpdate.Ready) {
                            accepted =
                                remote.send(
                                    conversation,
                                    MessageDraft("Automatic update from another user"),
                                    requestId,
                                )
                        }
                        update is ChannelUpdate.Posted && update.message.requestId == requestId
                    }
                assertEquals(accepted, (event as ChannelUpdate.Posted).message)
            }
        }
        compose.waitUntil(15000) {
            compose
                .onAllNodesWithText("Automatic update from another user")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithContentDescription("Back / Channels").performClick()
        compose.onNodeWithText("+ Create channel").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("release-planning")
        compose
            .onNode(hasText("Create channel") and hasClickAction())
            .performScrollTo()
            .performClick()
        compose.waitUntil(15000) {
            model.state.value.screen == null &&
                compose.onAllNodesWithText("release-planning").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("2 members", substring = true) and hasClickAction()).performClick()
        compose.waitUntil(10000) { model.state.value.channelMembers?.members?.size == 2 }
        assertNull(model.state.value.screen)
        compose.onNodeWithText("Channel members").assertExists()
        compose.onNodeWithText("Other UI Member").assertExists()
        capture("channel-members", compose.onNode(isPopup()))
        val otherId = other.account.value!!.user.id
        val roleButtonIndex =
            model.state.value.channelMembers!!.members.indexOfFirst { it.id == otherId }
        compose.onAllNodesWithText("Change role")[roleButtonIndex].performClick()
        compose.onNodeWithText("Team Lead", substring = false).performClick()
        compose.onNodeWithText("Save role").performClick()
        compose.waitUntil(10000) {
            !model.state.value.mutating &&
                model.state.value.channelMembers?.members?.any {
                    it.id == otherId && it.role == "lead"
                } == true
        }
        runBlocking {
            other.refresh()
            assertEquals("lead", other.account.value!!.workspace!!.role)
        }
        compose.onNodeWithText("Close").performClick()
        assertNull(model.state.value.channelMembers)
        compose.onNodeWithText("release-planning").assertExists()
        compose.runOnIdle { model.open(WorkspaceScreen.PROFILE) }
        compose.onNodeWithText("Native UI User").assertExists()
        compose.onNodeWithText("Edit", useUnmergedTree = true).performClick()
        val name = compose.onNode(hasSetTextAction() and hasText("Native UI User"))
        name.performTextReplacement("Updated UI User")
        val edited = compose.onNode(hasSetTextAction() and hasText("Updated UI User"))
        edited.assertExists()
        // Invoke the visible button's action even if the IME is animating its bounds.
        compose
            .onNodeWithText("Save changes")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10000) {
            model.state.value.account?.user?.name == "Updated UI User" &&
                !model.state.value.mutating
        }
        runBlocking {
            account.refresh()
            assertEquals("Updated UI User", account.account.value!!.user.name)
        }
        compose.onNodeWithText("Sign out", substring = false).performScrollTo().performClick()
        compose.waitUntil(10000) { account.account.value == null && !model.state.value.mutating }
        compose.onNodeWithText("Build together\nwithout the noise").assertExists()
        compose.onAllNodesWithText("Message from authenticated UI").assertCountEquals(0)
        runBlocking { other.logout() }
    }

    private fun capture(name: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
            node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
