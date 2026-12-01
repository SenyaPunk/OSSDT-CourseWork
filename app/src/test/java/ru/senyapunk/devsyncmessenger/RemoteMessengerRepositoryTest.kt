// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.remote.*
import ru.senyapunk.devsyncmessenger.data.repository.RemoteMessengerRepository
import ru.senyapunk.devsyncmessenger.domain.model.Conversation
import ru.senyapunk.devsyncmessenger.domain.model.MessageDraft
import ru.senyapunk.devsyncmessenger.domain.normalizeInviteCode

class RemoteMessengerRepositoryTest {
    private val message =
        MessageDto(
            "m1",
            "backend-core",
            null,
            "Author",
            "A",
            "10:00",
            "Hello",
            "text",
            null,
            null,
            0,
        )

    @Test
    fun `foreign channel and duplicate ids are rejected atomically`() {
        val api = StubApi().apply { roots = listOf(message.copy(channelId = "other")) }
        val repository = RemoteMessengerRepository(api)
        assertThrows(IOException::class.java) {
            runBlocking { repository.load(Conversation("backend-core")) }
        }
        api.roots = listOf(message, message)
        assertThrows(IOException::class.java) {
            runBlocking { repository.load(Conversation("backend-core")) }
        }
    }

    @Test
    fun `foreign send acknowledgement does not count as delivered`() {
        val api = StubApi().apply { acknowledgement = message.copy(channelId = "other") }
        assertThrows(IOException::class.java) {
            runBlocking {
                RemoteMessengerRepository(api)
                    .send(Conversation("backend-core"), MessageDraft("Hello"), "key")
            }
        }
    }

    @Test
    fun `code payload and request key pass unchanged through repository`() = runBlocking {
        val source = "  val a = 1\n\t// keep whitespace\n"
        val api = StubApi().apply { acknowledgement = message.copy(kind = "code", code = source) }
        RemoteMessengerRepository(api)
            .send(Conversation("backend-core"), MessageDraft(source, true), "stable-key")
        assertEquals(source, api.body?.code)
        assertEquals("stable-key", api.requestKey)
    }

    @Test
    fun `removed thread and empty workspace return a reachable conversation`() = runBlocking {
        val api = StubApi()
        val repository = RemoteMessengerRepository(api)
        val channel = Conversation("backend-core")
        assertEquals(channel, repository.load(channel.copy(parentId = "removed")).conversation)

        api.channelDtos = emptyList()
        val empty = repository.load(channel)
        assertEquals(Conversation(""), empty.conversation)
        assertEquals(emptyList<ChannelDto>(), empty.channels)
    }

    @Test
    fun `short invite normalizes grouping and case while old invites retain case`() {
        assertEquals("ABCDEFGH", normalizeInviteCode(" abcd-EfGh "))
        assertEquals("ABCDEFGH", normalizeInviteCode("ABCD EFGH"))
        assertEquals("ABCDEFGH", normalizeInviteCode("abcdefgh"))
        val oldCode = "aBcD_" + "z".repeat(38)
        assertEquals(oldCode, normalizeInviteCode(" $oldCode "))
        assertEquals(null, normalizeInviteCode("ABCD-I0OH"))
        assertEquals(null, normalizeInviteCode("AB-CD-EFGH"))
    }

    private inner class StubApi : MyApi {
        var roots = listOf(message)
        var acknowledgement = message
        var body: NewMessage? = null
        var requestKey: String? = null
        var channelDtos = listOf(ChannelDto("backend-core", "backend-core", "", 12, 0, true))

        override suspend fun getStatus() = StatusResponse("ok")

        override suspend fun channels() = channelDtos

        override suspend fun setChannelPinned(id: String, body: ChannelPinBody) =
            channels().single().copy(id = id, pinned = body.pinned)

        override suspend fun deleteChannel(id: String) = StatusResponse("deleted")

        override suspend fun deleteMessage(id: String) = StatusResponse("deleted")

        override suspend fun messages(id: String) = roots

        override suspend fun replies(id: String) = emptyList<MessageDto>()

        override suspend fun send(id: String, requestId: String, body: NewMessage): MessageDto {
            this.body = body
            requestKey = requestId
            return acknowledgement
        }

        override suspend fun reply(id: String, requestId: String, body: NewMessage) =
            send(id, requestId, body)
    }
}
