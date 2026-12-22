// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import java.io.IOException
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.remote.MessageDto

class MessageDtoTest {
    private fun dto() =
        MessageDto(
            "id",
            "backend-core",
            null,
            "Author",
            "A",
            "09:41",
            "Text",
            "text",
            null,
            null,
            0,
        )

    @Test
    fun `malformed wire models fail before reaching the UI`() {
        assertThrows(IOException::class.java) { dto().copy(id = null).toDomain() }
        assertThrows(IOException::class.java) { dto().copy(kind = "unsupported").toDomain() }
        assertThrows(IOException::class.java) { dto().copy(replies = -1).toDomain() }
        assertThrows(IOException::class.java) { dto().copy(kind = "code", code = null).toDomain() }
    }

    @Test
    fun `timestamp is displayed in the device timezone rather than server UTC`() {
        val old = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Moscow"))
            assertEquals("13:00", dto().copy(createdAt = "2026-11-26T10:00:00Z").toDomain().time)
        } finally {
            TimeZone.setDefault(old)
        }
    }

    @Test
    fun `only build messages can open a direct GitHub workflow run`() {
        val url = "https://github.com/dev-team/mobile.app/actions/runs/123456"
        val build = dto().copy(kind = "build", githubRunUrl = url)
        assertEquals(url, build.toDomain().githubRunUrl)
        assertNull(dto().copy(githubRunUrl = url).toDomain().githubRunUrl)
        assertNull(build.copy(githubRunUrl = null).toDomain().githubRunUrl)
        for (invalidUrl in
            listOf(
                url.replace("github.com", "github.com.example.test"),
                url.replace("https://", "http://"),
                "$url?redirect=example.test",
                url.replace("mobile.app", ".."),
                "$url\n",
            )) {
            assertNull(build.copy(githubRunUrl = invalidUrl).toDomain().githubRunUrl)
        }
    }
}
