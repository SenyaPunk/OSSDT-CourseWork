// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import androidx.lifecycle.SavedStateHandle
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.DemoData
import ru.senyapunk.devsyncmessenger.domain.MessengerRepository
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.Connection
import ru.senyapunk.devsyncmessenger.presentation.MessengerViewModel
import ru.senyapunk.devsyncmessenger.presentation.Screen

@OptIn(ExperimentalCoroutinesApi::class)
class MessengerViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `draft and code mode belong to each conversation and survive saved state reconstruction`() =
        runTest(dispatcher) {
            val handle = SavedStateHandle()
            val model = MessengerViewModel(FakeRepository(), handle)
            runCurrent()
            model.updateDraft("  val answer = 42\n")
            model.toggleCode()
            model.openThread(DemoData.messages[1])
            runCurrent()
            assertEquals("", model.state.value.draft.text)
            model.updateDraft("Reply draft")
            model.back()
            runCurrent()
            assertEquals("  val answer = 42\n", model.state.value.draft.text)
            assertTrue(model.state.value.draft.isCode)
            val restored =
                MessengerViewModel(
                    FakeRepository(),
                    SavedStateHandle(handle.keys().associateWith { handle.get<Any>(it) }),
                )
            runCurrent()
            assertEquals(model.state.value.draft, restored.state.value.draft)
        }

    @Test
    fun `failed reload preserves real history instead of substituting demo data`() =
        runTest(dispatcher) {
            val repository = FakeRepository()
            val model = MessengerViewModel(repository, SavedStateHandle())
            runCurrent()
            val realMessage =
                DemoData.messages.first().copy(id = "real-message", text = "Actual server history")
            repository.roots = listOf(realMessage)
            model.refresh()
            runCurrent()
            repository.failLoad = true
            model.refresh()
            runCurrent()
            assertEquals(Connection.OFFLINE, model.state.value.connection)
            assertEquals(listOf(realMessage), model.state.value.messages)
            assertFalse(model.state.value.canSend)
        }

    @Test
    fun `first connection failure is explicitly demo and cannot send`() =
        runTest(dispatcher) {
            val model =
                MessengerViewModel(FakeRepository().apply { failLoad = true }, SavedStateHandle())
            runCurrent()
            model.updateDraft("Must not pretend delivery")
            assertEquals(Connection.DEMO, model.state.value.connection)
            assertEquals(DemoData.messages, model.state.value.messages)
            assertFalse(model.state.value.canSend)
        }

    @Test
    fun `late cancelled load cannot overwrite the new channel`() =
        runTest(dispatcher) {
            val old = CompletableDeferred<MessengerSnapshot>()
            val repository =
                FakeRepository().apply {
                    loadOverride = { conversation ->
                        if (conversation.channelId == "backend-core")
                            withContext(NonCancellable) { old.await() }
                        else MessengerSnapshot(DemoData.channels, emptyList(), emptyList())
                    }
                }
            val model = MessengerViewModel(repository, SavedStateHandle())
            runCurrent()
            model.openChannel(DemoData.channels[2])
            runCurrent()
            old.complete(MessengerSnapshot(DemoData.channels, DemoData.messages, emptyList()))
            runCurrent()
            assertEquals("mobile-client", model.state.value.conversation.channelId)
            assertTrue(model.state.value.messages.isEmpty())
            assertFalse(model.state.value.loading)
        }

    @Test
    fun `failed send retains exact code and retries with the same idempotency key`() =
        runTest(dispatcher) {
            val repository = FakeRepository().apply { failSend = true }
            val model = MessengerViewModel(repository, SavedStateHandle())
            runCurrent()
            model.toggleCode()
            val source = "  fun main() {\n\tprintln(42)\n}\n"
            model.updateDraft(source)
            model.send()
            runCurrent()
            assertEquals(source, model.state.value.draft.text)
            assertFalse(model.state.value.sending)
            val firstKey = repository.keys.single()
            repository.failSend = false
            model.send()
            runCurrent()
            assertEquals(listOf(firstKey, firstKey), repository.keys)
            assertEquals(source, model.state.value.messages.last().code)
            assertEquals("", model.state.value.draft.text)
        }

    @Test
    fun `pending send blocks duplicate taps edits and navigation and updates thread counter`() =
        runTest(dispatcher) {
            val acknowledgement = CompletableDeferred<Message>()
            val repository =
                FakeRepository().apply {
                    sendOverride = { conversation, draft ->
                        acknowledgement
                            .await()
                            .copy(
                                channelId = conversation.channelId,
                                parentId = conversation.parentId,
                                text = draft.text,
                            )
                    }
                }
            val model = MessengerViewModel(repository, SavedStateHandle())
            runCurrent()
            model.openThread(DemoData.messages[1])
            runCurrent()
            model.updateDraft("New answer")
            model.send()
            model.send()
            runCurrent()
            model.updateDraft("Accidental replacement")
            model.back()
            assertEquals(Screen.THREAD, model.state.value.screen)
            assertEquals("New answer", model.state.value.draft.text)
            assertEquals(1, repository.keys.size)
            acknowledgement.complete(DemoData.messages.first().copy(id = "new-reply"))
            runCurrent()
            assertEquals(4, model.state.value.replies.size)
            assertEquals(4, model.state.value.parent?.replies)
            assertFalse(model.state.value.sending)
        }

    @Test
    fun `empty and oversized text cannot be submitted and code has its own larger limit`() =
        runTest(dispatcher) {
            val repository = FakeRepository()
            val model = MessengerViewModel(repository, SavedStateHandle())
            runCurrent()
            model.updateDraft("   ")
            model.send()
            runCurrent()
            assertTrue(repository.keys.isEmpty())
            model.updateDraft("x".repeat(4001))
            assertEquals("   ", model.state.value.draft.text)
            model.toggleCode()
            model.updateDraft("x".repeat(4001))
            assertTrue(model.state.value.canSend)
            model.toggleCode()
            assertTrue(model.state.value.draft.isCode)
        }

    @Test
    fun `deleting a thread root returns to the channel and deleting the channel keeps the list open`() =
        runTest(dispatcher) {
            val repository = FakeRepository()
            val model = MessengerViewModel(repository, SavedStateHandle())
            runCurrent()
            val root = model.state.value.messages.first { it.replies > 0 }
            val channel = model.state.value.channel!!
            model.openThread(root)
            runCurrent()
            model.deleteMessage(root)
            runCurrent()
            assertEquals(Screen.CHAT, model.state.value.screen)
            assertTrue(model.state.value.replies.isEmpty())
            assertFalse(model.state.value.messages.any { it.id == root.id })

            model.deleteChannel(channel)
            runCurrent()
            assertEquals(Screen.CHANNELS, model.state.value.screen)
            assertFalse(model.state.value.channels.any { it.id == channel.id })
            assertFalse(model.state.value.moderating)
        }

    @Test
    fun liveMessageSurvivesOlderRestSnapshotAndNavigationCancelsTheOldSubscription() =
        runTest(dispatcher) {
            val repository = FakeRepository()
            val model = MessengerViewModel(repository, SavedStateHandle())
            backgroundScope.launch { model.observeUpdates() }
            runCurrent()
            val stale = CompletableDeferred<MessengerSnapshot>()
            repository.loadOverride = { stale.await() }
            repository.events.emit(ChannelUpdate.Ready)
            runCurrent()
            assertEquals(2, repository.loads)
            val posted = DemoData.messages.first().copy(id = "new")
            repository.events.emit(ChannelUpdate.Posted(posted))
            runCurrent()
            assertEquals(posted, model.state.value.messages.last())
            stale.complete(MessengerSnapshot(DemoData.channels, DemoData.messages, emptyList()))
            runCurrent()
            assertEquals(posted, model.state.value.messages.last())
            repository.loadOverride = null
            model.openChannel(DemoData.channels[2])
            runCurrent()
            assertEquals(listOf("mobile-client"), repository.subscriptions)
            repository.events.emit(ChannelUpdate.Posted(posted))
            runCurrent()
            assertTrue(model.state.value.messages.isEmpty())
            model.showChannels()
            runCurrent()
            assertTrue(repository.subscriptions.isEmpty())
        }

    @Test
    fun streamEchoBeforePostResponseAppearsOnlyOnceAndUpdatesTheThreadImmediately() =
        runTest(dispatcher) {
            val acknowledgement = CompletableDeferred<Message>()
            val repository =
                FakeRepository().apply { sendOverride = { _, _ -> acknowledgement.await() } }
            val model = MessengerViewModel(repository, SavedStateHandle())
            backgroundScope.launch { model.observeUpdates() }
            runCurrent()
            repository.events.emit(ChannelUpdate.Ready)
            model.openThread(DemoData.messages[1])
            runCurrent()
            model.updateDraft("New answer")
            model.send()
            runCurrent()
            val reply =
                DemoData.replies
                    .first()
                    .copy(id = "new", text = "New answer", requestId = repository.keys.single())
            repository.events.emit(ChannelUpdate.Posted(reply, 4))
            runCurrent()
            assertEquals(reply, model.state.value.replies.last())
            assertEquals(4, model.state.value.parent?.replies)
            assertTrue(model.state.value.sending)
            acknowledgement.complete(reply)
            runCurrent()
            assertEquals(4, model.state.value.replies.size)
            assertFalse(model.state.value.sending)
            repository.events.emit(ChannelUpdate.Refresh)
            runCurrent()
            assertEquals(3, model.state.value.replies.size)
        }

    @Test
    fun streamReconcilesEveryThirtySecondsAndRestPollingResumesAfterFailure() =
        runTest(dispatcher) {
            val repository = FakeRepository()
            val model = MessengerViewModel(repository, SavedStateHandle())
            backgroundScope.launch { model.observeUpdates() }
            runCurrent()
            assertEquals(1, repository.loads)
            repository.events.emit(ChannelUpdate.Ready)
            runCurrent()
            advanceTimeBy(30_000)
            assertEquals(2, repository.loads)
            runCurrent()
            assertEquals(3, repository.loads)
            repository.breakStream = true
            repository.events.emit(ChannelUpdate.Refresh)
            runCurrent()
            advanceTimeBy(2500)
            runCurrent()
            assertEquals(4, repository.loads)
            repository.breakStream = false
            advanceTimeBy(500)
            runCurrent()
            repository.events.emit(ChannelUpdate.Ready)
            runCurrent()
            assertEquals(5, repository.loads)
        }

    private class FakeRepository : MessengerRepository {
        val events = MutableSharedFlow<ChannelUpdate>()
        val subscriptions = mutableListOf<String>()
        var breakStream = false
        var loads = 0

        override fun updates(channelId: String) = flow {
            subscriptions += channelId
            try {
                if (breakStream) throw IOException("Disconnected")
                events.collect {
                    if (breakStream) throw IOException("Disconnected")
                    emit(it)
                }
            } finally {
                subscriptions.remove(channelId)
            }
        }

        var roots = DemoData.messages
        private var channels = DemoData.channels
        var failLoad = false
        var failSend = false
        val keys = mutableListOf<String>()
        var loadOverride: (suspend (Conversation) -> MessengerSnapshot)? = null
        var sendOverride: (suspend (Conversation, MessageDraft) -> Message)? = null

        override suspend fun load(conversation: Conversation): MessengerSnapshot {
            loads++
            loadOverride?.let {
                return it(conversation)
            }
            if (failLoad) throw IOException("Network unavailable")
            return MessengerSnapshot(
                channels,
                roots.filter { it.channelId == conversation.channelId },
                DemoData.replies.filter { it.parentId == conversation.parentId },
            )
        }

        override suspend fun deleteMessage(message: Message) {
            roots = roots.withoutDeleted(message)
        }

        override suspend fun deleteChannel(channel: Channel) {
            channels = channels.filterNot { it.id == channel.id }
        }

        override suspend fun send(
            conversation: Conversation,
            draft: MessageDraft,
            requestId: String,
        ): Message {
            keys += requestId
            if (failSend) throw IOException("Response lost")
            sendOverride?.let {
                return it(conversation, draft)
            }
            return DemoData.messages
                .first()
                .copy(
                    id = "sent",
                    channelId = conversation.channelId,
                    parentId = conversation.parentId,
                    text = if (draft.isCode) "Code snippet" else draft.text.trim(),
                    kind = if (draft.isCode) MessageKind.CODE else MessageKind.TEXT,
                    code = if (draft.isCode) draft.text else null,
                )
        }
    }
}
