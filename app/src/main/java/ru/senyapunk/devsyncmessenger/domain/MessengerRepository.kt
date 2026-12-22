// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import ru.senyapunk.devsyncmessenger.domain.model.Channel
import ru.senyapunk.devsyncmessenger.domain.model.ChannelUpdate
import ru.senyapunk.devsyncmessenger.domain.model.Conversation
import ru.senyapunk.devsyncmessenger.domain.model.Message
import ru.senyapunk.devsyncmessenger.domain.model.MessageDraft
import ru.senyapunk.devsyncmessenger.domain.model.MessengerSnapshot

interface MessengerRepository {
    val offlineQueueSupported: Boolean
        get() = false

    suspend fun load(conversation: Conversation): MessengerSnapshot

    fun updates(channelId: String): Flow<ChannelUpdate> = emptyFlow()

    suspend fun setChannelPinned(channel: Channel, pinned: Boolean): Channel =
        throw UnsupportedOperationException()

    suspend fun deleteChannel(channel: Channel): Unit = throw UnsupportedOperationException()

    suspend fun deleteMessage(message: Message): Unit = throw UnsupportedOperationException()

    suspend fun send(conversation: Conversation, draft: MessageDraft, requestId: String): Message

    suspend fun sendFile(
        conversation: Conversation,
        draft: MessageDraft,
        file: ru.senyapunk.devsyncmessenger.domain.model.PendingAttachment,
        requestId: String,
    ): Message = throw UnsupportedOperationException()

    suspend fun download(message: Message): DownloadDocument = throw UnsupportedOperationException()

    suspend fun saveDraft(conversation: Conversation, draft: MessageDraft) {}

    suspend fun retryPending(id: String) {}

    suspend fun discardPending(id: String) {}
}
