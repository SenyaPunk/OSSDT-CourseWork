// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.repository

import com.google.gson.Gson
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel as UpdateQueue
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import ru.senyapunk.devsyncmessenger.data.SecureLocalStore
import ru.senyapunk.devsyncmessenger.domain.*
import ru.senyapunk.devsyncmessenger.domain.model.*

data class QueuedPost(
    val id: String,
    val conversation: Conversation,
    val draft: MessageDraft,
    val fileName: String? = null,
    val fileData: String? = null,
    val failed: Boolean = false,
)

data class MessengerDiskState(
    val version: Int = 1,
    val snapshots: Map<String, MessengerSnapshot> = emptyMap(),
    val drafts: Map<String, MessageDraft> = emptyMap(),
    val outbox: List<QueuedPost> = emptyList(),
    val lastConversation: Conversation? = null,
)

interface MessengerStorage {
    suspend fun read(): MessengerDiskState

    suspend fun write(state: MessengerDiskState)
}

class EncryptedMessengerStorage(private val storage: SecureLocalStore, private val scope: String) :
    MessengerStorage {
    private val gson = Gson()

    override suspend fun read(): MessengerDiskState =
        withContext(Dispatchers.IO) {
            try {
                storage
                    .read(scope)
                    ?.let {
                        gson.fromJson(it.toString(Charsets.UTF_8), MessengerDiskState::class.java)
                    }
                    ?.takeIf { it.version == 1 && it.snapshots.size <= 30 && it.outbox.size <= 30 }
                    ?: MessengerDiskState()
            } catch (_: com.google.gson.JsonParseException) {
                MessengerDiskState()
            }
        }

    override suspend fun write(state: MessengerDiskState) =
        withContext(Dispatchers.IO) { storage.write(scope, gson.toJson(state).toByteArray()) }
}

