// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import ru.senyapunk.devsyncmessenger.domain.model.Channel
import ru.senyapunk.devsyncmessenger.domain.model.Message
import ru.senyapunk.devsyncmessenger.domain.model.MessageKind

private val githubRunUrlPattern =
    Regex(
        """https://github\.com/[A-Za-z0-9][A-Za-z0-9-]{0,38}/(?!\.{1,2}/)[A-Za-z0-9_.-]{1,100}/actions/runs/[1-9][0-9]{0,19}"""
    )

// Nullable wire fields make malformed JSON a controlled failure, not an NPE inside Compose.
data class ChannelDto(
    val id: String?,
    val name: String?,
    val subtitle: String?,
    val members: Int?,
    val unread: Int?,
    val pinned: Boolean?,
    val direct: Boolean? = null,
) {
    fun toDomain(): Channel =
        Channel(
            id.required("channel.id"),
            name.required("channel.name"),
            subtitle.orEmpty(),
            members?.takeIf { it >= 0 } ?: invalid("channel.members"),
            unread?.takeIf { it >= 0 } ?: invalid("channel.unread"),
            pinned ?: false,
            direct ?: false,
        )
}

data class MessageDto(
    val id: String?,
    val channelId: String?,
    val parentId: String?,
    val author: String?,
    val initials: String?,
    val time: String?,
    val text: String?,
    val kind: String?,
    val code: String?,
    val fileName: String?,
    val replies: Int?,
    val createdAt: String? = null,
    val attachmentId: String? = null,
    val fileSize: Long? = null,
    val buildStatus: String? = null,
    val requestId: String? = null,
    val authorAvatar: AvatarDto? = null,
    val githubRunUrl: String? = null,
    val parentReplies: Int? = null,
    val authorId: String? = null,
) {
    fun toDomain(): Message {
        val type =
            when (kind) {
                "text" -> MessageKind.TEXT
                "code" -> MessageKind.CODE
                "build" -> MessageKind.BUILD
                "file" -> MessageKind.FILE
                else -> invalid("message.kind")
            }
        if (type == MessageKind.CODE && code == null) invalid("message.code")
        if (
            type == MessageKind.FILE &&
                (attachmentId.isNullOrBlank() ||
                    fileName.isNullOrBlank() ||
                    fileSize == null ||
                    fileSize !in 1..1048576)
        )
            invalid("message.attachment")
        val displayTime =
            createdAt?.let {
                try {
                    DateTimeFormatter.ofPattern("HH:mm")
                        .withZone(ZoneId.systemDefault())
                        .format(Instant.parse(it))
                } catch (_: java.time.DateTimeException) {
                    invalid("message.createdAt")
                }
            } ?: time.required("message.time")
        return Message(
            id.required("message.id"),
            channelId.required("message.channelId"),
            parentId,
            author.required("message.author"),
            initials.orEmpty(),
            displayTime,
            text ?: invalid("message.text"),
            type,
            code,
            fileName,
            replies?.takeIf { it >= 0 } ?: invalid("message.replies"),
            attachmentId = attachmentId,
            fileSize = fileSize,
            buildStatus = buildStatus ?: "passed",
            requestId = requestId,
            authorId = authorId,
            authorAvatar = authorAvatar?.domain(),
            githubRunUrl =
                githubRunUrl?.takeIf {
                    type == MessageKind.BUILD && githubRunUrlPattern.matches(it)
                },
        )
    }
}

private fun String?.required(field: String): String =
    this?.takeIf { it.isNotBlank() } ?: invalid(field)

private fun invalid(field: String): Nothing = throw IOException("Invalid API response: $field")
