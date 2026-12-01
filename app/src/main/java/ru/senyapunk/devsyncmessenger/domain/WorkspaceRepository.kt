// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.domain

import ru.senyapunk.devsyncmessenger.domain.model.Channel
import ru.senyapunk.devsyncmessenger.domain.model.Message

data class Integration(
    val id: String,
    val name: String,
    val channelId: String,
    val state: String,
    val provider: String = "github",
    val secret: String? = null,
    val webhookPath: String? = null,
    val signingToken: String? = null,
    val lastReceivedAt: java.time.Instant? = null,
    val lastTestAt: java.time.Instant? = null,
)

data class DownloadDocument(val name: String, val bytes: ByteArray)

interface WorkspaceRepository {
    suspend fun search(query: String, filter: String): List<Message>

    suspend fun activity(): List<Message>

    suspend fun integrations(): List<Integration>

    suspend fun addIntegration(
        name: String,
        channelId: String,
        provider: String = "github",
    ): Integration

    suspend fun removeIntegration(id: String)

    suspend fun openDirect(person: String): Channel

    suspend fun createChannel(name: String): Channel = throw UnsupportedOperationException()

    suspend fun channelMembers(channelId: String): List<WorkspaceMember> =
        throw UnsupportedOperationException()

    suspend fun rotateIntegration(id: String): Integration = throw UnsupportedOperationException()

    suspend fun testIntegration(id: String): Integration = throw UnsupportedOperationException()

    suspend fun export(
        start: String,
        end: String,
        password: String,
        includeUndated: Boolean,
    ): DownloadDocument = throw UnsupportedOperationException()
}

data class LocalPreferences(
    val name: String = "Arseniy Kubinskiy",
    val handle: String = "arseniy",
    val status: String = "Online",
    val compact: Boolean = false,
    val notifications: Boolean = true,
)

interface PreferencesStore {
    fun read(): LocalPreferences

    fun write(value: LocalPreferences)
}
