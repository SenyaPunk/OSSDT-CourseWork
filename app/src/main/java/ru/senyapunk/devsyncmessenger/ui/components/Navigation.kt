// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.senyapunk.devsyncmessenger.domain.UserAvatar
import ru.senyapunk.devsyncmessenger.presentation.Screen
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

private val bottomTabs = listOf("Channels", "Search", "Threads", "Integrations")

@Composable
internal fun Header(
    screen: Screen,
    online: Boolean,
    channels: () -> Unit,
    back: () -> Unit,
    search: () -> Unit,
    profile: () -> Unit,
    profileInitial: String = "A",
    profilePhoto: UserAvatar? = null,
) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).background(Palette.Panel).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = if (screen == Screen.THREAD) back else channels) {
            Icon(
                if (screen == Screen.THREAD) Icons.AutoMirrored.Filled.ArrowBack
                else Icons.Default.Menu,
                "Back / Channels",
                tint = Palette.Text,
            )
        }
        Text(
            if (screen == Screen.THREAD) "Thread" else "DevSync",
            color = Palette.Text,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        if (screen == Screen.CHAT)
            Box(
                Modifier.padding(start = 12.dp)
                    .size(5.dp)
                    .background(if (online) Palette.Green else Palette.Muted, CircleShape)
            )
        Spacer(Modifier.weight(1f))
        if (screen == Screen.THREAD)
            IconButton(onClick = back) {
                Icon(Icons.Default.Close, "Close thread", tint = Palette.Muted)
            }
        else {
            IconButton(onClick = search) {
                Icon(Icons.Default.Search, "Search", tint = Palette.Muted)
            }
            Avatar(
                profileInitial,
                profilePhoto,
                modifier =
                    Modifier.clip(CircleShape)
                        .clickable(role = Role.Button, onClick = profile)
                        .semantics { contentDescription = "Profile" },
                fontSize = 20.sp,
            )
        }
    }
}

@Composable
internal fun BottomBar(selected: String, click: (String) -> Unit) {
    val selectedIndex = bottomTabs.indexOf(selected)
    val indicatorPosition =
        animateFloatAsState(
            selectedIndex.coerceAtLeast(0).toFloat(),
            animationSpec = tween(220, easing = FastOutSlowInEasing),
            label = "Bottom navigation indicator",
        )
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    Box(
        Modifier.fillMaxWidth().height(82.dp).background(Palette.Panel).testTag("bottomNavigation")
    ) {
        Row(Modifier.fillMaxSize().selectableGroup()) {
            bottomTabs.forEach { label ->
                val isSelected = label == selected
                Column(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = { click(label) },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(17.dp))
                    val color = if (isSelected) Palette.Cyan else Palette.Muted
                    when (label) {
                        "Channels" ->
                            Text(
                                "#",
                                color = color,
                                fontSize = 24.sp,
                                modifier = Modifier.height(27.dp),
                            )
                        "Search" ->
                            Icon(
                                Icons.Default.Search,
                                null,
                                tint = color,
                                modifier = Modifier.size(27.dp),
                            )
                        "Threads" -> ThreadIcon(color)
                        else -> PlugIcon(color)
                    }
                    Text(
                        label,
                        color = if (isSelected) Palette.Cyan else Palette.Text,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        if (selectedIndex >= 0) {
            Box(
                Modifier.fillMaxWidth(1f / bottomTabs.size)
                    .height(3.dp)
                    .graphicsLayer {
                        translationX = direction * size.width * indicatorPosition.value
                    }
                    .padding(horizontal = 10.dp)
                    .background(Palette.Cyan, CircleShape)
                    .testTag("bottomNavigationIndicator")
            )
        }
    }
}

@Composable
internal fun PlugIcon(color: Color) {
    Canvas(Modifier.size(27.dp)) {
        val width = 1.6.dp.toPx()
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(
                color,
                androidx.compose.ui.geometry.Offset(x1.dp.toPx(), y1.dp.toPx()),
                androidx.compose.ui.geometry.Offset(x2.dp.toPx(), y2.dp.toPx()),
                width,
            )
        line(10f, 3f, 10f, 9f)
        line(17f, 3f, 17f, 9f)
        drawRoundRect(
            color,
            topLeft = androidx.compose.ui.geometry.Offset(7.dp.toPx(), 9.dp.toPx()),
            size = androidx.compose.ui.geometry.Size(13.dp.toPx(), 10.dp.toPx()),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width),
        )
        line(13.5f, 19f, 13.5f, 25f)
    }
}

@Composable
internal fun ThreadIcon(color: Color) {
    Canvas(Modifier.size(27.dp)) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6.dp.toPx())
        drawRoundRect(
            color,
            topLeft = androidx.compose.ui.geometry.Offset(3.dp.toPx(), 3.dp.toPx()),
            size = androidx.compose.ui.geometry.Size(15.dp.toPx(), 12.dp.toPx()),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
            style = stroke,
        )
        drawLine(
            color,
            androidx.compose.ui.geometry.Offset(10.dp.toPx(), 18.dp.toPx()),
            androidx.compose.ui.geometry.Offset(23.dp.toPx(), 18.dp.toPx()),
            1.6.dp.toPx(),
        )
        drawLine(
            color,
            androidx.compose.ui.geometry.Offset(23.dp.toPx(), 9.dp.toPx()),
            androidx.compose.ui.geometry.Offset(23.dp.toPx(), 22.dp.toPx()),
            1.6.dp.toPx(),
        )
    }
}
