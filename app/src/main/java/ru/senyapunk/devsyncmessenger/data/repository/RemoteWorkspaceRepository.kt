// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.repository

import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import ru.senyapunk.devsyncmessenger.data.remote.*
import ru.senyapunk.devsyncmessenger.domain.*

class RemoteWorkspaceRepository(private val api: WorkspaceApi) : WorkspaceRepository {
    override suspend fun createChannel(name: String) =
        api.createChannel(NameBody(name)).toDomain().also {
            if (it.direct || it.name != name) throw IOException("Invalid created channel")
        }

    override suspend fun channelMembers(channelId: String) =
        api.channelMembers(channelId)
            .map { it.domain() }
            .also { members ->
                if (members.map { it.id }.distinct().size != members.size)
                    throw IOException("Duplicate channel members")
            }

    override suspend fun search(query: String, filter: String) =
        api.search(query, filter).map { it.toDomain() }.unique()

    override suspend fun activity() = api.activity().map { it.toDomain() }.unique()

    override suspend fun integrations() =
        api.integrations()
            .map { it.domain() }
            .also {
                if (it.map { item -> item.id }.distinct().size != it.size)
                    throw IOException("Duplicate integrations")
            }

    override suspend fun addIntegration(name: String, channelId: String, provider: String) =
        api.addIntegration(IntegrationRequest(name, channelId, provider)).domain()

    override suspend fun removeIntegration(id: String) {
        api.removeIntegration(id)
    }

    override suspend fun openDirect(person: String) =
        api.openDirect(person).toDomain().also {
            if (!it.direct) throw IOException("Invalid direct conversation")
        }

    private fun IntegrationDto.domain(): Integration {
        if (
            id.isNullOrBlank() ||
                name.isNullOrBlank() ||
                channelId.isNullOrBlank() ||
                state !in listOf("unconfigured", "active")
        )
            throw IOException("Invalid integration")
        val provider = provider ?: "github"
        val expectedPath = "/webhooks/$id"
        if (
            provider !in setOf("github", "gitlab", "generic") ||
                !id.matches(Regex("[A-Za-z0-9_-]{1,128}")) ||
                (webhookPath != null && webhookPath != expectedPath) ||
                (secret != null && !secret.matches(Regex("[A-Za-z0-9_-]{43}"))) ||
                (signingToken != null &&
                    (provider != "gitlab" ||
                        secret == null ||
                        !signingToken.matches(Regex("whsec_[A-Za-z0-9+/]{43}="))))
        )
            throw IOException("Invalid webhook credentials")
        try {
            return Integration(
                id,
                name,
                channelId,
                state!!,
                provider,
                secret,
                expectedPath,
                signingToken,
                lastReceivedAt?.let(Instant::parse),
                lastTestAt?.let(Instant::parse),
            )
        } catch (error: DateTimeParseException) {
            throw IOException("Invalid webhook delivery time", error)
        }
    }

    override suspend fun rotateIntegration(id: String) = api.rotate(id).domain()

    override suspend fun testIntegration(id: String) =
        api.testIntegration(id).domain().also {
            if (it.id != id || it.lastTestAt == null || it.secret != null)
                throw IOException("Invalid webhook test result")
        }

    override suspend fun export(
        start: String,
        end: String,
        password: String,
        includeUndated: Boolean,
    ): DownloadDocument {
        val body = api.export(ExportBody(start, end, password, includeUndated))
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            body.use {
                val bytes = it.bytes()
                if (bytes.size > 48 * 1024 * 1024) throw IOException("Export is too large")
                DownloadDocument("DevSync_${start}_${end}.encrypted.json", bytes)
            }
        }
    }

    private fun List<ru.senyapunk.devsyncmessenger.domain.model.Message>.unique() = also {
        if (map { it.id }.distinct().size != size) throw IOException("Duplicate messages")
    }
}
