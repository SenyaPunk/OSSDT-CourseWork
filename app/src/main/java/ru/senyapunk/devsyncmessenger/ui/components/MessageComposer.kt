// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.senyapunk.devsyncmessenger.R
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun MessageComposer(
    value: String,
    change: (String) -> Unit,
    onInputFocus: (Boolean) -> Unit,
    hint: String,
    thread: Boolean,
    sending: Boolean,
    typing: Boolean,
    canAttach: Boolean,
    codeMode: Boolean,
    canSend: Boolean,
    code: () -> Unit,
    attach: () -> Unit,
    send: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = 12.dp,
                vertical = if (typing) 6.dp else 12.dp,
            )
            .clip(shape)
            .background(Palette.Card)
            .border(
                width = 1.dp,
                color = Palette.Muted.copy(alpha = 0.12f),
                shape = shape,
            )
            .padding(6.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        IconButton(
            onClick = attach,
            enabled = canAttach && !sending,
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.attach_icon),
                contentDescription = "Add attachment",
                tint = Palette.Muted.copy(
                    alpha = if (canAttach && !sending) 1f else 0.35f,
                ),
                modifier = Modifier.size(22.dp),
            )
        }

        if (!thread) {
            IconButton(
                onClick = code,
                enabled = !sending,
                modifier = Modifier
                    .size(44.dp)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (codeMode)
                            Palette.Blue
                        else
                            Palette.Card,
                    ),
            ) {
                Icon(
                    painter = painterResource(R.drawable.code_icon),
                    contentDescription = "Code snippet",
                    tint = if (codeMode) Palette.Background else Palette.Muted,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        BasicTextField(
            value = value,
            onValueChange = change,
            enabled = !sending,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged {
                    onInputFocus(it.isFocused)
                }
                .heightIn(min = 44.dp, max = 144.dp),
            textStyle = TextStyle(
                color = Palette.Text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontFamily = if (codeMode)
                    FontFamily.Monospace
                else
                    FontFamily.Default,
            ),
            cursorBrush = SolidColor(Palette.Cyan),
            decorationBox = { inner ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .padding(
                            horizontal = 8.dp,
                            vertical = 12.dp,
                        ),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = hint,
                            color = Palette.Muted,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    inner()
                }
            },
        )

        Spacer(Modifier.width(4.dp))

        IconButton(
            onClick = send,
            enabled = canSend && !sending,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (canSend || sending)
                        Palette.Blue
                    else
                        Palette.Blue.copy(alpha = 0.15f),
                ),
        ) {
            if (sending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Palette.Background,
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Send message",
                    tint = if (canSend)
                        Palette.Background
                    else
                        Palette.Muted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
