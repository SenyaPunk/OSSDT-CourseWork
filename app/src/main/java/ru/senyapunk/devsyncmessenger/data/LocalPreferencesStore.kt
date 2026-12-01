// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data

import android.content.Context
import androidx.core.content.edit
import ru.senyapunk.devsyncmessenger.domain.LocalPreferences
import ru.senyapunk.devsyncmessenger.domain.PreferencesStore

/** Device preferences only. Never stores a password or pretends to be a server account. */
class LocalPreferencesStore(context: Context, name: String = "workspace_preferences") :
    PreferencesStore {
    private val preferences =
        context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun read() =
        LocalPreferences(
            name = preferences.getString("name", null) ?: "Arseniy Kubinskiy",
            handle = preferences.getString("handle", null) ?: "arseniy",
            status = preferences.getString("status", null) ?: "Online",
            compact = preferences.getBoolean("compact", false),
            notifications = preferences.getBoolean("notifications", true),
        )

    override fun write(value: LocalPreferences) {
        // apply serializes small non-sensitive preferences; no disk I/O on the Compose path.
        preferences.edit {
            putString("name", value.name)
            putString("handle", value.handle)
            putString("status", value.status)
            putBoolean("compact", value.compact)
            putBoolean("notifications", value.notifications)
        }
    }
}
