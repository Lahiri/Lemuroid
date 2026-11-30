package com.swordfish.lemuroid.app.mobile.feature.settings.savesync

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.fredporciuncula.flow.preferences.FlowSharedPreferences
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.shared.library.PendingOperationsMonitor
import com.swordfish.lemuroid.lib.library.CoreID
import com.swordfish.lemuroid.lib.preferences.SharedPreferencesHelper
import com.swordfish.lemuroid.lib.savesync.Provider
import com.swordfish.lemuroid.lib.savesync.SaveSyncManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
        val coreNames: List<String> = emptyList(),
        val coreVisibleNames: List<String> = emptyList(),
        val provider: String = "",
        val settingsActivity: Class<out Activity>? = null,
        val providers: List<Provider> = emptyList(),
        val selectedProviderId: String = "",
    )

    private val flowSharedPreferences =
        FlowSharedPreferences(SharedPreferencesHelper.getSharedPreferences(application))

    private val selectedProviderIdPreference =
        flowSharedPreferences.getString(
            application.getString(R.string.pref_key_save_sync_provider),
            getDefaultProviderId(),
        )

    private val _uiState = MutableStateFlow(State())

    val uiState: StateFlow<State> = _uiState.asStateFlow()

    init {
        refresh()
    }

    /** Called whenever the user changes the cloud provider in the settings screen. */
    fun onProviderChanged() {
        refresh()
    }

    private fun refresh() {
        _uiState.value = buildState()
    }

    private fun getDefaultProviderId(): String {
        return saveSyncManager.getAvailableProviders().firstOrNull()?.id ?: ""
    }

    private fun buildState(): State {
        val providers = saveSyncManager.getAvailableProviders()
        val selectedProviderId = resolveProviderId(selectedProviderIdPreference.get(), providers)
        return State(
            isConfigured = saveSyncManager.isConfigured(),
            configInfo = saveSyncManager.getConfigInfo(),
            savesSpace = saveSyncManager.computeSavesSpace(),
            lastSyncInfo = saveSyncManager.getLastSyncInfo(),
            coreNames = computeCoreNames(),
            coreVisibleNames = computeCoreVisibleNames(),
            provider = saveSyncManager.getProvider(),
            settingsActivity = saveSyncManager.getSettingsActivity(),
            providers = providers,
            selectedProviderId = selectedProviderId,
        )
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
