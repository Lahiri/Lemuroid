package com.swordfish.lemuroid.lib.savesync.romm

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.swordfish.lemuroid.lib.R
import timber.log.Timber
import java.io.File

/**
 * Holds the RomM server configuration. The API token is the only secret: it is stored encrypted at
 * rest. Everything else (the server url and the sync timestamps, which are not secrets) lives in a
 * plain preferences file, so [isConfigured] never touches the keystore for users without a server.
 *
 * Both files are excluded from backups, so the credentials never leave the device.
 */
class RomMConfig(private val appContext: Context) {
    private val plainPreferences: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
    }

    private val securePreferences: SharedPreferences by lazy { createSharedPreferences() }

    /**
     * Users who paired before the plain/secure split keep the url in the encrypted file: opening
     * the secure file moves it to the plain one. For everyone else this never touches the
     * keystore, so [isConfigured] stays cheap for users without a server.
     */
    fun getServerUrl(): String {
        val key = appContext.getString(R.string.pref_key_romm_server_url)
        val url = plainPreferences.getString(key, "") ?: ""
        if (url.isNotEmpty() || !secureFileExists()) return url
        securePreferences.getString(key, null) // Triggers the one-time migration.
        return plainPreferences.getString(key, "") ?: ""
    }

    fun getApiToken(): String =
        securePreferences.getString(appContext.getString(R.string.pref_key_romm_api_token), "") ?: ""

    /** Cheap check for users without a server: the keystore is only opened when a url is set. */
    fun isConfigured(): Boolean = getServerUrl().isNotEmpty() && getApiToken().isNotEmpty()

    fun saveConfig(
        serverUrl: String,
        apiToken: String,
    ) {
        plainPreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_server_url), normalizeServerUrl(serverUrl))
            .apply()
        securePreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_api_token), apiToken.trim())
            .apply()
    }

    fun clearConfig() {
        plainPreferences
            .edit()
            .remove(appContext.getString(R.string.pref_key_romm_server_url))
            .remove(appContext.getString(R.string.pref_key_romm_last_sync))
            .remove(appContext.getString(R.string.pref_key_romm_last_library_sync))
            .remove(appContext.getString(R.string.pref_key_romm_last_library_sync_error))
            .apply()
        securePreferences
            .edit()
            .remove(appContext.getString(R.string.pref_key_romm_api_token))
            .apply()
    }

    fun getLastSyncTimestamp(): Long =
        plainPreferences.getLong(appContext.getString(R.string.pref_key_romm_last_sync), 0)

    fun setLastSyncTimestamp(timestamp: Long) {
        plainPreferences
            .edit()
            .putLong(appContext.getString(R.string.pref_key_romm_last_sync), timestamp)
            .apply()
    }

    fun getLastLibrarySyncTimestamp(): Long =
        plainPreferences.getLong(appContext.getString(R.string.pref_key_romm_last_library_sync), 0)

    fun setLastLibrarySyncTimestamp(timestamp: Long) {
        plainPreferences
            .edit()
            .putLong(appContext.getString(R.string.pref_key_romm_last_library_sync), timestamp)
            .apply()
    }

    fun getLastLibrarySyncError(): String =
        plainPreferences.getString(appContext.getString(R.string.pref_key_romm_last_library_sync_error), "") ?: ""

    fun setLastLibrarySyncError(error: String?) {
        plainPreferences
            .edit()
            .putString(appContext.getString(R.string.pref_key_romm_last_library_sync_error), error.orEmpty())
            .apply()
    }

    private fun createSharedPreferences(): SharedPreferences {
        val secure =
            runCatching { createEncryptedSharedPreferences() }
                .onFailure { Timber.e(it, "RomM: encrypted preferences unavailable.") }
                .getOrNull()

        // In the unlikely case the keystore is broken we fall back to a plain file, rather than
        // making the whole sync feature unusable.
        if (secure == null) {
            return appContext.getSharedPreferences(SECURE_PREFS_FILE, Context.MODE_PRIVATE)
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
     * One-time migration of the previous layouts, so that users who already paired their server are
     * not logged out. The token moves to (or stays in) the encrypted file, everything else moves
     * to the plain one. In the layouts before the split, the plaintext token lived in this very
     * same plain file.
     */
    private fun migrateLegacyConfig(secure: SharedPreferences) {
        val tokenKey = appContext.getString(R.string.pref_key_romm_api_token)
        val token = plainPreferences.getString(tokenKey, null)
        if (token != null) {
            secure.edit().putString(tokenKey, token).apply()
            plainPreferences.edit().remove(tokenKey).apply()
        }

        val url =
            plainPreferences.getString(appContext.getString(R.string.pref_key_romm_server_url), null)
                ?: secure.getString(appContext.getString(R.string.pref_key_romm_server_url), null)
        if (url != null) {
            plainPreferences.edit().putString(appContext.getString(R.string.pref_key_romm_server_url), url).apply()
        }

        // Timestamps and errors are not secrets: they are moved to the plain file, which can be
        // read without touching the keystore.
        listOf(
            R.string.pref_key_romm_last_sync,
            R.string.pref_key_romm_last_library_sync,
            R.string.pref_key_romm_last_library_sync_error,
        ).forEach { resId ->
            val key = appContext.getString(resId)
            val value = plainPreferences.all[key] ?: secure.all[key]
            if (value != null) {
                when (value) {
                    is String -> plainPreferences.edit().putString(key, value).apply()
                    is Long -> plainPreferences.edit().putLong(key, value).apply()
                }
                secure.edit().remove(key).apply()
            }
        }

        secure.edit().remove(appContext.getString(R.string.pref_key_romm_server_url)).apply()
    }

    private fun secureFileExists(): Boolean =
        File(appContext.applicationInfo.dataDir, "shared_prefs/$SECURE_PREFS_FILE.xml").exists()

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
