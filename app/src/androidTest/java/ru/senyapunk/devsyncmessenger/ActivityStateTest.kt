// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.*
import ru.senyapunk.devsyncmessenger.data.remote.backendStorageBucket
import ru.senyapunk.devsyncmessenger.data.repository.*
import ru.senyapunk.devsyncmessenger.domain.*
import ru.senyapunk.devsyncmessenger.domain.model.*

class ActivityStateTest {
    @Test
    fun encryptedSessionAndDraftSurviveReconstructionAndRemainScoped() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val kind = "native-encryption-" + UUID.randomUUID()
        val bucket = backendStorageBucket(kind, "https://example.com/")
        val encrypted = SecureLocalStore(context, bucket)
        val first = SessionStore(encrypted)
        val user =
            AccountUser(
                "user-one",
                "Native User",
                "user@example.test",
                "native_user",
                "Online",
                false,
            )
        val team = TeamWorkspace("team-one", "Native team", "admin", 1)
        first.activate("A".repeat(43), user, listOf(team))
        val canonicalBucket = backendStorageBucket(kind, "https://EXAMPLE.COM:443/")
        val reconstructed = SessionStore(SecureLocalStore(context, canonicalBucket))
        assertEquals(user.id, reconstructed.account.value?.user?.id)
        assertNull(
            SessionStore(
                    SecureLocalStore(context, backendStorageBucket(kind, "https://example.net/"))
                )
                .credentials()
        )
        val storage = EncryptedMessengerStorage(encrypted, user.id + "/" + team.id)
        storage.write(
            MessengerDiskState(
                drafts = mapOf("channel/" to MessageDraft("Sensitive retained draft"))
            )
        )
        assertEquals(
            "Sensitive retained draft",
            EncryptedMessengerStorage(encrypted, "user-one/team-one")
                .read()
                .drafts["channel/"]
                ?.text,
        )
        assertTrue(
            EncryptedMessengerStorage(encrypted, "other-user/team-one").read().drafts.isEmpty()
        )
        assertTrue(
            EncryptedMessengerStorage(
                    SecureLocalStore(context, backendStorageBucket(kind, "https://example.net/")),
                    "user-one/team-one",
                )
                .read()
                .drafts
                .isEmpty()
        )
        val raw =
            java.io
                .File(context.noBackupFilesDir, bucket)
                .listFiles()!!
                .flatMap { it.readBytes().toList() }
                .toByteArray()
                .toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains("Sensitive retained draft"))
        assertFalse(raw.contains("A".repeat(43)))
        reconstructed.clear()
        assertNull(SessionStore(encrypted).account.value)
    }
}
