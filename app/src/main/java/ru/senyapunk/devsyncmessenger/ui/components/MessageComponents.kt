// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.senyapunk.devsyncmessenger.domain.model.Message
import ru.senyapunk.devsyncmessenger.domain.model.MessageKind
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageRow(
    message: Message,
    allowThread: Boolean,
    download: () -> Unit = {},
    loadPreview: suspend (Message) -> android.graphics.Bitmap? = { null },
    retry: () -> Unit = {},
    discard: () -> Unit = {},
    delete: (() -> Unit)? = null,
    moderationEnabled: Boolean = true,
    thread: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .combinedClickable(
                onClick = {},
                onLongClick = if (allowThread) thread else null,
                onLongClickLabel = "Reply in thread",
            )
    ) {
        if (message.kind != MessageKind.BUILD && message.initials.isNotEmpty())
            Avatar(message.initials, message.authorAvatar)
        else Spacer(Modifier.width(34.dp))
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    message.author,
                    color = Palette.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                )
                Text(message.time, color = Palette.Muted, fontSize = 10.sp)
            }
            Spacer(Modifier.height(6.dp))
            if (message.kind == MessageKind.BUILD) {
                Row(
                    Modifier.fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .background(Color(0xFF162D2B), RoundedCornerShape(10.dp))
                ) {
                    Box(
                        Modifier.width(4.dp)
                            .fillMaxHeight()
                            .background(Palette.Green, RoundedCornerShape(4.dp))
                    )
                    Column(Modifier.heightIn(min = 82.dp).padding(12.dp)) {
                        Text(
                            when (message.buildStatus) {
                                "failed" -> "×  Failed"
                                "info" -> "·  Event"
                                else -> "✓  Passed"
                            },
                            color =
                                if (message.buildStatus == "failed") Color(0xFFFF5964)
                                else Palette.Green,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(message.text, color = Palette.Text, fontSize = 11.sp)
                        message.githubRunUrl?.let { url ->
                            val context = LocalContext.current
                            val browser = LocalUriHandler.current
                            TextButton(
                                onClick = {
                                    try {
                                        browser.openUri(url)
                                    } catch (_: IllegalArgumentException) {
                                        Toast.makeText(
                                                context,
                                                "No browser could open GitHub.",
                                                Toast.LENGTH_SHORT,
                                            )
                                            .show()
                                    }
                                },
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text("Open run on GitHub", color = Palette.Cyan)
                            }
                        }
                    }
                }
            } else {
                if (message.text.isNotEmpty())
                    Text(
                        formatMessage(message.text),
                        color = Palette.Text,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                if (message.kind == MessageKind.CODE) CodeCard(message)
                if (message.kind == MessageKind.FILE) {
                    if (message.text.isNotEmpty()) Spacer(Modifier.height(6.dp))
                    AttachmentCard(message, loadPreview, download)
                }
                if (message.delivery != "sent") {
                    Text(
                        if (message.delivery == "queued") "Queued · waiting for connection"
                        else "Delivery failed · check your access",
                        color = Palette.Muted,
                        fontSize = 10.sp,
                    )
                    Row {
                        TextButton(onClick = retry) { Text("Retry", color = Palette.Cyan) }
                        TextButton(onClick = discard) { Text("Discard", color = Palette.Muted) }
                    }
                }
                if (allowThread && message.replies > 0)
                    TextButton(
                        onClick = thread,
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.height(28.dp),
                    ) {
                        Text(
                            if (message.replies > 0) "◌  ${message.replies} replies  ›"
                            else "Reply in thread",
                            color = Palette.Cyan,
                            fontSize = 11.sp,
                        )
                    }
            }
        }
        if (delete != null && message.delivery == "sent") {
            var expanded by remember(message.id) { mutableStateOf(false) }
            // The touch target sits beside the message so it cannot expand the text header.
            Box {
                IconButton(
                    onClick = { expanded = true },
                    enabled = moderationEnabled,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Icon(
                            Icons.Default.MoreVert,
                            "Message options",
                            tint = Palette.Muted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(
                        text = { Text("Delete message") },
                        onClick = {
                            expanded = false
                            delete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun CodeCard(message: Message) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(message.id, message.code) { mutableStateOf(false) }
    Column(
        Modifier.padding(top = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF101924))
    ) {
        Row(
            Modifier.fillMaxWidth().background(Palette.Card).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "{}  ${message.fileName ?: "snippet.txt"}",
                color = Palette.Text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(message.code.orEmpty()))
                    copied = true
                },
                modifier = Modifier.height(32.dp),
            ) {
                Text(if (copied) "Copied" else "Copy", color = Palette.Text, fontSize = 10.sp)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp).heightIn(min = 74.dp)) {
            Text(
                buildAnnotatedString {
                    message.code.orEmpty().lines().forEachIndexed { i, line ->
                        withStyle(SpanStyle(color = Palette.Muted)) { append("${i+1}  ") }
                        var cursor = 0
                        Regex("\\b(import|const|export|new|fun|val|class|return)\\b")
                            .findAll(line)
                            .forEach { match ->
                                append(line.substring(cursor, match.range.first))
                                withStyle(SpanStyle(color = Palette.Cyan)) { append(match.value) }
                                cursor = match.range.last + 1
                            }
                        append(line.substring(cursor))
                        if (i < message.code.orEmpty().lines().lastIndex) append("\n")
                    }
                },
                color = Palette.Text,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 14.sp,
            )
        }
    }
}
