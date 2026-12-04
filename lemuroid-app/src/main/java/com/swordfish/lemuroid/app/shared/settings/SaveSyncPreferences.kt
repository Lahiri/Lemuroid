package com.swordfish.lemuroid.app.shared.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreference
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.shared.librarysync.RomMLibrarySyncWork
import com.swordfish.lemuroid.app.shared.savesync.SaveSyncWork
import com.swordfish.lemuroid.lib.library.CoreID
import com.swordfish.lemuroid.lib.library.GameSystem
import com.swordfish.lemuroid.lib.savesync.SaveSyncManager
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.savesync.romm.RomMSaveSyncManager
import java.text.SimpleDateFormat

class SaveSyncPreferences(
    private val saveSyncManager: SaveSyncManager,
    private val romMConfig: RomMConfig,
) {
    fun addSaveSyncPreferences(preferenceScreen: PreferenceScreen) {
        val context = preferenceScreen.context

        ListPreference(context).apply {
            key = keyProvider(context)
            preferenceScreen.addPreference(this)
        }

        Preference(context).apply {
            key = keyConfigure(context)
            preferenceScreen.addPreference(this)
        }

        SwitchPreference(context).apply {
            key = keySyncEnabled(context)
            preferenceScreen.addPreference(this)
        }

        MultiSelectListPreference(context).apply {
            key = keySyncCores(context)
            preferenceScreen.addPreference(this)
        }

        SwitchPreference(context).apply {
            key = keyAutoSync(context)
            preferenceScreen.addPreference(this)
        }

        Preference(context).apply {
            key = keyForceSync(context)
            preferenceScreen.addPreference(this)
        }

        SwitchPreference(context).apply {
            key = keyLibrarySyncEnabled(context)
            preferenceScreen.addPreference(this)
        }

        MultiSelectListPreference(context).apply {
            key = keyLibrarySyncSystems(context)
            preferenceScreen.addPreference(this)
        }

        Preference(context).apply {
            key = keyLibrarySyncRefresh(context)
            preferenceScreen.addPreference(this)
        }

        updatePreferences(preferenceScreen, false)
    }

    fun updatePreferences(
        preferenceScreen: PreferenceScreen,
        syncInProgress: Boolean,
    ) {
        val context = preferenceScreen.context

        val providers = saveSyncManager.getAvailableProviders()

        preferenceScreen.findPreference<ListPreference>(keyProvider(context))?.apply {
            title = context.getString(R.string.settings_save_sync_provider)
            entries = providers.map { it.displayName }.toTypedArray()
            entryValues = providers.map { it.id }.toTypedArray()
            isEnabled = !syncInProgress
            isVisible = providers.size > 1
            isIconSpaceReserved = false
            setOnPreferenceChangeListener { preference, newValue ->
                // The listener runs before the value is persisted, so it's stored here to refresh the screen.
                (preference as ListPreference).value = newValue as String
                updatePreferences(preferenceScreen, syncInProgress)
                false
            }
        }

        preferenceScreen.findPreference<Preference>(keyConfigure(context))?.apply {
            title =
                context.getString(
                    R.string.settings_save_sync_configure,
                    saveSyncManager.getProvider(),
                )
            isIconSpaceReserved = false
            isEnabled = !syncInProgress
            summary = saveSyncManager.getConfigInfo()
        }

        preferenceScreen.findPreference<Preference>(keySyncEnabled(context))?.apply {
            title = context.getString(R.string.settings_save_sync_include_saves)
            summary =
                context.getString(
                    R.string.settings_save_sync_include_saves_description,
                    saveSyncManager.computeSavesSpace(),
                )
            isEnabled = saveSyncManager.isConfigured() && !syncInProgress
            isIconSpaceReserved = false
        }

        preferenceScreen.findPreference<Preference>(keyAutoSync(context))?.apply {
            title = context.getString(R.string.settings_save_sync_enable_auto)
            isEnabled = saveSyncManager.isConfigured() && !syncInProgress
            summary = context.getString(R.string.settings_save_sync_enable_auto_description)
            dependency = keySyncEnabled(context)
            isIconSpaceReserved = false
        }

        preferenceScreen.findPreference<Preference>(keyForceSync(context))?.apply {
            title = context.getString(R.string.settings_save_sync_refresh)
            isEnabled = saveSyncManager.isConfigured() && !syncInProgress
            summary =
                context.getString(
                    R.string.settings_save_sync_refresh_description,
                    saveSyncManager.getLastSyncInfo(),
                )
            dependency = keySyncEnabled(context)
            isIconSpaceReserved = false
        }

        preferenceScreen.findPreference<MultiSelectListPreference>(keySyncCores(context))?.apply {
            title = context.getString(R.string.settings_save_sync_include_states)
            summary = context.getString(R.string.settings_save_sync_include_states_description)
            dependency = keySyncEnabled(context)
            isEnabled = saveSyncManager.isConfigured() && !syncInProgress
            entries =
                CoreID.values()
                    .map { saveSyncManager.getDisplayNameForCore(context, it) }
                    .toTypedArray()
            entryValues = CoreID.values().map { it.coreName }.toTypedArray()
            isIconSpaceReserved = false
        }

        // The RomM library sync is only meaningful with the RomM provider.
        val isRomMProvider = saveSyncManager.getProvider() == RomMSaveSyncManager.PROVIDER_NAME

        preferenceScreen.findPreference<SwitchPreference>(keyLibrarySyncEnabled(context))?.apply {
            title = context.getString(R.string.settings_romm_library_sync_enable)
            summary = context.getString(R.string.settings_romm_library_sync_enable_description)
            isVisible = isRomMProvider
            isEnabled = !syncInProgress
            isIconSpaceReserved = false
        }

        preferenceScreen.findPreference<MultiSelectListPreference>(keyLibrarySyncSystems(context))?.apply {
            title = context.getString(R.string.settings_romm_library_sync_systems)
            summary = context.getString(R.string.settings_romm_library_sync_systems_description)
            isVisible = isRomMProvider
            dependency = keyLibrarySyncEnabled(context)
            isEnabled = !syncInProgress
            entries = GameSystem.all().map { context.getString(it.titleResId) }.toTypedArray()
            entryValues = GameSystem.all().map { it.id.dbname }.toTypedArray()
            isIconSpaceReserved = false
        }

        preferenceScreen.findPreference<Preference>(keyLibrarySyncRefresh(context))?.apply {
            title = context.getString(R.string.settings_romm_library_sync_refresh)
            isVisible = isRomMProvider
            dependency = keyLibrarySyncEnabled(context)
            isEnabled = !syncInProgress
            summary =
                context.getString(
                    R.string.settings_romm_library_sync_refresh_description,
                    computeLibrarySyncInfo(context),
                )
            isIconSpaceReserved = false
        }
    }

    fun onPreferenceTreeClick(
        activity: Activity?,
        preference: Preference,
    ): Boolean {
        val context = preference.context
        return when (preference.key) {
            keyConfigure(context) -> {
                handleSaveSyncConfigure(activity)
                true
            }
            keyForceSync(context) -> {
                handleSaveSyncRefresh(context)
                true
            }
            keyLibrarySyncRefresh(context) -> {
                handleLibrarySyncRefresh(context)
                true
            }
            else -> false
        }
    }

    private fun keySyncEnabled(context: Context) = context.getString(R.string.pref_key_save_sync_enable)

    private fun keyProvider(context: Context) = context.getString(R.string.pref_key_save_sync_provider)

    private fun keyForceSync(context: Context) = context.getString(R.string.pref_key_save_sync_force_refresh)

    private fun keyConfigure(context: Context) = context.getString(R.string.pref_key_save_sync_configure)

    private fun keyAutoSync(context: Context) = context.getString(R.string.pref_key_save_sync_auto)

    private fun keySyncCores(context: Context) = context.getString(R.string.pref_key_save_sync_cores)

    private fun keyLibrarySyncEnabled(context: Context) = context.getString(R.string.pref_key_romm_library_sync_enable)

    private fun keyLibrarySyncSystems(context: Context) = context.getString(R.string.pref_key_romm_library_sync_systems)

    private fun keyLibrarySyncRefresh(context: Context) = context.getString(R.string.pref_key_romm_library_sync_refresh)

    private fun handleSaveSyncConfigure(activity: Activity?) {
        activity?.startActivity(
            Intent(activity, saveSyncManager.getSettingsActivity()),
        )
    }

    private fun handleSaveSyncRefresh(context: Context) {
        SaveSyncWork.enqueueManualWork(context.applicationContext)
    }

    private fun handleLibrarySyncRefresh(context: Context) {
        RomMLibrarySyncWork.enqueueManualWork(context.applicationContext)
    }

    private fun computeLibrarySyncInfo(context: Context): String {
        val error = romMConfig.getLastLibrarySyncError()
        if (error.isNotEmpty()) {
            return context.getString(R.string.romm_library_sync_last_failed, error)
        }
        val timestamp = romMConfig.getLastLibrarySyncTimestamp()
        val dateString =
            if (timestamp > 0) {
                SimpleDateFormat.getDateTimeInstance().format(timestamp)
            } else {
                "-"
            }
        return context.getString(R.string.romm_library_sync_last_completed, dateString)
    }
}
