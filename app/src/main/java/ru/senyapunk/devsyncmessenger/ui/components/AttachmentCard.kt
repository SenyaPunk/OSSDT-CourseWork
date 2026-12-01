// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.senyapunk.devsyncmessenger.data.AttachmentImages
import ru.senyapunk.devsyncmessenger.data.attachmentMimeType
import ru.senyapunk.devsyncmessenger.domain.model.Message
import ru.senyapunk.devsyncmessenger.domain.model.PendingAttachment
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

private sealed interface PhotoPreview {
    data object Loading : PhotoPreview

    data object Unavailable : PhotoPreview

    data class Ready(val bitmap: Bitmap) : PhotoPreview
}

@Composable
internal fun AttachmentCard(
    message: Message,
    loadPreview: suspend (Message) -> Bitmap?,
    save: () -> Unit,
) {
    val name = message.fileName ?: "Attachment"
    val ready = message.delivery == "sent" && message.attachmentId != null
    val photo = attachmentMimeType(name).startsWith("image/")
    var attempt by remember(message.attachmentId) { mutableIntStateOf(0) }
    var expanded by remember(message.attachmentId) { mutableStateOf(false) }
    val preview by
        produceState<PhotoPreview?>(null, message.attachmentId, ready, attempt) {
            value = null
            if (photo && ready) {
                value = PhotoPreview.Loading
                value =
                    try {
                        loadPreview(message)?.let(PhotoPreview::Ready) ?: PhotoPreview.Unavailable
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        PhotoPreview.Unavailable
                    }
            }
        }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card)) {
        when (val current = preview) {
            is PhotoPreview.Ready ->
                Image(
                    bitmap = current.bitmap.asImageBitmap(),
                    contentDescription = "Photo: $name",
                    modifier =
                        Modifier.fillMaxWidth().heightIn(min = 48.dp, max = 240.dp).clickable(
                            role = Role.Button,
                            onClickLabel = "Open photo",
                        ) {
                            expanded = true
                        },
                    contentScale = ContentScale.Fit,
                )
            PhotoPreview.Loading ->
                Text(
                    "Loading photo…",
                    color = Palette.Muted,
                    modifier = Modifier.padding(12.dp),
                    fontSize = 12.sp,
                )
            PhotoPreview.Unavailable ->
                TextButton(onClick = { attempt++ }) {
                    Text("Preview unavailable · Retry", color = Palette.Cyan)
                }
            null -> Unit
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(
                    name,
                    color = Palette.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val details =
                    listOfNotNull(
                        name
                            .substringAfterLast('.', "")
                            .takeIf { it.length in 1..8 }
                            ?.uppercase(Locale.ROOT),
                        message.fileSize?.let(::attachmentSize),
                    )
                if (details.isNotEmpty())
                    Text(details.joinToString(" · "), color = Palette.Muted, fontSize = 11.sp)
            }
            if (ready) TextButton(onClick = save) { Text("Save", color = Palette.Cyan) }
        }
    }

    val fullSize = preview as? PhotoPreview.Ready
    if (expanded && fullSize != null) {
        Dialog(onDismissRequest = { expanded = false }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Image(
                        fullSize.bitmap.asImageBitmap(),
                        "Photo: $name",
                        Modifier.fillMaxWidth().heightIn(max = 440.dp),
                        contentScale = ContentScale.Fit,
                    )
                    Text(
                        name,
                        color = Palette.Text,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { expanded = false }) {
                            Text("Close", color = Palette.Muted)
                        }
                        TextButton(
                            onClick = {
                                expanded = false
                                save()
                            }
                        ) {
                            Text("Save", color = Palette.Cyan)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PendingAttachmentCard(
    file: PendingAttachment,
    removable: Boolean,
    remove: () -> Unit,
) {
    val preview by
        produceState<Bitmap?>(null, file) {
            value = null
            if (!attachmentMimeType(file.name).startsWith("image/")) return@produceState
            value =
                try {
                    withContext(Dispatchers.IO) { AttachmentImages.preview(file.data) }
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: Exception) {
                    null
                }
        }
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.Card)
            .padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        preview?.let {
            Image(
                it.asImageBitmap(),
                null,
                Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
                contentScale = ContentScale.Crop,
            )
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(
                file.name,
                color = Palette.Text,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(attachmentSize(file.data.size.toLong()), color = Palette.Muted, fontSize = 11.sp)
        }
        TextButton(onClick = remove, enabled = removable) { Text("Remove", color = Palette.Cyan) }
    }
}

private fun attachmentSize(size: Long): String =
    if (size < 1024) "$size B" else String.format(Locale.getDefault(), "%.1f KiB", size / 1024.0)
