package com.swordfish.lemuroid.app.shared.librarysync

import android.content.Context
import android.content.SharedPreferences
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.lib.injection.PerApp
import com.swordfish.lemuroid.lib.library.romm.RomMLibrarySyncer
import com.swordfish.lemuroid.lib.preferences.SharedPreferencesHelper
import com.swordfish.lemuroid.lib.savesync.SaveSyncManager
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.savesync.romm.RomMSaveSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Watches the library sync settings on behalf of both the mobile and the TV settings, which write
 * to the same shared preferences. The virtual RomM entries are views of the server library: they
 * are removed when the sync is disabled, and a first sync runs right when it is enabled, so the
 * user does not have to trigger it manually. Local games are never touched.
 */
@PerApp
class RomMLibrarySyncWatcher @Inject constructor(
    private val appContext: Context,
    private val romMConfig: RomMConfig,
    private val saveSyncManager: SaveSyncManager,
    private val romMLibrarySyncer: RomMLibrarySyncer,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun register() {
        val preferences = SharedPreferencesHelper.getSharedPreferences(appContext)

        preferences.registerOnSharedPreferenceChangeListener(this)
        // Check off the main thread: configured users may need to open the Android keystore.
        removeRemoteGames()
    }

    fun removeRemoteGames() {
        coroutineScope.launch {
            val preferences = SharedPreferencesHelper.getSharedPreferences(appContext)
            romMLibrarySyncer.removeRemoteGames { !isLibrarySyncActive(preferences) }
        }
    }

    override fun onSharedPreferenceChanged(
        preferences: SharedPreferences,
        key: String?,
    ) {
        val librarySyncKey = appContext.getString(R.string.pref_key_romm_library_sync_enable)
        val providerKey = appContext.getString(R.string.pref_key_save_sync_provider)

        when (key) {
            librarySyncKey ->
                if (preferences.getBoolean(librarySyncKey, false)) {
                    RomMLibrarySyncWork.enqueueManualWork(appContext)
                } else {
                    removeRemoteGames()
                }
            providerKey ->
                if (saveSyncManager.getProvider() != RomMSaveSyncManager.PROVIDER_NAME) {
                    removeRemoteGames()
                }
        }
    }

    private fun isLibrarySyncActive(preferences: SharedPreferences): Boolean {
        val librarySyncKey = appContext.getString(R.string.pref_key_romm_library_sync_enable)
        return romMConfig.isConfigured() &&
            saveSyncManager.getProvider() == RomMSaveSyncManager.PROVIDER_NAME &&
            preferences.getBoolean(librarySyncKey, false)
    }
}
