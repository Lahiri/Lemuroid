package com.swordfish.lemuroid.app.shared.librarysync

import android.content.Context
import android.content.SharedPreferences
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.lib.injection.PerApp
import com.swordfish.lemuroid.lib.library.romm.RomMLibrarySyncer
import com.swordfish.lemuroid.lib.preferences.SharedPreferencesHelper
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.savesync.romm.RomMSaveSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Removes the virtual RomM entries when the library sync is disabled or the RomM provider is no
 * longer selected: they are views of the server library and meaningless on their own. Both the
 * mobile and the TV settings write to the same shared preferences, so a single listener covers
 * them. Local games are never touched.
 */
@PerApp
class RomMLibrarySyncCleanup @Inject constructor(
    private val appContext: Context,
    private val romMLibrarySyncer: RomMLibrarySyncer,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun register() {
        val preferences = SharedPreferencesHelper.getSharedPreferences(appContext)

        // Self-healing: covers states left behind before this cleanup was introduced, or while
        // the app was not running.
        if (!isLibrarySyncActive(preferences)) {
            removeRemoteGames()
        }

        preferences.registerOnSharedPreferenceChangeListener(this)
    }

    fun removeRemoteGames() {
        coroutineScope.launch { romMLibrarySyncer.removeRemoteGames() }
    }

    override fun onSharedPreferenceChanged(
        preferences: SharedPreferences,
        key: String?,
    ) {
        val librarySyncKey = appContext.getString(R.string.pref_key_romm_library_sync_enable)
        val providerKey = appContext.getString(R.string.pref_key_save_sync_provider)

        when (key) {
            librarySyncKey ->
                if (!preferences.getBoolean(librarySyncKey, false)) {
                    removeRemoteGames()
                }
            providerKey ->
                if (preferences.getString(providerKey, "") != RomMSaveSyncManager.PROVIDER_NAME) {
                    removeRemoteGames()
                }
        }
    }

    private fun isLibrarySyncActive(preferences: SharedPreferences): Boolean {
        val librarySyncKey = appContext.getString(R.string.pref_key_romm_library_sync_enable)
        val providerKey = appContext.getString(R.string.pref_key_save_sync_provider)
        return RomMConfig(appContext).isConfigured() &&
            preferences.getString(providerKey, "") == RomMSaveSyncManager.PROVIDER_NAME &&
            preferences.getBoolean(librarySyncKey, false)
    }
}
