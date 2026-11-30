package com.swordfish.lemuroid.app.shared.savesync

import android.app.Activity
import android.content.Context
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.mobile.feature.settings.savesync.ActivateRomMActivity
import com.swordfish.lemuroid.common.kotlin.SharedPreferencesDelegates
import com.swordfish.lemuroid.ext.feature.savesync.SaveSyncManagerImpl
import com.swordfish.lemuroid.lib.library.CoreID
import com.swordfish.lemuroid.lib.preferences.SharedPreferencesHelper
import com.swordfish.lemuroid.lib.savesync.Provider
import com.swordfish.lemuroid.lib.savesync.SaveSyncManager
import com.swordfish.lemuroid.lib.savesync.romm.RomMSaveSyncManager
import javax.inject.Inject

/** Routes all the save-sync requests to the cloud provider currently selected in the settings. */
class SaveSyncManagerDelegate
    @Inject
    constructor(
        private val appContext: Context,
        private val googleDriveProvider: SaveSyncManagerImpl,
        private val romMProvider: RomMSaveSyncManager,
    ) : SaveSyncManager() {
        private val defaultProviderId = if (googleDriveProvider.isSupported()) PROVIDER_GOOGLE_DRIVE else PROVIDER_ROMM

        private var selectedProviderId: String by SharedPreferencesDelegates.StringDelegate(
            SharedPreferencesHelper.getSharedPreferences(appContext),
            appContext.getString(R.string.pref_key_save_sync_provider),
            defaultProviderId,
        )

        private fun getActiveProvider(): SaveSyncManager {
            return when (selectedProviderId) {
                PROVIDER_ROMM -> romMProvider
                else -> if (googleDriveProvider.isSupported()) googleDriveProvider else romMProvider
            }
        }

        override fun getProvider(): String = getActiveProvider().getProvider()

        override fun getSettingsActivity(): Class<out Activity>? {
            return when (getActiveProvider()) {
                romMProvider -> ActivateRomMActivity::class.java
                else -> googleDriveProvider.getSettingsActivity()
            }
        }

        override fun isSupported(): Boolean = getActiveProvider().isSupported()

        override fun isConfigured(): Boolean = getActiveProvider().isConfigured()

        override fun getLastSyncInfo(): String = getActiveProvider().getLastSyncInfo()

        override fun getConfigInfo(): String = getActiveProvider().getConfigInfo()

        override suspend fun sync(cores: Set<CoreID>) = getActiveProvider().sync(cores)

        override fun computeSavesSpace(): String = getActiveProvider().computeSavesSpace()

        override fun computeStatesSpace(core: CoreID): String = getActiveProvider().computeStatesSpace(core)

        override fun getAvailableProviders(): List<Provider> {
            val providers = mutableListOf<Provider>()
            if (googleDriveProvider.isSupported()) {
                providers.add(Provider(PROVIDER_GOOGLE_DRIVE, googleDriveProvider.getProvider()))
            }
            providers.add(Provider(PROVIDER_ROMM, romMProvider.getProvider()))
            return providers
        }

        companion object {
            const val PROVIDER_GOOGLE_DRIVE = "drive"
            const val PROVIDER_ROMM = "romm"
        }
    }
