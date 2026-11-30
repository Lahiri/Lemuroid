package com.swordfish.lemuroid.lib.savesync.romm

import android.content.Context
import com.swordfish.lemuroid.lib.R

/** Holds the RomM server configuration (base URL and Client API Token). */
class RomMConfig(private val appContext: Context) {
    // The credentials are stored in a dedicated preferences file which is excluded from
    // backups, so that they never leave the device.
    private val sharedPreferences = appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    fun getServerUrl(): String =
        sharedPreferences.getString(appContext.getString(R.string.pref_key_romm_server_url), "") ?: ""

    fun getApiToken(): String =
        sharedPreferences.getString(appContext.getString(R.string.pref_key_romm_api_token), "") ?: ""

    fun isConfigured(): Boolean = getServerUrl().isNotEmpty() && getApiToken().isNotEmpty()

    fun saveConfig(
        serverUrl: String,
        apiToken: String,
    ) {
        sharedPreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_server_url), normalizeServerUrl(serverUrl))
            .putString(appContext.getString(R.string.pref_key_romm_api_token), apiToken.trim())
            .apply()
    }

    fun clearConfig() {
        sharedPreferences
            .edit()
            .remove(appContext.getString(R.string.pref_key_romm_server_url))
            .remove(appContext.getString(R.string.pref_key_romm_api_token))
            .remove(appContext.getString(R.string.pref_key_romm_last_sync))
            .apply()
    }

    fun getLastSyncTimestamp(): Long =
        sharedPreferences.getLong(
            appContext.getString(R.string.pref_key_romm_last_sync),
            0,
        )

    fun setLastSyncTimestamp(timestamp: Long) {
        sharedPreferences
            .edit()
            .putLong(appContext.getString(R.string.pref_key_romm_last_sync), timestamp)
            .apply()
    }

    companion object {
        private const val PREFS_FILE = "romm_config"

        /** Normalizes user input into an API base URL: adds the scheme and a single trailing slash. */
        fun normalizeServerUrl(url: String): String {
            var result = url.trim()
            if (result.isNotEmpty() && !result.startsWith("http://") && !result.startsWith("https://")) {
                result = "https://$result"
            }
            while (result.endsWith("/")) {
                result = result.dropLast(1)
            }
            return "$result/"
        }
    }
}
