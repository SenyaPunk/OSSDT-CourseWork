// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import ru.senyapunk.devsyncmessenger.R
import ru.senyapunk.devsyncmessenger.domain.UserAvatar
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun WorkspaceHeader(
    title: String,
    back: (() -> Unit)? = null,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null)
            IconButton(onClick = back) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Text)
            }
        else Spacer(Modifier.width(6.dp))
        Text(
            title,
            fontSize = 25.sp,
            color = Palette.Text,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        if (action != null) TextButton(onClick = onAction) { Text(action, color = Palette.Cyan) }
    }
}

@Composable
internal fun PageBody(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        content = content,
    )
}

@Composable
internal fun BodyText(
    text: String,
    modifier: Modifier = Modifier,
    horizontalArr: Arrangement.Horizontal = Arrangement.Start,
) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = horizontalArr) {
        Text(text, color = Palette.Muted, fontSize = 13.sp, lineHeight = 21.sp, modifier = modifier)
    }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text,
        color = Palette.Muted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 26.dp, bottom = 10.dp),
    )
}

@Composable
internal fun DesignField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    password: Boolean = false,
    email: Boolean = false,
    maxLength: Int = 200,
    enabled: Boolean = true,
    numeric: Boolean = false,
) {
    var visible by remember { mutableStateOf(false) }
    if (label.isNotEmpty())
        Text(
            label,
            color = Palette.Muted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 12.dp, bottom = 7.dp),
        )
    TextField(
        value,
        { if (it.length <= maxLength) onChange(it) },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        placeholder = { Text(placeholder, color = Palette.Muted, fontSize = 13.sp) },
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Palette.Text),
        visualTransformation =
            if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions =
            KeyboardOptions(
                keyboardType =
                    when {
                        password -> KeyboardType.Password
                        numeric -> KeyboardType.Number
                        email -> KeyboardType.Email
                        else -> KeyboardType.Text
                    }
            ),
        leadingIcon = {
            Icon(
                when {
                    password -> Icons.Default.Lock
                    email -> Icons.Default.Email
                    numeric -> Icons.Default.Lock
                    label == "Full name" -> Icons.Default.Person
                    else -> Icons.Default.Search
                },
                null,
                tint = Palette.Muted,
                modifier = Modifier.size(22.dp),
            )
        },
        trailingIcon =
            if (password) {
                {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(
                            painter =
                                painterResource(
                                    if (visible) R.drawable.eye_on_icon else R.drawable.eye_off_icon
                                ),
                            contentDescription = if (visible) "eye_on" else "eye_off",
                            tint = Palette.Muted,
                        )
                    }
                }
            } else null,
        colors =
            TextFieldDefaults.colors(
                focusedContainerColor = Palette.Card,
                unfocusedContainerColor = Palette.Card,
                disabledContainerColor = Palette.Card,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = Palette.Cyan,
            ),
    )
}

@Composable
internal fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    cyan: Boolean = false,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(14.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = if (cyan) Palette.Cyan else Palette.Blue,
                contentColor = if (cyan) Palette.Background else Palette.Text,
            ),
    ) {
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun LinkButton(text: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        TextButton(onClick = onClick) { Text(text, color = Palette.Cyan, fontSize = 12.sp) }
    }
}

@Composable
internal fun InfoCard(
    title: String,
    subtitle: String,
    icon: String = "✓",
    color: Color = Palette.Cyan,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .padding(vertical = 5.dp)
            .background(Palette.Card, RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesignIcon(icon, color, Modifier.width(40.dp).height(24.dp).padding(end = 16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                color = Palette.Muted,
                fontSize = 11.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (onClick != null)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.Muted)
    }
}

/** Small original stroke icons matching the outline language of the Penpot reference. */
@Composable
internal fun DesignIcon(kind: String, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val unit = size.minDimension / 24f
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x: Float, y: Float, xx: Float, yy: Float) =
            drawLine(color, point(x, y), point(xx, yy), 1.8f * unit)
        val stroke = Stroke(1.8f * unit)
        when (kind) {
            "◇" -> {
                val path =
                    Path().apply {
                        moveTo(3f * unit, 7f * unit)
                        lineTo(12f * unit, 2f * unit)
                        lineTo(21f * unit, 7f * unit)
                        lineTo(12f * unit, 12f * unit)
                        close()
                    }
                drawPath(path, color, style = stroke)
                line(3f, 12f, 12f, 17f)
                line(12f, 17f, 21f, 12f)
                line(3f, 17f, 12f, 22f)
                line(12f, 22f, 21f, 17f)
            }
            "♙" -> {
                drawCircle(color, 4f * unit, point(12f, 6f), style = stroke)
                drawArc(
                    color,
                    180f,
                    180f,
                    false,
                    point(4f, 11f),
                    Size(16f * unit, 18f * unit),
                    style = stroke,
                )
            }
            "♧" -> {
                val path =
                    Path().apply {
                        moveTo(5f * unit, 17f * unit)
                        lineTo(7f * unit, 14f * unit)
                        lineTo(7f * unit, 8f * unit)
                        cubicTo(7f * unit, 1f * unit, 17f * unit, 1f * unit, 17f * unit, 8f * unit)
                        lineTo(17f * unit, 14f * unit)
                        lineTo(19f * unit, 17f * unit)
                        close()
                    }
                drawPath(path, color, style = stroke)
                drawArc(
                    color,
                    0f,
                    180f,
                    false,
                    point(9f, 17f),
                    Size(6f * unit, 5f * unit),
                    style = stroke,
                )
            }
            "✉" -> {
                drawRoundRect(
                    color,
                    point(2f, 4f),
                    Size(20f * unit, 16f * unit),
                    CornerRadius(2f * unit),
                    style = stroke,
                )
                line(2f, 5f, 12f, 13f)
                line(12f, 13f, 22f, 5f)
            }
            "▯" -> {
                drawRoundRect(
                    color,
                    point(6f, 2f),
                    Size(12f * unit, 20f * unit),
                    CornerRadius(2f * unit),
                    style = stroke,
                )
                line(11f, 19f, 13f, 19f)
            }
            "↪" -> {
                line(10f, 3f, 4f, 3f)
                line(4f, 3f, 4f, 21f)
                line(4f, 21f, 10f, 21f)
                line(10f, 12f, 22f, 12f)
                line(17f, 7f, 22f, 12f)
                line(17f, 17f, 22f, 12f)
            }
            "+" -> {
                line(12f, 4f, 12f, 20f)
                line(4f, 12f, 20f, 12f)
            }
            "↗" -> {
                line(5f, 19f, 20f, 4f)
                line(11f, 4f, 20f, 4f)
                line(20f, 4f, 20f, 13f)
            }
            "✓" -> {
                line(4f, 12f, 10f, 18f)
                line(10f, 18f, 21f, 5f)
            }
            else -> drawCircle(color, 8f * unit, point(12f, 12f), style = stroke)
        }
    }
}

@Composable
internal fun ChoiceRow(items: List<String>, selected: String, onSelect: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { label ->
            Box(
                Modifier.background(
                        if (label.equals(selected, true)) Palette.Cyan else Palette.Panel,
                        RoundedCornerShape(20.dp),
                    )
                    .clickable { onSelect(label) }
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    label,
                    color = if (label.equals(selected, true)) Palette.Background else Palette.Muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun ProfileAvatar(name: String, photo: UserAvatar?) {
    Box(
        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Avatar(name.trim().firstOrNull()?.uppercase() ?: "A", photo, size = 82.dp, fontSize = 32.sp)
    }
}
