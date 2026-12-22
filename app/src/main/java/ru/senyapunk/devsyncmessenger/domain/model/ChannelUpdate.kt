// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.domain.model

sealed interface ChannelUpdate {
    data object Ready : ChannelUpdate

    data object Refresh : ChannelUpdate

    data class Posted(val message: Message, val parentReplies: Int? = null) : ChannelUpdate {
        fun roots(messages: List<Message>): List<Message> =
            if (message.parentId == null) messages.mergeDelivery(message)
            else
                messages.map {
                    if (it.id == message.parentId && parentReplies != null)
                        it.copy(replies = parentReplies)
                    else it
                }

        fun merge(snapshot: MessengerSnapshot, conversation: Conversation): MessengerSnapshot {
            if (conversation.channelId != message.channelId) return snapshot
            return snapshot.copy(
                messages = roots(snapshot.messages),
                replies =
                    if (message.parentId != null && message.parentId == conversation.parentId)
                        snapshot.replies.mergeDelivery(message)
                    else snapshot.replies,
            )
        }
    }
}

// An SSE echo may precede the POST response or confirm a queued delivery with a different local id.
internal fun List<Message>.mergeDelivery(message: Message): List<Message> {
    val index = indexOfFirst {
        it.id == message.id ||
            (it.requestId != null &&
                it.requestId == message.requestId &&
                it.authorId == message.authorId &&
                (it.delivery != "sent" || message.delivery != "sent"))
    }
    if (index < 0) return this + message
    if (this[index].delivery == "sent") return this
    return toMutableList().apply { set(index, message) }
}
