// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.DemoData
import ru.senyapunk.devsyncmessenger.domain.MessengerRepository
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.Connection
import ru.senyapunk.devsyncmessenger.presentation.MessengerViewModel
import ru.senyapunk.devsyncmessenger.ui.DevSyncApp
import ru.senyapunk.devsyncmessenger.ui.components.MessageRow
import ru.senyapunk.devsyncmessenger.ui.screens.ChannelCard
import ru.senyapunk.devsyncmessenger.ui.theme.DevSyncMessengerTheme

/**
 * UI tests have an isolated in-memory repository: no user's history, ports, or fixed server
 * counters.
 */
class MessengerFlowTest {
    @get:Rule val compose = createComposeRule()
    private val clipboard = RecordingClipboard()

    private fun launch(): MessengerViewModel {
        val model = MessengerViewModel(InMemoryRepository(), SavedStateHandle())
        compose.setContent {
            CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                DevSyncMessengerTheme { DevSyncApp(model) }
            }
        }
        // The repository can finish loading before the activity has drawn its first frame.
        compose.waitUntil(10000) {
            model.state.value.connection == Connection.ONLINE &&
                compose
                    .onAllNodesWithContentDescription("Add attachment")
                    .fetchSemanticsNodes(atLeastOneRootRequired = false)
                    .isNotEmpty()
        }
        return model
    }

    @Test
    fun channelsChatThreadSendAndExactCopy() {
        val model = launch()
        capture("01-chat")
        compose.onNodeWithContentDescription("Add attachment").performClick()
        compose.onNodeWithText("Photos").assertIsDisplayed()
        compose.onNodeWithText("Files").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Add attachment").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Integrations").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Integrations").fetchSemanticsNodes().isEmpty()
        }
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Back / Channels").performClick()
        compose.onNodeWithText("DevSync Engineering").assertIsDisplayed()
        capture("02-channels")
        compose.onNodeWithText("backend-core").performClick()
        compose.onNodeWithText("◌  3 replies  ›").performClick()
        compose.onNodeWithText("Replying to Meera Kapoor").assertIsDisplayed()
        capture("03-thread")
        compose.onNode(hasSetTextAction()).performTextInput("New isolated reply")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(10000) { model.state.value.replies.size == 4 }
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("New isolated reply").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("New isolated reply").assertExists()
        compose.onNodeWithContentDescription("Close thread").performClick()
        compose.onNodeWithText("◌  4 replies  ›").assertExists()
        compose.onNodeWithText("Copy").performClick()
        compose.onNodeWithText("Copied").assertExists()
        compose.runOnIdle { assertEquals(DemoData.messages[2].code, clipboard.getText()?.text) }
    }

    @Test
    fun messageWithoutRepliesCanStartThreadAndDraftSurvivesNavigation() {
        val model = launch()
        compose.onNode(hasSetTextAction()).performTextInput("Draft for channel")
        compose.onNodeWithText(DemoData.messages[0].text).performTouchInput { longClick() }
        compose.onNodeWithText("Replying to Arjun Rao").assertIsDisplayed()
        compose.onNodeWithText("0 replies").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("First reply")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(10000) { model.state.value.replies.size == 1 }
        compose.onNodeWithContentDescription("Close thread").performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("Draft for channel")
        compose.onNodeWithText("◌  1 replies  ›").assertExists()
    }

    @Test
    fun moderationMenusKeepMessageAndChannelSpacing() {
        val message = DemoData.messages.first().copy(kind = MessageKind.TEXT, replies = 0)
        val channel = DemoData.channels.first()
        var deleted = false
        compose.setContent {
            DevSyncMessengerTheme {
                Column {
                    Box(Modifier.testTag("message-member")) {
                        MessageRow(
                            message.copy(author = "Member author", text = "Member message"),
                            allowThread = false,
                        ) {}
                    }
                    Box(Modifier.testTag("message-admin")) {
                        MessageRow(
                            message.copy(author = "Admin author", text = "Admin message"),
                            allowThread = false,
                            delete = { deleted = true },
                        ) {}
                    }
                    Box(Modifier.testTag("channel-member")) { ChannelCard(channel, open = {}) }
                    Box(Modifier.testTag("channel-admin")) {
                        ChannelCard(channel, open = {}, setPinned = { _, _ -> }, delete = {})
                    }
                }
            }
        }

        fun textTop(text: String): Float =
            compose
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
                .top

        fun height(tag: String): Float =
            compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.height

        assertEquals(
            textTop("Member message") - textTop("Member author"),
            textTop("Admin message") - textTop("Admin author"),
            1f,
        )
        assertEquals(height("message-member"), height("message-admin"), 1f)
        assertEquals(height("channel-member"), height("channel-admin"), 1f)
        compose.onNodeWithContentDescription("Message options").performClick()
        compose.onNodeWithText("Delete message").performClick()
        compose.runOnIdle { assertTrue(deleted) }
    }

    @Test
    fun workflowRunButtonOpensTheExactGitHubUrl() {
        val runUrl = "https://github.com/dev-team/mobile.app/actions/runs/123456"
        val workflow =
            DemoData.messages
                .first()
                .copy(
                    kind = MessageKind.BUILD,
                    text = "Workflow Android build",
                    githubRunUrl = runUrl,
                    replies = 0,
                )
        var openedUrl: String? = null
        val browser =
            object : UriHandler {
                override fun openUri(uri: String) {
                    openedUrl = uri
                }
            }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides browser) {
                DevSyncMessengerTheme {
                    Column {
                        MessageRow(workflow, allowThread = false) {}
                        MessageRow(workflow.copy(githubRunUrl = null), allowThread = false) {}
                    }
                }
            }
        }

        compose.onAllNodesWithText("Open run on GitHub").assertCountEquals(1)
        compose.onNodeWithText("Open run on GitHub").performClick()
        compose.runOnIdle { assertEquals(runUrl, openedUrl) }
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
            compose
                .onRoot()
                .captureToImage()
                .asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private class RecordingClipboard : androidx.compose.ui.platform.ClipboardManager {
        private var value: AnnotatedString? = null

        override fun getText(): AnnotatedString? = value

        override fun setText(annotatedString: AnnotatedString) {
            value = annotatedString
        }
    }

    private class InMemoryRepository : MessengerRepository {
        private var roots = DemoData.messages
        private var replies = DemoData.replies

        override suspend fun load(conversation: Conversation): MessengerSnapshot =
            MessengerSnapshot(
                DemoData.channels,
                roots
                    .filter { it.channelId == conversation.channelId }
                    .map { root -> root.copy(replies = replies.count { it.parentId == root.id }) },
                replies.filter { it.parentId == conversation.parentId },
            )

        override suspend fun send(
            conversation: Conversation,
            draft: MessageDraft,
            requestId: String,
        ): Message {
            val message =
                Message(
                    requestId,
                    conversation.channelId,
                    conversation.parentId,
                    "Test user",
                    "T",
                    "12:00",
                    draft.text,
                )
            if (conversation.parentId == null) roots = roots + message
            else replies = replies + message
            return message
        }
    }
}
