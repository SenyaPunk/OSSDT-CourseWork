// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.presentation

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel as SignalChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import ru.senyapunk.devsyncmessenger.data.AttachmentImages
import ru.senyapunk.devsyncmessenger.data.DemoData
import ru.senyapunk.devsyncmessenger.domain.MessengerRepository
import ru.senyapunk.devsyncmessenger.domain.model.*

/** Owns navigation and async work. Composables only render immutable state and dispatch actions. */
class MessengerViewModel(
    private val repository: MessengerRepository,
    private val savedState: SavedStateHandle,
    private val authenticated: Boolean = false,
) : ViewModel() {
    private val history = mutableMapOf<String, List<Message>>()
    private val threadHistory = mutableMapOf<String, List<Message>>()
    private var loadJob: Job? = null
    private var arrivalsDuringLoad: MutableList<ChannelUpdate.Posted>? = null
    private var generation = 0
    private var hasRemoteData = false
    private val restoredDrafts = mutableSetOf<String>()

    private fun saveDraftNow() {
        if (!repository.offlineQueueSupported) return
        val current = state.value
        viewModelScope.launch {
            try {
                repository.saveDraft(current.conversation, current.draft)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notify("Unable to save the draft on this device.")
            }
        }
    }

    private val initialConversation =
        Conversation(
            savedState["channel"] ?: if (authenticated) "" else "backend-core",
            savedState["parent"],
        )
    private val mutableState =
        MutableStateFlow(
            MessengerUiState(
                screen =
                    savedState.get<String>("screen")?.let { name ->
                        Screen.entries.find { it.name == name }
                    } ?: Screen.CHAT,
                conversation = initialConversation,
                draft = readDraft(initialConversation),
                queueEnabled = repository.offlineQueueSupported,
                lastOpenedChannelId = savedState["lastOpenedChannel"],
            )
        )
    val state = mutableState.asStateFlow()

    init {
        refresh()
    }

    suspend fun observeUpdates() {
        state
            .map { if (it.screen == Screen.CHANNELS) "" else it.conversation.channelId }
            .distinctUntilChanged()
            .collectLatest { watchChannel(it) }
    }

    private suspend fun watchChannel(channelId: String) = coroutineScope {
        val refreshRequests = SignalChannel<Unit>(SignalChannel.CONFLATED)
        var streaming = false
        launch {
            for (request in refreshRequests) {
                // A reconnect or a deletion during a POST/GET still needs a subsequent snapshot.
                loadJob?.join()
                state.first { !it.sending && !it.moderating }
                refresh(background = true)
            }
        }
        if (channelId.isNotBlank())
            launch {
                var retryMs = 1000L
                while (isActive) {
                    repository
                        .updates(channelId)
                        .catch {
                            // Closed socket, expired session or an older server. REST remains
                            // available.
                        }
                        .collect { event ->
                            if (state.value.conversation.channelId != channelId) return@collect
                            when (event) {
                                ChannelUpdate.Ready -> {
                                    retryMs = 1000L
                                    streaming = true
                                    refreshRequests.trySend(Unit)
                                }
                                ChannelUpdate.Refresh -> refreshRequests.trySend(Unit)
                                is ChannelUpdate.Posted -> receive(event)
                            }
                        }
                    streaming = false
                    delay(retryMs)
                    retryMs = (retryMs * 2).coerceAtMost(30_000L)
                }
            }
        // Keep retrying the offline queue on the original schedule. A healthy stream only needs
        // occasional reconciliation for profile changes, other channels and cached history.
        var ticks = 0
        while (isActive) {
            delay(2500)
            val current = state.value
            if (
                !streaming ||
                    current.connection != Connection.ONLINE ||
                    ++ticks >= 12 ||
                    current.messages.any { it.delivery == "queued" } ||
                    current.replies.any { it.delivery == "queued" }
            ) {
                ticks = 0
                if (loadJob?.isActive != true) refreshRequests.trySend(Unit)
            }
        }
    }

    private fun receive(update: ChannelUpdate.Posted) {
        val message = update.message
        val current = state.value
        if (message.channelId != current.conversation.channelId) return
        arrivalsDuringLoad?.add(update)
        val roots = update.roots(current.messages)
        history[message.channelId] = roots
        val parent = message.parentId
        if (
            parent != null && (parent == current.conversation.parentId || parent in threadHistory)
        ) {
            threadHistory[parent] = threadHistory[parent].orEmpty().mergeDelivery(message)
        }
        mutableState.update {
            it.copy(
                messages = roots,
                replies = it.conversation.parentId?.let(threadHistory::get).orEmpty(),
            )
        }
    }

    private var draftJob: Job? = null

    private fun persistDraft() {
        if (!repository.offlineQueueSupported) return
        val current = state.value
        draftJob?.cancel()
        draftJob =
            viewModelScope.launch {
                delay(150)
                try {
                    repository.saveDraft(current.conversation, current.draft)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    notify("Unable to save the draft on this device.")
                }
            }
    }

    fun attach(file: PendingAttachment) {
        if (state.value.sending) return
        if (
            file.data.size !in 1..1048576 ||
                file.name.length !in 1..120 ||
                file.name.any { it == '/' || it == '\\' || it.code < 32 }
        ) {
            notify("Choose a file of 1 byte to 1 MiB with a valid name.")
            return
        }
        savedState.remove<String>("request:${state.value.conversation.key}")
        mutableState.update { it.copy(attachment = file, draft = it.draft.copy(isCode = false)) }
    }

    fun removeAttachment() {
        if (!state.value.sending) mutableState.update { it.copy(attachment = null) }
    }

    fun download(message: Message) {
        if (message.delivery != "sent") {
            notify("This file is waiting for delivery.")
            return
        }
        if (downloadJob?.isActive == true || state.value.document != null) return
        downloadJob =
            viewModelScope.launch {
                try {
                    val document = repository.download(message)
                    mutableState.update { it.copy(document = document) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    notify("Unable to download the attachment.")
                }
            }
    }

    private var downloadJob: Job? = null

    suspend fun loadAttachmentPreview(message: Message): Bitmap? {
        val document = repository.download(message)
        return withContext(Dispatchers.IO) { AttachmentImages.preview(document.bytes) }
    }

    fun consumeDocument() {
        mutableState.update { it.copy(document = null) }
    }

    fun retryPending(message: Message) {
        viewModelScope.launch {
            try {
                message.requestId?.let { repository.retryPending(it) }
                refresh()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notify("Unable to retry the message. Your pending message is retained.")
            }
        }
    }

    fun discardPending(message: Message) {
        viewModelScope.launch {
            try {
                message.requestId?.let { repository.discardPending(it) }
                refresh()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notify("Unable to remove the pending message.")
            }
        }
    }

    fun setChannelPinned(channel: Channel, pinned: Boolean) {
        if (channel.direct || channel.pinned == pinned) return
        moderate {
            val updated = repository.setChannelPinned(channel, pinned)
            mutableState.update { state ->
                state.copy(
                    channels = state.channels.map { if (it.id == updated.id) updated else it }
                )
            }
        }
    }

    fun deleteChannel(channel: Channel) {
        if (channel.direct) return
        moderate {
            repository.deleteChannel(channel)
            history.remove(channel.id)?.forEach { threadHistory.remove(it.id) }
            if (state.value.conversation.channelId == channel.id) {
                draftJob?.cancel()
                navigate(Screen.CHANNELS, Conversation(""), saveCurrentDraft = false)
            }
            mutableState.update { state ->
                val lastOpened = state.lastOpenedChannelId.takeUnless { it == channel.id }
                savedState["lastOpenedChannel"] = lastOpened
                state.copy(
                    channels = state.channels.filterNot { it.id == channel.id },
                    lastOpenedChannelId = lastOpened,
                )
            }
        }
    }

    fun deleteMessage(message: Message) {
        if (message.delivery != "sent") return
        moderate {
            repository.deleteMessage(message)
            history[message.channelId]?.let {
                history[message.channelId] = it.withoutDeleted(message)
            }
            threadHistory.remove(message.id)
            message.parentId?.let { parent ->
                threadHistory[parent]?.let { threadHistory[parent] = it.withoutDeleted(message) }
            }
            val active = state.value.conversation
            if (active.channelId == message.channelId && active.parentId == message.id) {
                draftJob?.cancel()
                navigate(Screen.CHAT, active.copy(parentId = null), saveCurrentDraft = false)
            } else if (active.channelId == message.channelId) {
                mutableState.update {
                    it.copy(
                        messages = it.messages.withoutDeleted(message),
                        replies = it.replies.withoutDeleted(message),
                    )
                }
            }
        }
    }

    private fun moderate(action: suspend () -> Unit) {
        val current = state.value
        if (current.moderating || current.sending) return
        if (current.connection != Connection.ONLINE) {
            notify("Reconnect before changing messages or channels.")
            return
        }
        draftJob?.cancel()
        ++generation
        loadJob?.cancel()
        mutableState.update { it.copy(moderating = true, loading = false, notice = null) }
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message =
                    when ((error as? HttpException)?.code()) {
                        403 -> "Only workspace administrators can make this change."
                        404 -> "This message or channel is no longer available."
                        else -> "Could not confirm the change. Reload before trying again."
                    }
                notify(message)
            } finally {
                mutableState.update { it.copy(moderating = false) }
                if (isActive) {
                    persistDraft()
                    refresh(background = true)
                }
            }
        }
    }

    fun showChannels() = navigate(Screen.CHANNELS, state.value.conversation)

    fun openChannel(channel: Channel) = navigate(Screen.CHAT, Conversation(channel.id), channel)

    fun resumeLastChat(): Boolean {
        val current = state.value
        if (current.sending || current.moderating) return false
        val channel = current.lastOpenedChannel ?: return false
        val conversation = Conversation(channel.id)
        if (current.screen != Screen.CHAT || current.conversation != conversation) {
            navigate(
                Screen.CHAT,
                conversation,
                refreshAfterNavigation = current.conversation != conversation,
            )
        }
        return true
    }

    fun openResult(message: Message) {
        if (state.value.sending) return
        navigate(
            if (message.parentId == null) Screen.CHAT else Screen.THREAD,
            Conversation(message.channelId, message.parentId),
        )
        mutableState.update { it.copy(focusMessageId = message.id) }
    }

    fun openThread(message: Message) {
        if (
            message.parentId == null &&
                message.kind != MessageKind.BUILD &&
                message.delivery == "sent"
        ) {
            navigate(Screen.THREAD, Conversation(message.channelId, message.id))
        }
    }

    fun showThreads() {
        val current = state.value
        val parent = current.messages.firstOrNull { it.replies > 0 }
        if (parent != null) openThread(parent)
        else notify("No threads in this channel yet. Long press a message to start one.")
    }

    fun back() {
        when (state.value.screen) {
            Screen.THREAD -> navigate(Screen.CHAT, state.value.conversation.copy(parentId = null))
            Screen.CHAT -> showChannels()
            Screen.CHANNELS -> Unit
        }
    }

    private fun navigate(
        screen: Screen,
        conversation: Conversation,
        channel: Channel? = null,
        saveCurrentDraft: Boolean = true,
        refreshAfterNavigation: Boolean = true,
    ) {
        if (state.value.sending) return
        if (saveCurrentDraft) saveDraftNow()
        val hasCachedHistory =
            conversation.channelId in history &&
                (conversation.parentId == null || conversation.parentId in threadHistory)
        savedState["screen"] = screen.name
        savedState["channel"] = conversation.channelId
        savedState["parent"] = conversation.parentId
        mutableState.update {
            val lastOpened =
                conversation.channelId.takeIf { screen != Screen.CHANNELS && it.isNotBlank() }
                    ?: it.lastOpenedChannelId
            savedState["lastOpenedChannel"] = lastOpened
            it.copy(
                screen = screen,
                conversation = conversation,
                channels =
                    if (channel != null && it.channels.none { item -> item.id == channel.id })
                        it.channels + channel
                    else it.channels,
                draft = readDraft(conversation),
                messages = history[conversation.channelId].orEmpty(),
                replies = conversation.parentId?.let(threadHistory::get).orEmpty(),
                loading = it.loading && !(refreshAfterNavigation && hasCachedHistory),
                sentMessageId = null,
                focusMessageId = null,
                notice = null,
                attachment = null,
                lastOpenedChannelId = lastOpened,
            )
        }
        if (refreshAfterNavigation) refresh(background = hasCachedHistory)
    }

    fun updateDraft(text: String) {
        if (state.value.sending) return
        val current = state.value
        if (text.length > current.draft.limit) {
            notify("Message exceeds the ${current.draft.limit} character limit.")
            return
        }
        savedState["draft:${current.conversation.key}"] = text
        savedState.remove<String>("request:${current.conversation.key}")
        mutableState.update { it.copy(draft = it.draft.copy(text = text)) }
        persistDraft()
    }

    fun toggleCode() {
        val current = state.value
        if (current.sending) return
        if (current.draft.isCode && current.draft.text.length > 4_000) {
            notify("Shorten the code to 4000 characters before switching to a text message.")
            return
        }
        savedState["code:${current.conversation.key}"] = !current.draft.isCode
        savedState.remove<String>("request:${current.conversation.key}")
        mutableState.update {
            it.copy(draft = it.draft.copy(isCode = !it.draft.isCode), attachment = null)
        }
        persistDraft()
    }

    private fun readDraft(conversation: Conversation) =
        MessageDraft(
            text = savedState["draft:${conversation.key}"] ?: "",
            isCode = savedState["code:${conversation.key}"] ?: false,
        )

    fun refresh(background: Boolean = false) {
        if (state.value.sending || state.value.moderating) return
        val requestGeneration = ++generation
        loadJob?.cancel()
        val conversation = state.value.conversation
        val arrivals = mutableListOf<ChannelUpdate.Posted>()
        arrivalsDuringLoad = arrivals
        if (!background) mutableState.update { it.copy(loading = true) }
        loadJob =
            viewModelScope.launch {
                try {
                    val loaded = repository.load(conversation)
                    if (requestGeneration != generation) return@launch
                    val actual = loaded.conversation ?: conversation
                    // An earlier REST snapshot must not erase a message already delivered by SSE.
                    val snapshot =
                        arrivals.fold(loaded) { value, event -> event.merge(value, actual) }
                    val changedConversation = actual != conversation
                    val restoreDraft = restoredDrafts.add(actual.key)
                    if (
                        restoreDraft &&
                            (changedConversation || state.value.draft.text.isEmpty()) &&
                            snapshot.restoredDraft != null
                    ) {
                        savedState["draft:${actual.key}"] = snapshot.restoredDraft.text
                        savedState["code:${actual.key}"] = snapshot.restoredDraft.isCode
                    }
                    hasRemoteData = true
                    history[actual.channelId] = snapshot.messages
                    actual.parentId?.let { threadHistory[it] = snapshot.replies }
                    savedState["channel"] = actual.channelId
                    savedState["parent"] = actual.parentId
                    mutableState.update {
                        val screen =
                            when {
                                actual.channelId.isBlank() -> Screen.CHANNELS
                                conversation.channelId.isNotBlank() &&
                                    conversation.channelId != actual.channelId -> Screen.CHANNELS
                                it.screen == Screen.THREAD && actual.parentId == null -> Screen.CHAT
                                else -> it.screen
                            }
                        savedState["screen"] = screen.name
                        val lastOpened =
                            if (screen != Screen.CHANNELS) actual.channelId
                            else
                                it.lastOpenedChannelId?.takeIf { id ->
                                    snapshot.channels.any { channel -> channel.id == id }
                                }
                        savedState["lastOpenedChannel"] = lastOpened
                        it.copy(
                            screen = screen,
                            channels = snapshot.channels,
                            messages = snapshot.messages,
                            replies = snapshot.replies,
                            conversation = actual,
                            draft =
                                if (
                                    restoreDraft &&
                                        (changedConversation || it.draft.text.isEmpty()) &&
                                        snapshot.restoredDraft != null
                                )
                                    snapshot.restoredDraft
                                else if (changedConversation) readDraft(actual) else it.draft,
                            attachment = it.attachment.takeUnless { changedConversation },
                            focusMessageId = it.focusMessageId.takeUnless { changedConversation },
                            sentMessageId = it.sentMessageId.takeUnless { changedConversation },
                            connection =
                                if (snapshot.offline) Connection.OFFLINE else Connection.ONLINE,
                            loading = false,
                            lastOpenedChannelId = lastOpened,
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (requestGeneration != generation) return@launch
                    val demo = !hasRemoteData && !authenticated
                    mutableState.update {
                        val lastOpened =
                            if (demo && it.screen != Screen.CHANNELS) conversation.channelId
                            else it.lastOpenedChannelId
                        savedState["lastOpenedChannel"] = lastOpened
                        it.copy(
                            channels = if (demo) DemoData.channels else it.channels,
                            messages =
                                if (demo)
                                    DemoData.messages.filter { message ->
                                        message.channelId == conversation.channelId
                                    }
                                else history[conversation.channelId].orEmpty(),
                            replies =
                                if (demo)
                                    DemoData.replies.filter { message ->
                                        message.parentId == conversation.parentId
                                    }
                                else conversation.parentId?.let(threadHistory::get).orEmpty(),
                            connection = if (demo) Connection.DEMO else Connection.OFFLINE,
                            loading = false,
                            lastOpenedChannelId = lastOpened,
                            notice =
                                if (background && it.notice != null) it.notice
                                else if (error is HttpException)
                                    "Unable to load this conversation (HTTP ${error.code()})."
                                else null,
                        )
                    }
                } finally {
                    if (arrivalsDuringLoad === arrivals) arrivalsDuringLoad = null
                }
            }
    }

    fun send() {
        val current = state.value
        if (!current.canSend) {
            return
        }
        val conversation = current.conversation
        val draft = current.draft
        draftJob?.cancel()
        ++generation
        loadJob?.cancel()
        val requestKey = "request:${conversation.key}"
        // Keep the same key after an ambiguous failure (the server may already have saved the
        // POST).
        val requestId =
            savedState.get<String>(requestKey)
                ?: UUID.randomUUID().toString().also { savedState[requestKey] = it }
        mutableState.update { it.copy(sending = true, notice = null) }
        viewModelScope.launch {
            try {
                val message =
                    current.attachment?.let {
                        repository.sendFile(conversation, draft, it, requestId)
                    } ?: repository.send(conversation, draft, requestId)
                val messages: List<Message>
                val replies: List<Message>
                if (conversation.parentId == null) {
                    messages = history[conversation.channelId].orEmpty().mergeDelivery(message)
                    replies = emptyList()
                } else {
                    replies = threadHistory[conversation.parentId].orEmpty().mergeDelivery(message)
                    threadHistory[conversation.parentId] = replies
                    messages =
                        history[conversation.channelId].orEmpty().map {
                            if (it.id == conversation.parentId) it.copy(replies = replies.size)
                            else it
                        }
                }
                history[conversation.channelId] = messages
                savedState.remove<String>("draft:${conversation.key}")
                savedState.remove<Boolean>("code:${conversation.key}")
                savedState.remove<String>(requestKey)
                mutableState.update {
                    it.copy(
                        messages = messages,
                        replies = replies,
                        draft = MessageDraft(),
                        sending = false,
                        sentMessageId = message.id,
                        attachment = null,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(
                        sending = false,
                        notice =
                            when (error) {
                                is HttpException ->
                                    "Message wasn't sent (HTTP ${error.code()}). Your draft is preserved."
                                is IOException ->
                                    "Delivery is unconfirmed. Retry to confirm it without creating a duplicate."
                                else -> "Unable to send. Your draft is preserved."
                            },
                    )
                }
            }
        }
    }

    fun notify(message: String) {
        mutableState.update { it.copy(notice = message) }
    }

    fun dismissNotice() {
        mutableState.update { it.copy(notice = null) }
    }
}
