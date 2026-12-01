// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.DemoData
import ru.senyapunk.devsyncmessenger.domain.*
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.*
import ru.senyapunk.devsyncmessenger.ui.DevSyncApp
import ru.senyapunk.devsyncmessenger.ui.theme.DevSyncMessengerTheme

/** Isolated UI fixture. Auth preview never creates a session or sends an email. */
class WorkspaceFlowTest {
    @get:Rule val compose = createComposeRule()
    private val preferences = MemoryPreferences()
    private lateinit var workspace: WorkspaceViewModel
    private lateinit var messenger: MessengerViewModel

    private fun launch(
        messages: List<Message> = DemoData.messages,
        savedState: SavedStateHandle = SavedStateHandle(),
    ) {
        messenger =
            MessengerViewModel(
                object : MessengerRepository {
                    override suspend fun load(conversation: Conversation) =
                        MessengerSnapshot(
                            DemoData.channels,
                            messages.filter { it.channelId == conversation.channelId },
                            DemoData.replies.filter { it.parentId == conversation.parentId },
                        )

                    override suspend fun send(
                        conversation: Conversation,
                        draft: MessageDraft,
                        requestId: String,
                    ) = DemoData.messages.first().copy(text = draft.text)
                },
                savedState,
            )
        workspace = WorkspaceViewModel(FakeWorkspace(), preferences, SavedStateHandle())
        compose.setContent { DevSyncMessengerTheme { DevSyncApp(messenger, workspace) } }
        compose.waitUntil(10000) { messenger.state.value.connection == Connection.ONLINE }
    }

