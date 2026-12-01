// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import android.graphics.Bitmap
import android.util.LruCache
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import ru.senyapunk.devsyncmessenger.data.AttachmentImages
import ru.senyapunk.devsyncmessenger.data.MAX_AVATAR_BYTES
import ru.senyapunk.devsyncmessenger.domain.UserAvatar

internal class AvatarLoader(private val accountApi: AccountApi) {
    private val cache =
        object : LruCache<UserAvatar, Bitmap>(2 * 1024 * 1024) {
            override fun sizeOf(key: UserAvatar, value: Bitmap) = value.byteCount
        }
    private val lock = Mutex()
    private val publicImages =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()

    suspend fun load(avatar: UserAvatar): Bitmap? =
        lock.withLock {
            cache.get(avatar)?.let {
                return@withLock it
            }
            val bytes =
                if (avatar.revision != null) {
                    val response = accountApi.avatar(avatar.userId, avatar.revision)
                    withContext(Dispatchers.IO) {
                        response.use { it.readBounded(MAX_AVATAR_BYTES) }
                    }
                } else {
                    val url =
                        avatar.githubUrl?.takeIf(githubAvatarPattern::matches)
                            ?: return@withLock null
                    withContext(Dispatchers.IO) {
                        // A separate client sends neither the DevSync session nor OAuth
                        // credentials.
                        val request = Request.Builder().url(url).build()
                        publicImages.newCall(request).execute().use { response ->
                            if (response.isSuccessful) response.body?.readBounded(384 * 1024)
                            else null
                        }
                    }
                }
            val preview =
                bytes?.let { withContext(Dispatchers.IO) { AttachmentImages.avatarPreview(it) } }
            if (preview != null) cache.put(avatar, preview)
            preview
        }

    private fun ResponseBody.readBounded(limit: Int): ByteArray {
        if (
            contentType()?.type != "image" ||
                contentLength() > limit ||
                source().request(limit + 1L)
        )
            throw IOException("Invalid avatar response")
        return source().readByteArray()
    }
}
