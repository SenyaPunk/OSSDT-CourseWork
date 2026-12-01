// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.*
import ru.senyapunk.devsyncmessenger.data.remote.*
import ru.senyapunk.devsyncmessenger.data.repository.*
import ru.senyapunk.devsyncmessenger.domain.DownloadDocument
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.ui.components.saveToDevice

/** Only scripts/verify-android.ps1's disposable API on 3001, never the user's history. */
class NetworkContractTest {
    private val base = "http://10.0.2.2:3001/"

    private fun store() =
        SessionStore(
            SecureLocalStore(
                InstrumentationRegistry.getInstrumentation().targetContext,
                "test-session-" + UUID.randomUUID(),
            )
        )

    @Test
    fun retrofitRoundTripAndIdempotentRetry() = runBlocking {
        val store = store()
        val accounts = RemoteAccountRepository(ApiFactory.account(base, store), store)
        accounts.register(
            "Native Owner",
            "native-" + UUID.randomUUID() + "@example.test",
            "Native-password-2026",
        )
        verifyFixtureAccount(accounts)
        val repository =
            RemoteMessengerRepository(ApiFactory.create(base, store), ApiFactory.files(base, store))
        val initial = repository.load(Conversation(""))
        val conversation = initial.conversation!!
        val key = UUID.randomUUID().toString()
        val source = "  fun main() {\n\tprintln(42)\n}\n"
        val sent = repository.send(conversation, MessageDraft(source, true), key)
        assertEquals(sent.id, repository.send(conversation, MessageDraft(source, true), key).id)
        assertEquals(
            source,
            repository.load(conversation).messages.single { it.id == sent.id }.code,
        )
        val thread = Conversation(conversation.channelId, sent.id)
        val reply =
            repository.send(
                thread,
                MessageDraft("Real authenticated reply"),
                UUID.randomUUID().toString(),
            )
        assertEquals(sent.id, reply.parentId)
        assertEquals(1, repository.load(thread).messages.single { it.id == sent.id }.replies)
        accounts.logout()
    }

    @Test
    fun workspaceSearchPrivateDirectFilesAndIntegrationRoundTrip() = runBlocking {
        val ownerStore = store()
        val memberStore = store()
        val owner = RemoteAccountRepository(ApiFactory.account(base, ownerStore), ownerStore)
        val member = RemoteAccountRepository(ApiFactory.account(base, memberStore), memberStore)
        owner.register(
            "Workspace Owner",
            "owner-" + UUID.randomUUID() + "@example.test",
            "Native-password-2026",
        )
        member.register(
            "Workspace Member",
            "member-" + UUID.randomUUID() + "@example.test",
            "Native-password-2026",
        )
        verifyFixtureAccount(owner)
        verifyFixtureAccount(member)
        val invite = owner.invite()
        member.joinWorkspace(invite.code)
        val avatarBytes =
            ByteArrayOutputStream().use { output ->
                val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(android.graphics.Color.CYAN)
                    assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 85, output))
                    output.toByteArray()
                } finally {
                    image.recycle()
                }
            }
        owner.changeAvatar(avatarBytes)
        val avatar = requireNotNull(owner.account.value?.user?.avatar)
        val memberApi = ApiFactory.account(base, memberStore)
        assertArrayEquals(
            avatarBytes,
            memberApi.avatar(avatar.userId, requireNotNull(avatar.revision)).use { it.bytes() },
        )
        owner.changeAvatar(null)
        assertNull(owner.account.value?.user?.avatar)
        val workspace = RemoteWorkspaceRepository(ApiFactory.workspace(base, ownerStore))
        val messenger =
            RemoteMessengerRepository(
                ApiFactory.create(base, ownerStore),
                ApiFactory.files(base, ownerStore),
            )
        val channel = messenger.load(Conversation("")).conversation!!.channelId
        val code =
            messenger.send(
                Conversation(channel),
                MessageDraft("  NativeUniqueCode  ", true),
                UUID.randomUUID().toString(),
            )
        assertEquals(code.id, workspace.search("NativeUniqueCode", "code").single().id)
        val direct = workspace.openDirect(member.account.value!!.user.id)
        assertTrue(direct.direct)
        val file =
            messenger.sendFile(
                Conversation(direct.id),
                MessageDraft("File caption"),
                PendingAttachment("native.txt", byteArrayOf(0, 1, 2, 42)),
                UUID.randomUUID().toString(),
            )
        assertArrayEquals(byteArrayOf(0, 1, 2, 42), messenger.download(file).bytes)
        val png =
            ByteArrayOutputStream().use { output ->
                val image = Bitmap.createBitmap(1100, 550, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(android.graphics.Color.BLUE)
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output))
                    output.toByteArray()
                } finally {
                    image.recycle()
                }
            }
        val photo =
            messenger.sendFile(
                Conversation(direct.id),
                MessageDraft(""),
                PendingAttachment("preview.png", png),
                UUID.randomUUID().toString(),
            )
        val original = messenger.download(photo).bytes
        assertArrayEquals(png, original)
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver =
                InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
            for ((folder, mime, extension) in
                listOf(
                    Triple("Pictures", "image/png", "png"),
                    Triple("Downloads", "application/octet-stream", "bin"),
                )) {
                val saved =
                    saveToDevice(
                        resolver,
                        DownloadDocument("test-${UUID.randomUUID()}.$extension", original),
                        mime,
                    )
                try {
                    assertEquals(folder, saved.folder)
                    assertArrayEquals(
                        original,
                        resolver.openInputStream(saved.uri)!!.use { it.readBytes() },
                    )
                    resolver
                        .query(
                            saved.uri,
                            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                            null,
                            null,
                            null,
                        )
                        ?.use {
                            assertTrue(it.moveToFirst())
                            val deviceFolder =
                                if (folder == "Pictures") Environment.DIRECTORY_PICTURES
                                else Environment.DIRECTORY_DOWNLOADS
                            assertEquals("$deviceFolder/DevSync", it.getString(0).trimEnd('/'))
                        } ?: error("Can't read the saved file")
                } finally {
                    resolver.delete(saved.uri, null, null)
                }
            }
        }
        val preview = requireNotNull(AttachmentImages.preview(original))
        try {
            assertEquals(960, preview.width)
            assertEquals(480, preview.height)
        } finally {
            preview.recycle()
        }
        val integration = workspace.addIntegration("Native CI", channel)
        assertEquals("active", integration.state)
        assertNotNull(integration.secret)
        assertNull(workspace.integrations().single { it.id == integration.id }.secret)
        val testDelivery = workspace.testIntegration(integration.id)
        assertNotNull(testDelivery.lastTestAt)
        assertNull(testDelivery.lastReceivedAt)
        val rotated = workspace.rotateIntegration(integration.id)
        assertNotEquals(integration.secret, rotated.secret)
        workspace.removeIntegration(integration.id)
        val today = java.time.LocalDate.now().toString()
        val export = workspace.export(today, today, "Export-password-2026", false)
        assertTrue(export.bytes.toString(Charsets.UTF_8).contains("devsync-encrypted-json-v1"))
        assertFalse(export.bytes.toString(Charsets.UTF_8).contains("NativeUniqueCode"))
        owner.logout()
        member.logout()
    }
}
