// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/** Small Markdown subset; no HTML, images, scripts or automatic URL requests. */
internal fun formatMessage(text: String): AnnotatedString = buildAnnotatedString {
    val token = Regex("\\*\\*([^*\\n]+)\\*\\*|`([^`\\n]+)`|\\*([^*\\n]+)\\*")
    var offset = 0
    token.findAll(text).forEach { match ->
        append(text.substring(offset, match.range.first))
        when {
            match.groups[1] != null ->
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(match.groupValues[1]) }
            match.groups[2] != null ->
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                    append(match.groupValues[2])
                }
            else ->
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(match.groupValues[3]) }
        }
        offset = match.range.last + 1
    }
    append(text.substring(offset))
}