/** Persist intent before POST; an ambiguous response always retries the same server key. */
class CachedMessengerRepository(
    private val remote: MessengerRepository,
    private val storage: MessengerStorage,
    private val author: AccountUser,
) : MessengerRepository {
    override val offlineQueueSupported = true
    private val mutex = Mutex()

    override fun updates(channelId: String) = channelFlow {
        // A slow encrypted write or in-flight POST must not stall subsequent live messages.
        // Keep writes ordered and bounded, and batch events waiting for the same lock.
        val pending = UpdateQueue<ChannelUpdate.Posted>(capacity = 64)
        launch {
            for (first in pending) {
                mutex.withLock {
                    val disk = storage.read()
                    val batch = mutableListOf(first)
                    while (batch.size < 64) batch.add(pending.tryReceive().getOrNull() ?: break)
                    val snapshots =
                        disk.snapshots.mapValues { (_, snapshot) ->
                            val conversation = snapshot.conversation ?: return@mapValues snapshot
                            batch.fold(snapshot) { value, event ->
                                event.merge(value, conversation)
                            }
                        }
                    if (snapshots != disk.snapshots) storage.write(disk.copy(snapshots = snapshots))
                }
            }
        }
        try {
            remote.updates(channelId).collect { update ->
                if (update is ChannelUpdate.Posted && update.message.channelId != channelId)
                    throw IOException("Unexpected channel")
                send(update)
                if (update is ChannelUpdate.Posted) pending.send(update)
            }
        } finally {
            pending.close()
        }
    }

    override suspend fun load(conversation: Conversation): MessengerSnapshot =
        mutex.withLock {
            var disk = storage.read()
            var connected = true
            for (post in disk.outbox.filterNot { it.failed }) {
                try {
                    deliver(post)
                    disk = disk.copy(outbox = disk.outbox.filterNot { it.id == post.id })
                    storage.write(disk)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: IOException) {
                    connected = false
                    break
                } catch (error: HttpException) {
                    if (error.code() == 401) throw error
                    if (error.code() >= 500) {
                        connected = false
                        break
                    }
                    disk =
                        disk.copy(
                            outbox =
                                disk.outbox.map {
                                    if (it.id == post.id) it.copy(failed = true) else it
                                }
                        )
                    storage.write(disk)
                }
            }
            val snapshot =
                try {
                    remote.load(conversation).also { remoteSnapshot ->
                        val actual = remoteSnapshot.conversation ?: conversation
                        val cached = remoteSnapshot.copy(restoredDraft = null, offline = false)
                        val snapshots =
                            (disk.snapshots + (actual.key to cached))
                                .entries
                                .toList()
                                .takeLast(30)
                                .associate { it.toPair() }
                        disk = disk.copy(snapshots = snapshots, lastConversation = actual)
                        storage.write(disk)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: IOException) {
                    connected = false
                    cached(disk, conversation) ?: throw error
                } catch (error: HttpException) {
                    if (error.code() < 500) throw error
                    connected = false
                    cached(disk, conversation) ?: throw error
                }
            val actual = snapshot.conversation ?: conversation
            val known =
                (snapshot.messages + snapshot.replies)
                    .filter { it.authorId == null || it.authorId == author.id }
                    .mapNotNull { it.requestId }
                    .toSet()
            val pending =
                disk.outbox.filter {
                    it.conversation.channelId == actual.channelId && it.id !in known
                }
            val roots =
                snapshot.messages +
                    pending.filter { it.conversation.parentId == null }.map(::pendingMessage)
            val replies =
                snapshot.replies +
                    pending
                        .filter {
                            it.conversation.parentId == actual.parentId && actual.parentId != null
                        }
                        .map(::pendingMessage)
            snapshot.copy(
                messages = roots,
                replies = replies,
                conversation = actual,
                offline = !connected,
                restoredDraft = disk.drafts[actual.key],
            )
        }

    private fun cached(disk: MessengerDiskState, conversation: Conversation): MessengerSnapshot? {
        val selected =
            if (conversation.channelId.isBlank())
                disk.lastConversation?.copy(parentId = null) ?: return null
            else conversation
        val cached =
            disk.snapshots[selected.key]
                ?: disk.snapshots.values
                    .firstOrNull {
                        it.conversation?.channelId == selected.channelId &&
                            selected.parentId == null
                    }
                    ?.copy(replies = emptyList())
                ?: return null
        return cached.copy(conversation = selected, offline = true)
    }

    private suspend fun deliver(post: QueuedPost): Message =
        if (post.fileName != null && post.fileData != null)
            remote.sendFile(
                post.conversation,
                post.draft,
                PendingAttachment(post.fileName, Base64.getDecoder().decode(post.fileData)),
                post.id,
            )
        else remote.send(post.conversation, post.draft, post.id)

    override suspend fun send(
        conversation: Conversation,
        draft: MessageDraft,
        requestId: String,
    ): Message = enqueue(QueuedPost(requestId, conversation, draft))

    override suspend fun sendFile(
        conversation: Conversation,
        draft: MessageDraft,
        file: PendingAttachment,
        requestId: String,
    ): Message =
        enqueue(
            QueuedPost(
                requestId,
                conversation,
                draft,
                file.name,
                Base64.getEncoder().encodeToString(file.data),
            )
        )

    private suspend fun enqueue(post: QueuedPost): Message =
        mutex.withLock {
            var disk = storage.read()
            val existing = disk.outbox.find { it.id == post.id }
            require(existing == null || existing.copy(failed = false) == post)
            if (existing == null) {
                if (
                    disk.outbox.size >= 30 ||
                        disk.outbox.sumOf { it.fileData?.length ?: 0 } +
                            (post.fileData?.length ?: 0) > 12 * 1024 * 1024
                ) {
                    throw IOException("Offline queue is full")
                }
                disk =
                    disk.copy(
                        outbox = disk.outbox + post,
                        drafts = disk.drafts - post.conversation.key,
                    )
                storage.write(disk)
            }
            try {
                val result = deliver(post)
                disk = disk.copy(outbox = disk.outbox.filterNot { it.id == post.id })
                storage.write(disk)
                result
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                pendingMessage(post)
            } catch (error: HttpException) {
                if (error.code() >= 500) pendingMessage(post)
                else {
                    storage.write(
                        disk.copy(
                            outbox = disk.outbox.filterNot { it.id == post.id },
                            drafts = disk.drafts + (post.conversation.key to post.draft),
                        )
                    )
                    throw error
                }
            }
        }

    private fun pendingMessage(post: QueuedPost): Message =
        Message(
            id = "pending_" + post.id,
            channelId = post.conversation.channelId,
            parentId = post.conversation.parentId,
            author = author.name,
            initials = author.name.split(" ").take(2).joinToString("") { it.take(1).uppercase() },
            time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
            text = post.draft.text,
            kind =
                if (post.fileName != null) MessageKind.FILE
                else if (post.draft.isCode) MessageKind.CODE else MessageKind.TEXT,
            code = post.draft.text.takeIf { post.draft.isCode },
            fileName = post.fileName,
            fileSize = post.fileData?.let { Base64.getDecoder().decode(it).size.toLong() },
            delivery = if (post.failed) "failed" else "queued",
            requestId = post.id,
            authorId = author.id,
        )

    override suspend fun saveDraft(conversation: Conversation, draft: MessageDraft) =
        mutex.withLock {
            if (conversation.channelId.isNotBlank()) {
                val disk = storage.read()
                storage.write(
                    disk.copy(
                        drafts =
                            if (draft.text.isEmpty()) disk.drafts - conversation.key
                            else disk.drafts + (conversation.key to draft)
                    )
                )
            }
        }

    override suspend fun retryPending(id: String) =
        mutex.withLock {
            val disk = storage.read()
            storage.write(
                disk.copy(
                    outbox = disk.outbox.map { if (it.id == id) it.copy(failed = false) else it }
                )
            )
        }

    override suspend fun discardPending(id: String) =
        mutex.withLock {
            val disk = storage.read()
            storage.write(disk.copy(outbox = disk.outbox.filterNot { it.id == id }))
        }

    override suspend fun setChannelPinned(channel: Channel, pinned: Boolean): Channel =
        mutex.withLock {
            val updated = remote.setChannelPinned(channel, pinned)
            val disk = storage.read()
            storage.write(
                disk.copy(
                    snapshots =
                        disk.snapshots.mapValues { (_, snapshot) ->
                            snapshot.copy(
                                channels =
                                    snapshot.channels.map {
                                        if (it.id == updated.id) updated else it
                                    }
                            )
                        }
                )
            )
            updated
        }

    override suspend fun deleteChannel(channel: Channel) {
        mutex.withLock {
            remote.deleteChannel(channel)
            val disk = storage.read()
            val prefix = "${channel.id}/"
            storage.write(
                disk.copy(
                    snapshots =
                        disk.snapshots
                            .filterKeys { !it.startsWith(prefix) }
                            .mapValues { (_, snapshot) ->
                                snapshot.copy(
                                    channels = snapshot.channels.filterNot { it.id == channel.id }
                                )
                            },
                    drafts = disk.drafts.filterKeys { !it.startsWith(prefix) },
                    outbox = disk.outbox.filterNot { it.conversation.channelId == channel.id },
                    lastConversation =
                        disk.lastConversation?.takeUnless { it.channelId == channel.id },
                )
            )
        }
    }

    override suspend fun deleteMessage(message: Message) {
        mutex.withLock {
            remote.deleteMessage(message)
            val disk = storage.read()
            val removedThread = Conversation(message.channelId, message.id).key
            storage.write(
                disk.copy(
                    snapshots =
                        (disk.snapshots - removedThread).mapValues { (_, snapshot) ->
                            snapshot.copy(
                                messages = snapshot.messages.withoutDeleted(message),
                                replies = snapshot.replies.withoutDeleted(message),
                            )
                        },
                    drafts = disk.drafts - removedThread,
                    outbox = disk.outbox.filterNot { it.conversation.key == removedThread },
                    lastConversation = disk.lastConversation?.takeUnless { it.key == removedThread },
                )
            )
        }
    }

    override suspend fun download(message: Message) = remote.download(message)
}
