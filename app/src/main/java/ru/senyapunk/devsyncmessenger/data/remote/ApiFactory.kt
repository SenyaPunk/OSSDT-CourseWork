// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import ru.senyapunk.devsyncmessenger.data.SessionSource

object ApiFactory {
    fun create(baseUrl: String, session: SessionSource? = null): MyApi =
        retrofit(baseUrl, session).create(MyApi::class.java)

    fun workspace(baseUrl: String, session: SessionSource? = null): WorkspaceApi =
        retrofit(baseUrl, session).create(WorkspaceApi::class.java)

    fun account(baseUrl: String, session: SessionSource): AccountApi =
        retrofit(baseUrl, session, accountRequests = true).create(AccountApi::class.java)

    fun files(baseUrl: String, session: SessionSource): AttachmentApi =
        retrofit(baseUrl, session).create(AttachmentApi::class.java)

    fun events(baseUrl: String, session: SessionSource): ChannelEvents =
        ChannelEvents(
            baseUrl.toHttpUrl(),
            // Dedicated dispatcher. A stream can span a session, but not a missed heartbeat cycle.
            client(session).readTimeout(30, TimeUnit.SECONDS).build(),
        )

    private fun retrofit(
        baseUrl: String,
        session: SessionSource?,
        accountRequests: Boolean = false,
    ): Retrofit =
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(
                client(session)
                    // SMTP submission has a server-side 30-second deadline.
                    .readTimeout(if (accountRequests) 35 else 5, TimeUnit.SECONDS)
                    .callTimeout(if (accountRequests) 40 else 8, TimeUnit.SECONDS)
                    .build()
            )
            .addConverterFactory(GsonConverterFactory.create())
            .build()

    private fun client(session: SessionSource?): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val credentials = session?.credentials()
                val builder = chain.request().newBuilder()
                credentials?.let {
                    builder.header("Authorization", "Bearer " + it.token)
                    builder.header("X-Workspace-Id", it.workspaceId)
                }
                val response = chain.proceed(builder.build())
                val path = chain.request().url.encodedPath
                val publicAuthRoute =
                    path in
                        listOf(
                            "/auth/login",
                            "/auth/register",
                            "/auth/reset",
                            "/auth/reset/confirm",
                        )
                if (response.code == 401 && credentials != null && !publicAuthRoute) {
                    session?.invalidate(credentials.token)
                }
                response
            }
            .connectTimeout(3, TimeUnit.SECONDS)
}
