// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import ru.senyapunk.devsyncmessenger.data.remote.AvatarLoader
import ru.senyapunk.devsyncmessenger.domain.UserAvatar
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

internal val LocalAvatarLoader = staticCompositionLocalOf<AvatarLoader?> { null }

@Composable
internal fun Avatar(
    initials: String,
    photo: UserAvatar? = null,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    fontSize: TextUnit = 11.sp,
) {
    val color =
        when (initials) {
            "MK" -> Color(0xFF7954D6)
            "DP" -> Color(0xFF16AAA9)
            else -> Palette.Blue
        }
    val loader = LocalAvatarLoader.current
    val image by
        produceState<Bitmap?>(null, photo, loader) {
            value = null
            if (photo != null && loader != null) {
                value =
                    try {
                        loader.load(photo)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        null
                    }
            }
        }
    Box(
        modifier.size(size).clip(CircleShape).background(color),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(),
                null,
                Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text(initials, color = Palette.Text, fontSize = fontSize, fontWeight = FontWeight.Bold)
        }
    }
}
