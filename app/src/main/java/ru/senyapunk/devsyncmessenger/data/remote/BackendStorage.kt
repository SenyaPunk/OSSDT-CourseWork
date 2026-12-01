// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Keep credentials, history and pending writes isolated by the configured API endpoint. */
internal fun backendStorageBucket(kind: String, baseUrl: String): String {
    val endpoint = baseUrl.toHttpUrl().toString()
    val digest = MessageDigest.getInstance("SHA-256").digest(endpoint.toByteArray(Charsets.UTF_8))
    return "$kind-" + digest.joinToString("") { "%02x".format(it) }
}
