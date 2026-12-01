// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import org.junit.Assert.*
import org.junit.Test
import ru.senyapunk.devsyncmessenger.ui.components.formatMessage

class MessageFormattingTest {
    @Test
    fun supportedMarkdownPreservesLineBreaksAndLeavesHtmlAsLiteralText() {
        val result = formatMessage("Hello **team**\nUse `code` and *notes*. <script>x</script>")
        assertEquals("Hello team\nUse code and notes. <script>x</script>", result.text)
        assertEquals(3, result.spanStyles.size)
    }
}
