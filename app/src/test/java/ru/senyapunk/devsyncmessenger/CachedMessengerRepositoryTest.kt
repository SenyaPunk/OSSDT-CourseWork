// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import ru.senyapunk.devsyncmessenger.data.DemoData
import ru.senyapunk.devsyncmessenger.data.repository.*
import ru.senyapunk.devsyncmessenger.domain.*
import ru.senyapunk.devsyncmessenger.domain.model.*

class CachedMessengerRepositoryTest {
    private val user =
        AccountUser("user", "Real User", "a@example.test", "real_user", "Online", false)
    private val conversation = Conversation("backend-core")

    @Test
    fun historyAndDraftSurviveReconstructionWithoutNetworkOrDemo() = runBlocking {
        val storage = MemoryStorage()
        val remote = Remote()
        val first = CachedMessengerRepository(remote, storage, user)
        first.load(conversation)
        first.saveDraft(conversation, MessageDraft("Retained local draft"))
        remote.offline = true
        val restored = CachedMessengerRepository(remote, storage, user).load(Conversation(""))
        assertEquals(conversation, restored.conversation)
        assertTrue(restored.offline)
        assertEquals(DemoData.messages, restored.messages)
        assertEquals("Retained local draft", restored.restoredDraft?.text)
    }

    @Test
    fun queuedPostPersistsAndRetriesTheSameKeyAfterLostResponseWithoutDuplicate() = runBlocking {
        val storage = MemoryStorage()
        val remote = Remote()
        val repository = CachedMessengerRepository(remote, storage, user)
        repository.load(conversation)
        remote.loseResponse = true
        val queued = repository.send(conversation, MessageDraft("Exactly once"), "stable-key")
        assertEquals("queued", queued.delivery)
        assertEquals(1, remote.delivered.size)
        assertEquals("stable-key", storage.value.outbox.single().id)
        remote.loseResponse = false
        val restored = CachedMessengerRepository(remote, storage, user).load(conversation)
        assertTrue(storage.value.outbox.isEmpty())
        assertEquals(1, restored.messages.count { it.text == "Exactly once" })
        assertEquals(listOf("stable-key", "stable-key"), remote.keys)
        assertEquals(1, remote.delivered.size)
    }

    @Test
    fun offlineQueueAndFileRetainExactContentUntilReconnection() = runBlocking {
        val storage = MemoryStorage()
        val remote = Remote()
        val repository = CachedMessengerRepository(remote, storage, user)
        repository.load(conversation)
        remote.offline = true
        val source = "  val x = 42\n\t// exact\n"
        repository.send(conversation, MessageDraft(source, true), "code-key")
        repository.sendFile(
            conversation,
            MessageDraft("caption"),
            PendingAttachment("x.bin", byteArrayOf(0, 1, 2)),
            "file-key",
        )
        val offline = repository.load(conversation)
        assertTrue(offline.offline)
        assertEquals(2, offline.messages.count { it.delivery == "queued" })
        assertEquals(source, storage.value.outbox.first().draft.text)
        remote.offline = false
        val online = repository.load(conversation)
        assertFalse(online.offline)
        assertTrue(storage.value.outbox.isEmpty())
        assertArrayEquals(byteArrayOf(0, 1, 2), remote.fileBytes)
        assertEquals(source, online.messages.single { it.requestId == "code-key" }.code)
    }

    @Test
    fun revokedSessionCannotBeTurnedIntoOfflineSuccessAndPermanentErrorsCanBeDiscarded() =
        runBlocking {
            val storage = MemoryStorage()
            val remote = Remote()
            val repository = CachedMessengerRepository(remote, storage, user)
            repository.load(conversation)
            remote.offline = true
            repository.send(conversation, MessageDraft("Pending"), "request")
            remote.offline = false
            remote.status = 401
            try {
                repository.load(conversation)
                fail("401 must escape")
            } catch (error: HttpException) {
                assertEquals(401, error.code())
            }
            remote.status = 403
            // Use a readable channel while delivery is forbidden.
            remote.loadAllowed = true
            val failed = repository.load(conversation).messages.single { it.delivery == "failed" }
            assertEquals("request", failed.requestId)
            repository.discardPending("request")
            assertTrue(storage.value.outbox.isEmpty())
        }

    @Test
    fun diskFailureBeforeSendDoesNotIssueANetworkPost() = runBlocking {
        val remote = Remote()
        val storage =
            object : MessengerStorage {
                override suspend fun read() = MessengerDiskState()

                override suspend fun write(state: MessengerDiskState) {
                    throw IOException("Disk full")
                }
            }
        try {
            CachedMessengerRepository(remote, storage, user)
                .send(conversation, MessageDraft("Never sent"), "key")
            fail()
        } catch (_: IOException) {}
        assertTrue(remote.keys.isEmpty())
    }

    private class MemoryStorage : MessengerStorage {
        var value = MessengerDiskState()

        override suspend fun read() = value

        override suspend fun write(state: MessengerDiskState) {
            value = state
        }
    }

    private class Remote : MessengerRepository {
        var offline = false
        var loseResponse = false
        var status: Int? = null
        var loadAllowed = false
        var fileBytes: ByteArray? = null
        val keys = mutableListOf<String>()
        val delivered = mutableMapOf<String, Message>()

        private fun check(read: Boolean = false) {
            if (offline) throw IOException("Offline")
            status?.let {
                if (!(read && loadAllowed))
                    throw HttpException(Response.error<Any>(it, "{}".toResponseBody()))
            }
        }

        override suspend fun load(conversation: Conversation): MessengerSnapshot {
            check(true)
            return MessengerSnapshot(
                DemoData.channels,
                DemoData.messages + delivered.values,
                emptyList(),
                Conversation("backend-core"),
            )
        }

        override suspend fun send(
            conversation: Conversation,
            draft: MessageDraft,
            requestId: String,
        ): Message {
            keys.add(requestId)
            check()
            val value =
                delivered.getOrPut(requestId) {
                    DemoData.messages
                        .first()
                        .copy(
                            id = requestId,
                            text = draft.text,
                            kind = if (draft.isCode) MessageKind.CODE else MessageKind.TEXT,
                            code = draft.text.takeIf { draft.isCode },
                            requestId = requestId,
                        )
                }
            if (loseResponse) throw IOException("Response lost")
            return value
        }

        override suspend fun sendFile(
            conversation: Conversation,
            draft: MessageDraft,
            file: PendingAttachment,
            requestId: String,
        ): Message {
            check()
            fileBytes = file.data
            return send(conversation, draft, requestId)
                .copy(kind = MessageKind.FILE, fileName = file.name)
        }
    }
}
