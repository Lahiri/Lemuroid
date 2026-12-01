package com.swordfish.lemuroid.app.mobile.feature.settings.savesync

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.shared.library.PendingOperationsMonitor
import com.swordfish.lemuroid.lib.library.CoreID
import com.swordfish.lemuroid.lib.preferences.SharedPreferencesHelper
import com.swordfish.lemuroid.lib.savesync.Provider
import com.swordfish.lemuroid.lib.savesync.SaveSyncManager
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat

class SaveSyncSettingsViewModel(
    private val application: Application,
    private val saveSyncManager: SaveSyncManager,
) : ViewModel() {
    class Factory(
        private val application: Application,
        private val saveSyncManager: SaveSyncManager,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SaveSyncSettingsViewModel(application, saveSyncManager) as T
        }
    }

    val saveSyncInProgress = PendingOperationsMonitor(getContext()).anySaveOperationInProgress()

    data class State(
        val isConfigured: Boolean = false,
        val configInfo: String = "",
        val savesSpace: String = "",
        val lastSyncInfo: String = "",
        val librarySyncInfo: String = "",
        val coreNames: List<String> = emptyList(),
        val coreVisibleNames: List<String> = emptyList(),
        val provider: String = "",
        val settingsActivity: Class<out Activity>? = null,
        val providers: List<Provider> = emptyList(),
        val selectedProviderId: String = "",
    )

    private val sharedPreferences = SharedPreferencesHelper.getSharedPreferences(application)

    private val providerPreferenceKey = application.getString(R.string.pref_key_save_sync_provider)

    private val _uiState = MutableStateFlow(State())

    val uiState: StateFlow<State> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun onProviderSelected(providerId: String) {
        // Persisted here as well, so that the state is rebuilt with the new provider right away.
        sharedPreferences.edit().putString(providerPreferenceKey, providerId).apply()
        refresh()
    }

    /** Rebuilds the state, e.g. when coming back from the provider configuration screen. */
    fun refresh() {
        _uiState.value = buildState()
    }

    private fun buildState(): State {
        val providers = saveSyncManager.getAvailableProviders()
        val selectedProviderId =
            resolveProviderId(sharedPreferences.getString(providerPreferenceKey, null), providers)
        return State(
            isConfigured = saveSyncManager.isConfigured(),
            configInfo = saveSyncManager.getConfigInfo(),
            savesSpace = saveSyncManager.computeSavesSpace(),
            lastSyncInfo = saveSyncManager.getLastSyncInfo(),
            librarySyncInfo = computeLibrarySyncInfo(),
            coreNames = computeCoreNames(),
            coreVisibleNames = computeCoreVisibleNames(),
            provider = saveSyncManager.getProvider(),
            settingsActivity = saveSyncManager.getSettingsActivity(),
            providers = providers,
            selectedProviderId = selectedProviderId,
        )
    }

    private fun computeLibrarySyncInfo(): String {
        val romMConfig = RomMConfig(application)
        val error = romMConfig.getLastLibrarySyncError()
        if (error.isNotEmpty()) {
            return application.getString(R.string.romm_library_sync_last_failed, error)
        }
        val timestamp = romMConfig.getLastLibrarySyncTimestamp()
        val dateString =
            if (timestamp > 0) {
                SimpleDateFormat.getDateTimeInstance().format(timestamp)
            } else {
                "-"
            }
        return application.getString(R.string.romm_library_sync_last_completed, dateString)
    }

    private fun resolveProviderId(
        providerId: String?,
        providers: List<Provider>,
    ): String {
        return providers.firstOrNull { it.id == providerId }?.id
            ?: providers.firstOrNull()?.id
            ?: ""
    }

    private fun computeCoreNames(): List<String> {
        return CoreID.values().map { it.coreName }
    }

    private fun computeCoreVisibleNames(): List<String> {
        val context = getContext()
        return CoreID.values().map { saveSyncManager.getDisplayNameForCore(context, it) }
    }

    private fun getContext(): Context {
        return application.applicationContext
    }
}
