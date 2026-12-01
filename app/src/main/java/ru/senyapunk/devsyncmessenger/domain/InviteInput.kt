// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.domain

import java.util.Locale

private val longInvite = Regex("[A-Za-z0-9_-]{43}")
private val shortInvite = Regex("[2-9A-HJ-NP-Za-hj-np-z]{4}[- ]?[2-9A-HJ-NP-Za-hj-np-z]{4}")

internal fun normalizeInviteCode(input: String): String? {
    val code = input.trim()
    if (longInvite.matches(code)) return code
    return code
        .takeIf(shortInvite::matches)
        ?.filterNot { it == '-' || it == ' ' }
        ?.uppercase(Locale.ROOT)
}
