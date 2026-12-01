// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

@Composable
fun DevSyncMessengerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme =
            darkColorScheme(
                primary = Palette.Cyan,
                background = Palette.Background,
                surface = Palette.Panel,
                onSurface = Palette.Text,
            ),
        typography = Typography,
        content = content,
    )
}