    @Test
    fun swipesOpenChatsAndMoveBetweenSections() {
        launch(
            messages =
                DemoData.messages.map { message ->
                    if (message.kind == MessageKind.CODE) {
                        message.copy(
                            code = "const cache = " + "'cache-value' + ".repeat(20) + "'';"
                        )
                    } else message
                },
            savedState = SavedStateHandle(mapOf("screen" to Screen.CHANNELS.name)),
        )
        val searchTab = compose.onNode(hasText("Search") and isSelectable())
        val channelsTab = compose.onNode(hasText("Channels") and isSelectable())
        val bottomBar = compose.onNodeWithTag("bottomNavigation")
        val indicator = compose.onNodeWithTag("bottomNavigationIndicator")
        val barBounds = bottomBar.fetchSemanticsNode().boundsInRoot
        fun left() = compose.onRoot().performTouchInput { swipeLeft(startX = width * 0.8f) }
        fun right() = compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f) }
        fun assertWorkspaceScreen(screen: WorkspaceScreen) {
            compose.waitUntil(5000) { workspace.state.value.screen == screen }
            assertEquals(barBounds, bottomBar.fetchSemanticsNode().boundsInRoot)
        }

        searchTab.performClick()
        assertWorkspaceScreen(WorkspaceScreen.SEARCH)
        right()
        assertWorkspaceScreen(WorkspaceScreen.CHATS)
        right()
        assertWorkspaceScreen(WorkspaceScreen.CHATS)
        left()
        assertWorkspaceScreen(WorkspaceScreen.SEARCH)

        channelsTab.performClick()
        compose.onNodeWithText("backend-core").performScrollTo().performClick()
        val codeScroll =
            compose.onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange),
                useUnmergedTree = true,
            )
        codeScroll.performScrollTo().performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertNull(workspace.state.value.screen)
            assertEquals(Screen.CHAT, messenger.state.value.screen)
        }
        assertTrue(
            codeScroll
                .fetchSemanticsNode()
                .config[SemanticsProperties.HorizontalScrollAxisRange]
                .value() > 0f
        )

        channelsTab.performClick()
        compose.onNodeWithText("mobile-client").performScrollTo().performClick()
        compose.runOnIdle { messenger.updateDraft("Keep this chat draft") }
        val chatTitle = compose.onNodeWithText("mobile-client")
        val restingChatTitle = chatTitle.fetchSemanticsNode().boundsInRoot.left
        val channelsIndicator = indicator.fetchSemanticsNode().boundsInRoot.center.x
        searchTab.performClick()
        assertWorkspaceScreen(WorkspaceScreen.SEARCH)
        searchTab.assertIsSelected()
        val searchIndicator = indicator.fetchSemanticsNode().boundsInRoot.center.x
        assertTrue("Search is to the right of Channels", searchIndicator > channelsIndicator)

        compose.mainClock.autoAdvance = false
        try {
            right()
            compose.mainClock.advanceTimeBy(80)
            compose.runOnIdle {
                assertNull(workspace.state.value.screen)
                assertEquals(Screen.CHAT, messenger.state.value.screen)
                assertEquals("mobile-client", messenger.state.value.conversation.channelId)
            }
            val animatedIndicator = indicator.fetchSemanticsNode().boundsInRoot.center.x
            assertTrue(
                "Indicator interpolates between Search and Channels",
                animatedIndicator > channelsIndicator && animatedIndicator < searchIndicator,
            )
            assertTrue(
                "The chat enters from the left after a right swipe",
                chatTitle.fetchSemanticsNode().boundsInRoot.left < restingChatTitle,
            )
            assertEquals(barBounds, bottomBar.fetchSemanticsNode().boundsInRoot)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        channelsTab.assertIsSelected()
        compose.onNodeWithText("Keep this chat draft").assertIsDisplayed()
        assertEquals(channelsIndicator, indicator.fetchSemanticsNode().boundsInRoot.center.x, 1f)

        right()
        assertWorkspaceScreen(WorkspaceScreen.CHATS)
        compose.onNodeWithText("# mobile-client").assertIsDisplayed()
        val chatsTitle = compose.onNodeWithText("Chats")
        val startLeft = chatsTitle.fetchSemanticsNode().boundsInRoot.left
        var minimumShift = 0f
        compose.onRoot().performTouchInput {
            minimumShift = 8.dp.toPx()
            down(center)
            moveTo(center - Offset(42.dp.toPx(), 0f), delayMillis = 110)
        }
        try {
            val dragLeft = chatsTitle.fetchSemanticsNode().boundsInRoot.left
            assertTrue("Chats moves with the drag", startLeft - dragLeft >= minimumShift)
            assertEquals(barBounds, bottomBar.fetchSemanticsNode().boundsInRoot)
        } finally {
            compose.onRoot().performTouchInput { up() }
        }
        compose.waitForIdle()
        assertEquals(startLeft, chatsTitle.fetchSemanticsNode().boundsInRoot.left, 1f)
        assertWorkspaceScreen(WorkspaceScreen.CHATS)

        compose.onRoot().performTouchInput { swipeUp() }
        assertWorkspaceScreen(WorkspaceScreen.CHATS)
        left()
        compose.waitUntil(5000) { workspace.state.value.screen == null }
        compose.runOnIdle {
            assertEquals(Screen.CHAT, messenger.state.value.screen)
            assertEquals("mobile-client", messenger.state.value.conversation.channelId)
        }
        compose.onNodeWithText("Keep this chat draft").assertIsDisplayed()
        assertEquals(barBounds, bottomBar.fetchSemanticsNode().boundsInRoot)
        left()
        assertWorkspaceScreen(WorkspaceScreen.SEARCH)
        searchTab.assertIsSelected()

        channelsTab.performClick()
        compose.onNodeWithText("backend-core").performScrollTo().performClick()
        searchTab.performClick()
        assertWorkspaceScreen(WorkspaceScreen.SEARCH)
        left()
        compose.waitUntil(5000) {
            workspace.state.value.screen == null && messenger.state.value.screen == Screen.THREAD
        }
        compose.onNode(hasText("Threads") and isSelectable()).assertIsSelected()
        assertEquals(barBounds, bottomBar.fetchSemanticsNode().boundsInRoot)
        left()
        assertWorkspaceScreen(WorkspaceScreen.INTEGRATIONS)
    }

    @Test
    fun searchOpensMatchingMessageAndIntegrationChangesAreVisible() {
        launch()
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("cache")
        compose.waitUntil(10000) { workspace.state.value.results.isNotEmpty() }
        compose.onNodeWithText("cache.ts · Dev Patel").performClick()
        compose.waitUntil(10000) { workspace.state.value.screen == null }
        compose.waitForIdle()
        assertEquals("m3", messenger.state.value.focusMessageId)
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Integrations").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Integrations").performClick()
        compose.waitUntil(10000) {
            workspace.state.value.screen == WorkspaceScreen.INTEGRATIONS &&
                !workspace.state.value.loading
        }
        compose.waitForIdle()
        compose.onNodeWithText("+    Add webhook").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("New CI")
        compose.onNode(hasText("# backend-core") and hasClickAction()).performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(10000) { workspace.state.value.integrations.any { it.name == "New CI" } }
        compose.onNodeWithText("New CI").assertIsDisplayed()
        compose.onNodeWithContentDescription("Manage New CI").performClick()
        compose.onNodeWithText("Remove webhook").performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.waitUntil(10000) { workspace.state.value.integrations.none { it.name == "New CI" } }
    }

    @Test
    fun editProfileSavesAndSettingsAffectTheRenderedState() {
        launch()
        compose.runOnIdle { workspace.open(WorkspaceScreen.PROFILE) }
        compose.onNodeWithText("Edit", useUnmergedTree = true).performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Test Engineer")
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("@engineer")
        compose.onNodeWithText("Save changes").performScrollTo().performClick()
        compose.onNodeWithText("Test Engineer").assertIsDisplayed()
        assertEquals("engineer", preferences.value.handle)
        compose.onNodeWithText("Settings").performScrollTo().performClick()
        compose.onAllNodes(isToggleable())[0].performClick()
        compose.runOnIdle { assertTrue(preferences.value.compact) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Notifications").performScrollTo().performClick()
        compose.onNodeWithText("System").performClick()
        compose.onNodeWithText("GitHub Actions · passed").assertExists()
    }

    @Test
    fun allThirteenAdditionalRoutesRenderAndPreserveMessengerDraft() {
        launch()
        compose.runOnIdle { messenger.updateDraft("Keep this draft") }
        val names =
            listOf(
                "04-search",
                "05-integrations",
                "06-chats",
                "07-welcome",
                "08-sign-in",
                "09-create-account",
                "10-verify-email",
                "11-reset-password",
                "12-workspaces",
                "13-profile",
                "14-edit-profile",
                "15-settings",
                "16-notifications",
            )
        WorkspaceScreen.entries
            .filterNot {
                it in
                    listOf(
                        WorkspaceScreen.MEMBERS,
                        WorkspaceScreen.CREATE_CHANNEL,
                        WorkspaceScreen.GITHUB_CONNECT,
                        WorkspaceScreen.GITHUB_WORKSPACE,
                    )
            }
            .forEachIndexed { index, screen ->
                compose.runOnIdle {
                    workspace.close()
                    workspace.open(screen)
                }
                compose.waitUntil(10000) { !workspace.state.value.loading }
                compose.waitForIdle()
                if (screen != WorkspaceScreen.WELCOME)
                    compose.onAllNodesWithText(screen.title).onFirst().assertExists()
                val directory =
                    File(
                        InstrumentationRegistry.getInstrumentation()
                            .targetContext
                            .getExternalFilesDir(null),
                        "screenshots-new",
                    )
                directory.mkdirs()
                File(directory, names[index] + ".png").outputStream().use {
                    compose
                        .onRoot()
                        .captureToImage()
                        .asAndroidBitmap()
                        .compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        compose.runOnIdle { workspace.close() }
        compose.onNodeWithText("Keep this draft").assertExists()
    }

    private class MemoryPreferences : PreferencesStore {
        var value = LocalPreferences()

        override fun read() = value

        override fun write(value: LocalPreferences) {
            this.value = value
        }
    }

    private class FakeWorkspace : WorkspaceRepository {
        private var configured =
            listOf(
                Integration("github", "GitHub Actions", "devops-alerts", "unconfigured"),
                Integration("gitlab", "GitLab CI", "backend-core", "unconfigured"),
            )

        override suspend fun search(query: String, filter: String) = listOf(DemoData.messages[2])

        override suspend fun activity() = DemoData.messages + DemoData.replies

        override suspend fun integrations() = configured

        override suspend fun addIntegration(
            name: String,
            channelId: String,
            provider: String,
        ): Integration {
            val value = Integration("new", name, channelId, "unconfigured")
            configured = configured + value
            return value
        }

        override suspend fun removeIntegration(id: String) {
            configured = configured.filterNot { it.id == id }
        }

        override suspend fun openDirect(person: String) =
            DemoData.channels.first().copy(id = "dm-$person", direct = true)
    }
}
