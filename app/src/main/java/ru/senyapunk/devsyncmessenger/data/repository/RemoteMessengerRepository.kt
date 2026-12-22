// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.repository

import java.io.IOException
import kotlinx.coroutines.flow.emptyFlow
import retrofit2.HttpException
import ru.senyapunk.devsyncmessenger.data.remote.ChannelEvents
import ru.senyapunk.devsyncmessenger.data.remote.ChannelPinBody
import ru.senyapunk.devsyncmessenger.data.remote.MyApi
import ru.senyapunk.devsyncmessenger.data.remote.NewMessage
import ru.senyapunk.devsyncmessenger.domain.MessengerRepository
import ru.senyapunk.devsyncmessenger.domain.model.*

class RemoteMessengerRepository(
    private val api: MyApi,
    private val files: ru.senyapunk.devsyncmessenger.data.remote.AttachmentApi? = null,
    private val events: ChannelEvents? = null,
) : MessengerRepository {
    override fun updates(channelId: String) = events?.stream(channelId) ?: emptyFlow()

    override suspend fun load(conversation: Conversation): MessengerSnapshot =
        try {
            loadSnapshot(conversation)
        } catch (error: HttpException) {
            if (error.code() != 404) throw error
            // The channel or thread may have disappeared after reading its parent list.
            loadSnapshot(conversation)
        }

    private suspend fun loadSnapshot(conversation: Conversation): MessengerSnapshot {
        val channels = api.channels().map { it.toDomain() }
        if (channels.map { it.id }.distinct().size != channels.size)
            throw IOException("Duplicate channels")
        val channel = channels.find { it.id == conversation.channelId } ?: channels.firstOrNull()
        if (channel == null)
            return MessengerSnapshot(channels, emptyList(), emptyList(), Conversation(""))
        val parentId = conversation.parentId.takeIf { channel.id == conversation.channelId }
        val messages = api.messages(channel.id).map { it.toDomain() }
        val selected =
            Conversation(channel.id, parentId?.takeIf { id -> messages.any { it.id == id } })
        val replies =
            selected.parentId?.let { id -> api.replies(id).map { it.toDomain() } }.orEmpty()
        if (
            messages.any { it.channelId != selected.channelId || it.parentId != null } ||
                replies.any {
                    it.channelId != selected.channelId || it.parentId != selected.parentId
                } ||
                messages.map { it.id }.distinct().size != messages.size ||
                replies.map { it.id }.distinct().size != replies.size
        ) {
            throw IOException("Inconsistent API conversation")
        }
        return MessengerSnapshot(channels, messages, replies, conversation = selected)
    }

    override suspend fun setChannelPinned(channel: Channel, pinned: Boolean): Channel {
        val response = api.setChannelPinned(channel.id, ChannelPinBody(pinned))
        val updated = response.toDomain()
        if (updated.id != channel.id || updated.direct || response.pinned != pinned)
            throw IOException("Invalid channel update")
        return updated
    }

    override suspend fun deleteChannel(channel: Channel) {
        if (api.deleteChannel(channel.id).status != "deleted")
            throw IOException("Invalid channel deletion acknowledgement")
    }

    override suspend fun deleteMessage(message: Message) {
        if (api.deleteMessage(message.id).status != "deleted")
            throw IOException("Invalid message deletion acknowledgement")
    }

    override suspend fun send(
        conversation: Conversation,
        draft: MessageDraft,
        requestId: String,
    ): Message {
        require(draft.isValid) { "Invalid message draft" }
        val body =
            if (draft.isCode) NewMessage("Code snippet", "code", draft.text)
            else NewMessage(draft.text.trim())
        val response =
            if (conversation.parentId == null) api.send(conversation.channelId, requestId, body)
            else api.reply(conversation.parentId, requestId, body)
        val message = response.toDomain()
        if (
            message.channelId != conversation.channelId || message.parentId != conversation.parentId
        ) {
            throw IOException("API returned a message from another conversation")
        }
        return message
    }

    override suspend fun sendFile(
        conversation: Conversation,
        draft: MessageDraft,
        file: PendingAttachment,
        requestId: String,
    ): Message {
        val api = files ?: throw IOException("File API is unavailable")
        require(!draft.isCode && draft.text.length <= 4000 && file.data.size in 1..1048576)
        val body =
            ru.senyapunk.devsyncmessenger.data.remote.UploadBody(
                file.name,
                java.util.Base64.getEncoder().encodeToString(file.data),
                draft.text,
            )
        val response =
            if (conversation.parentId == null) api.upload(conversation.channelId, requestId, body)
            else api.reply(conversation.parentId, requestId, body)
        return response.toDomain().also {
            if (
                it.channelId != conversation.channelId ||
                    it.parentId != conversation.parentId ||
                    it.kind != MessageKind.FILE
            )
                throw IOException("Invalid attachment acknowledgement")
        }
    }

    override suspend fun download(
        message: Message
    ): ru.senyapunk.devsyncmessenger.domain.DownloadDocument {
        val api = files ?: throw IOException("File API is unavailable")
        val id = message.attachmentId ?: throw IOException("No attachment")
        val body = api.download(id)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            body.use {
                val size =
                    message.fileSize?.takeIf { size -> size in 1..1048576 }?.toInt()
                        ?: throw IOException("Invalid attachment size")
                val length = it.contentLength()
                if (length >= 0 && length != size.toLong())
                    throw IOException("File length mismatch")
                val source = it.source()
                val bytes = source.readByteArray(size.toLong())
                if (!source.exhausted()) throw IOException("File length mismatch")
                ru.senyapunk.devsyncmessenger.domain.DownloadDocument(
                    message.fileName ?: "attachment",
                    bytes,
                )
            }
        }
    }
}
