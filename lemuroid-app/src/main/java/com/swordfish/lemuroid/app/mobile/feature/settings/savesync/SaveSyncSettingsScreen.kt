package com.swordfish.lemuroid.app.mobile.feature.settings.savesync

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.shared.librarysync.RomMLibrarySyncWork
import com.swordfish.lemuroid.app.shared.savesync.SaveSyncWork
import com.swordfish.lemuroid.app.utils.android.settings.LemuroidCardSettingsGroup
import com.swordfish.lemuroid.app.utils.android.settings.LemuroidSettingsList
import com.swordfish.lemuroid.app.utils.android.settings.LemuroidSettingsListMultiSelect
import com.swordfish.lemuroid.app.utils.android.settings.LemuroidSettingsMenuLink
import com.swordfish.lemuroid.app.utils.android.settings.LemuroidSettingsPage
import com.swordfish.lemuroid.app.utils.android.settings.LemuroidSettingsSwitch
import com.swordfish.lemuroid.app.utils.android.settings.booleanPreferenceState
import com.swordfish.lemuroid.app.utils.android.settings.indexPreferenceState
import com.swordfish.lemuroid.app.utils.android.settings.stringsSetPreferenceState
import com.swordfish.lemuroid.lib.library.GameSystem
import com.swordfish.lemuroid.lib.savesync.romm.RomMSaveSyncManager

@Composable
fun SaveSyncSettingsScreen(
    modifier: Modifier = Modifier,
    viewModel: SaveSyncSettingsViewModel,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // The provider configuration happens in a separate activity, so the state is refreshed when coming back.
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val saveSyncState =
        viewModel.uiState
            .collectAsState()
            .value

    val isSyncInProgress =
        viewModel.saveSyncInProgress
            .collectAsState(true)
            .value

    LemuroidSettingsPage(modifier = modifier.fillMaxSize()) {
        LemuroidCardSettingsGroup {
            if (saveSyncState.providers.size > 1) {
                LemuroidSettingsList(
                    state =
                        indexPreferenceState(
                            stringResource(R.string.pref_key_save_sync_provider),
                            saveSyncState.selectedProviderId,
                            saveSyncState.providers.map { it.id },
                        ),
                    items = saveSyncState.providers.map { it.displayName },
                    title = { Text(text = stringResource(id = R.string.settings_save_sync_provider)) },
                    enabled = !isSyncInProgress,
                    onItemSelected = { index, _ -> viewModel.onProviderSelected(saveSyncState.providers[index].id) },
                )
            }
            LemuroidSettingsMenuLink(
                title = {
                    Text(
                        text =
                            stringResource(
                                id = R.string.settings_save_sync_configure,
                                saveSyncState.provider,
                            ),
                    )
                },
                subtitle = { Text(text = saveSyncState.configInfo) },
                enabled = !isSyncInProgress,
                onClick = { context.startActivity(Intent(context, saveSyncState.settingsActivity)) },
            )
            LemuroidSettingsSwitch(
                state = booleanPreferenceState(R.string.pref_key_save_sync_enable, default = false),
                title = { Text(text = stringResource(id = R.string.settings_save_sync_include_saves)) },
                subtitle = {
                    Text(
                        text =
                            stringResource(
                                id = R.string.settings_save_sync_include_saves_description,
                                saveSyncState.savesSpace,
                            ),
                    )
                },
                enabled = saveSyncState.isConfigured && !isSyncInProgress,
            )
            LemuroidSettingsListMultiSelect(
                state =
                    stringsSetPreferenceState(
                        stringResource(R.string.pref_key_save_sync_cores),
                        emptySet(),
                    ),
                title = { Text(text = stringResource(id = R.string.settings_save_sync_include_states)) },
                subtitle = { Text(text = stringResource(id = R.string.settings_save_sync_include_states_description)) },
                entryValues = saveSyncState.coreNames,
                entries = saveSyncState.coreVisibleNames,
                enabled = saveSyncState.isConfigured && !isSyncInProgress,
                confirmButton = stringResource(id = R.string.ok),
            )
            LemuroidSettingsSwitch(
                state = booleanPreferenceState(R.string.pref_key_save_sync_auto, default = false),
                title = { Text(text = stringResource(id = R.string.settings_save_sync_enable_auto)) },
                subtitle = { Text(text = stringResource(id = R.string.settings_save_sync_enable_auto_description)) },
                enabled = saveSyncState.isConfigured && !isSyncInProgress,
            )
            LemuroidSettingsMenuLink(
                title = { Text(text = stringResource(id = R.string.settings_save_sync_refresh)) },
                subtitle = {
                    Text(
                        text =
                            stringResource(
                                id = R.string.settings_save_sync_refresh_description,
                                saveSyncState.lastSyncInfo,
                            ),
                    )
                },
                enabled = saveSyncState.isConfigured && !isSyncInProgress,
                onClick = { SaveSyncWork.enqueueManualWork(context) },
            )
        }

        if (saveSyncState.isConfigured && saveSyncState.provider == RomMSaveSyncManager.PROVIDER_NAME) {
            LemuroidCardSettingsGroup {
                val librarySyncEnabled =
                    booleanPreferenceState(R.string.pref_key_romm_library_sync_enable, default = false)
                LemuroidSettingsSwitch(
                    state = librarySyncEnabled,
                    title = { Text(text = stringResource(id = R.string.settings_romm_library_sync_enable)) },
                    subtitle = {
                        Text(text = stringResource(id = R.string.settings_romm_library_sync_enable_description))
                    },
                    enabled = !isSyncInProgress,
                )
                val systems = GameSystem.all()
                LemuroidSettingsListMultiSelect(
                    state =
                        stringsSetPreferenceState(
                            stringResource(R.string.pref_key_romm_library_sync_systems),
                            emptySet(),
                        ),
                    title = { Text(text = stringResource(id = R.string.settings_romm_library_sync_systems)) },
                    subtitle = {
                        Text(text = stringResource(id = R.string.settings_romm_library_sync_systems_description))
                    },
                    entryValues = systems.map { it.id.dbname },
                    entries = systems.map { context.getString(it.titleResId) },
                    enabled = librarySyncEnabled.value && !isSyncInProgress,
                    confirmButton = stringResource(id = R.string.ok),
                )
                LemuroidSettingsMenuLink(
                    title = { Text(text = stringResource(id = R.string.settings_romm_library_sync_refresh)) },
                    subtitle = {
                        Text(
                            text =
                                stringResource(
                                    id = R.string.settings_romm_library_sync_refresh_description,
                                    saveSyncState.librarySyncInfo,
                                ),
                        )
                    },
                    enabled = librarySyncEnabled.value && !isSyncInProgress,
                    onClick = { RomMLibrarySyncWork.enqueueManualWork(context) },
                )
            }
        }
    }
}
