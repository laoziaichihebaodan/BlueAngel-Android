package com.bluebank.blueangel.data.preferences

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.bluebank.blueangel.ble.sel.UserSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Small app-level preferences that are not stored on the glasses. */
@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var introSeen: Boolean
        get() = prefs.getBoolean(KEY_INTRO_SEEN, false)
        set(value) = prefs.edit().putBoolean(KEY_INTRO_SEEN, value).apply()

    var notificationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATIONS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFICATIONS_ENABLED, value).apply()

    var lastSuccessfulSyncAt: Long
        get() = prefs.getLong(KEY_LAST_SYNC_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_SYNC_AT, value).apply()

    /**
     * Locally stored user/sensor settings.
     *
     * The current firmware keeps these in its own NVS user_settings record but
     * exposes no SEL command to read or write them, so the app persists them
     * locally until the firmware adds a settings command.
     */
    var userSettings: UserSettings
        get() = prefs.getString(KEY_USER_SETTINGS, null)
            ?.let { runCatching { UserSettings.decode(Base64.decode(it, Base64.DEFAULT)) }.getOrNull() }
            ?: UserSettings()
        set(value) = prefs.edit()
            .putString(KEY_USER_SETTINGS, Base64.encodeToString(value.encode(), Base64.DEFAULT))
            .apply()

    companion object {
        private const val PREFS_NAME = "app_preferences"
        private const val KEY_INTRO_SEEN = "intro_seen"
        private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
        private const val KEY_LAST_SYNC_AT = "last_successful_sync_at"
        private const val KEY_USER_SETTINGS = "user_settings"
    }
}
