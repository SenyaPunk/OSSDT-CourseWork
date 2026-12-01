// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject
import ru.senyapunk.devsyncmessenger.domain.AccountRepository

/** The disposable script on port 3001 is the only server exposing this test mailbox. */
internal fun fixtureEmailCode(email: String): String {
    val connection =
        URL("http://10.0.2.2:3001/__test__/mail?email=" + URLEncoder.encode(email, "UTF-8"))
            .openConnection() as HttpURLConnection
    connection.connectTimeout = 3000
    connection.readTimeout = 5000
    try {
        return connection.inputStream
            .bufferedReader()
            .use { JSONObject(it.readText()).getString("code") }
            .also { check(it.matches(Regex("[0-9]{6}"))) }
    } finally {
        connection.disconnect()
    }
}

internal suspend fun verifyFixtureAccount(accounts: AccountRepository) {
    accounts.requestVerification()
    accounts.verify(fixtureEmailCode(accounts.account.value!!.user.email))
}
