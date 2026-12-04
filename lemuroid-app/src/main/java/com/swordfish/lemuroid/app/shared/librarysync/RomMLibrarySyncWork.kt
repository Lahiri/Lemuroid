package com.swordfish.lemuroid.app.shared.librarysync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.mobile.feature.settings.SettingsManager
import com.swordfish.lemuroid.app.mobile.shared.NotificationsManager
import com.swordfish.lemuroid.app.utils.android.createSyncForegroundInfo
import com.swordfish.lemuroid.lib.injection.AndroidWorkerInjection
import com.swordfish.lemuroid.lib.injection.WorkerKey
import com.swordfish.lemuroid.lib.library.SystemID
import com.swordfish.lemuroid.lib.library.romm.RomMLibrarySyncer
import com.swordfish.lemuroid.lib.savesync.SaveSyncManager
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.savesync.romm.RomMException
import com.swordfish.lemuroid.lib.savesync.romm.RomMSaveSyncManager
import dagger.Binds
import dagger.android.AndroidInjector
import dagger.multibindings.IntoMap
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import javax.inject.Inject

/**
 * A manually triggered worker which synchronizes the remote RomM library. It only runs when the
 * RomM provider is selected, configured and the library sync is enabled.
 */
class RomMLibrarySyncWork(context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {
    @Inject
    lateinit var romMLibrarySyncer: RomMLibrarySyncer

    @Inject
    lateinit var saveSyncManager: SaveSyncManager

    @Inject
    lateinit var settingsManager: SettingsManager

    @Inject
    lateinit var romMConfig: RomMConfig

    override suspend fun doWork(): Result {
        AndroidWorkerInjection.inject(this)

        if (!isActive()) {
            return Result.success()
        }

        displayNotification()

        try {
            romMLibrarySyncer.syncLibrary(resolveEnabledSystems()) { isActive() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Timber.e(e, "Error in RomM library sync")
            romMConfig.setLastLibrarySyncError(describeError(e))
        }

        return Result.success()
    }

    private suspend fun isActive(): Boolean =
        saveSyncManager.isConfigured() &&
            saveSyncManager.getProvider() == RomMSaveSyncManager.PROVIDER_NAME &&
            settingsManager.rommLibrarySyncEnabled()

    private suspend fun resolveEnabledSystems(): Set<SystemID> {
        val selectedSystems = settingsManager.rommLibrarySyncSystems()
        if (selectedSystems.isEmpty()) return SystemID.values().toSet()
        return SystemID.values().filter { it.dbname in selectedSystems }.toSet()
    }

    /** A missing scope must be actionable: the user is told to re-pair the server. */
    private fun describeError(e: Throwable): String =
        if (e is RomMException && (e.code == 401 || e.code == 403)) {
            applicationContext.getString(R.string.romm_insufficient_scopes)
        } else {
            e.message ?: e.javaClass.simpleName
        }

    private fun displayNotification() {
        val notificationsManager = NotificationsManager(applicationContext)

        val foregroundInfo =
            createSyncForegroundInfo(
                NotificationsManager.ROMM_LIBRARY_SYNC_NOTIFICATION_ID,
                notificationsManager.romMLibrarySyncNotification(),
            )
        setForegroundAsync(foregroundInfo)
    }

    @dagger.Module(subcomponents = [Subcomponent::class])
    abstract class Module {
        @Binds
        @IntoMap
        @WorkerKey(RomMLibrarySyncWork::class)
        abstract fun bindMyWorkerFactory(builder: Subcomponent.Builder): AndroidInjector.Factory<out ListenableWorker>
    }

    @dagger.Subcomponent
    interface Subcomponent : AndroidInjector<RomMLibrarySyncWork> {
        @dagger.Subcomponent.Builder
        abstract class Builder : AndroidInjector.Builder<RomMLibrarySyncWork>()
    }

    companion object {
        fun enqueueManualWork(applicationContext: Context) {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_ID,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<RomMLibrarySyncWork>().build(),
            )
        }

        val UNIQUE_WORK_ID: String = RomMLibrarySyncWork::class.java.simpleName
    }
}
