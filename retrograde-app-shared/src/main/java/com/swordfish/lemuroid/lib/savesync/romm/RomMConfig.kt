package com.swordfish.lemuroid.lib.savesync.romm

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.swordfish.lemuroid.lib.R
import timber.log.Timber

/** Holds the RomM server configuration (base URL and Client API Token). */
class RomMConfig(private val appContext: Context) {
    // The credentials are stored in a dedicated preferences file which is excluded from backups, so
    // that they never leave the device. The API token is additionally encrypted at rest.
    private val sharedPreferences: SharedPreferences by lazy { createSharedPreferences() }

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
            .remove(appContext.getString(R.string.pref_key_romm_last_library_sync))
            .remove(appContext.getString(R.string.pref_key_romm_last_library_sync_error))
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

    fun getLastLibrarySyncTimestamp(): Long =
        sharedPreferences.getLong(
            appContext.getString(R.string.pref_key_romm_last_library_sync),
            0,
        )

    fun setLastLibrarySyncTimestamp(timestamp: Long) {
        sharedPreferences
            .edit()
            .putLong(appContext.getString(R.string.pref_key_romm_last_library_sync), timestamp)
            .apply()
    }

    fun getLastLibrarySyncError(): String =
        sharedPreferences.getString(appContext.getString(R.string.pref_key_romm_last_library_sync_error), "") ?: ""

    fun setLastLibrarySyncError(error: String?) {
        sharedPreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_last_library_sync_error), error.orEmpty())
            .apply()
    }

    private fun createSharedPreferences(): SharedPreferences {
        val secure =
            runCatching { createEncryptedSharedPreferences() }
                .onFailure { Timber.e(it, "RomM: encrypted preferences unavailable.") }
                .getOrNull()

        // In the unlikely case the keystore is broken we fall back to the legacy plain file, rather
        // than making the whole sync feature unusable.
        if (secure == null) {
            return appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        }

        migrateLegacyConfig(secure)
        return secure
    }

    private fun createEncryptedSharedPreferences(): SharedPreferences {
        val masterKey =
            MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
        return EncryptedSharedPreferences.create(
            appContext,
            SECURE_PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    /**
     * One-time migration of the previously unencrypted configuration, so that users who already
     * paired their server are not logged out.
     */
    private fun migrateLegacyConfig(secure: SharedPreferences) {
        val legacy = appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        if (legacy.all.isEmpty()) return

        val editor = secure.edit()
        legacy.all.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Long -> editor.putLong(key, value)
            }
        }
        editor.apply()
        legacy.edit().clear().apply()
    }

    companion object {
        private const val PREFS_FILE = "romm_config"
        private const val SECURE_PREFS_FILE = "romm_config_secure"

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
