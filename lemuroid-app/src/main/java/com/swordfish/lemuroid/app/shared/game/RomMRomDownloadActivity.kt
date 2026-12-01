package com.swordfish.lemuroid.app.shared.game

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.app.shared.library.LibraryIndexScheduler
import com.swordfish.lemuroid.app.tv.shared.TVHelper
import com.swordfish.lemuroid.common.displayToast
import com.swordfish.lemuroid.lib.R as libR
import com.swordfish.lemuroid.lib.library.GameSystem
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.library.romm.RomMUris
import com.swordfish.lemuroid.lib.preferences.SharedPreferencesHelper
import com.swordfish.lemuroid.lib.savesync.romm.RomMClient
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.savesync.romm.RomMException
import dagger.android.AndroidInjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.inject.Inject

/**
 * Downloads a remote RomM game into the local library folder and launches it once the library has
 * been re-indexed. Opened instead of the emulator when a game with a romm:// fileUri is played.
 */
class RomMRomDownloadActivity : AppCompatActivity() {
    @Inject
    lateinit var retrogradeDatabase: RetrogradeDatabase

    @Inject
    lateinit var romMConfig: RomMConfig

    @Inject
    lateinit var gameLauncher: GameLauncher

    private lateinit var game: Game
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        AndroidInjection.inject(this)
        super.onCreate(savedInstanceState)

        game =
            intent.getSerializableExtra(EXTRA_GAME) as? Game
                ?: return finish()
        if (!RomMUris.isRemoteUri(game.fileUri)) return finish()

        setContentView(buildContentView())
        displayConfirmation()
    }

    private fun displayConfirmation() {
        AlertDialog.Builder(this)
            .setTitle(game.displayName())
            .setMessage(getString(R.string.romm_download_confirm, game.displayName()))
            .setPositiveButton(R.string.ok) { _, _ -> startDownload() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun startDownload() {
        statusText.isVisible = true
        progressBar.isVisible = true

        lifecycleScope.launch {
            try {
                performDownload()
            } catch (e: Exception) {
                Timber.e(e, "RomM rom download failed")
                displayToast(getString(R.string.romm_download_failed, e.message ?: e.javaClass.simpleName))
                finish()
            }
        }
    }

    private suspend fun performDownload() {
        val client = createClient()
        val romId = RomMUris.romId(game.fileUri) ?: throw RomMException("Invalid romm uri")
        val rom = client.getRom(romId)
        val directory = resolveTargetDirectory() ?: throw RomMException(getString(R.string.romm_download_no_folder))

        withContext(Dispatchers.IO) {
            val pending = mutableListOf<PendingFile>()

            try {
                val body =
                    client.downloadRomContent(romId, rom.fsName).body()
                        ?: throw RomMException("Empty download response")

                body.use {
                    if (rom.files.size > 1) {
                        // The server returns multi-part roms as a zip, which is extracted in the
                        // platform folder, so the scanner can group the files into a single game.
                        ZipInputStream(it.byteStream()).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                val entryName = entry.name.substringAfterLast('/')
                                if (!entry.isDirectory && entryName.isNotEmpty()) {
                                    pending.add(writeTempFile(directory, entryName, zip, entry.size))
                                }
                            }
                        }
                    } else {
                        setStatusText(getString(R.string.romm_download_progress))
                        pending.add(writeTempFile(directory, rom.fsName, it.byteStream(), it.contentLength()))
                    }
                }

                finalizeFiles(directory, pending)
            } catch (e: Throwable) {
                withContext(NonCancellable) { pending.forEach { it.temp.delete() } }
                throw e
            }
        }

        // The rom is downloaded as a plain local file: the library is re-indexed so the game
        // becomes an ordinary local entry.
        setStatusText(getString(R.string.romm_download_indexing))
        LibraryIndexScheduler.scheduleLibrarySync(applicationContext)

        val scannedFileUri =
            withContext(Dispatchers.IO) {
                findScannedFileUri(directory, rom.files.mapNotNull { it.fileName }, rom.fsName)
            }

        val scannedGame =
            if (scannedFileUri == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    withTimeoutOrNull(RESCAN_TIMEOUT_MS) {
                        retrogradeDatabase.gameDao().selectByFileUriAsFlow(scannedFileUri)
                            .filterNotNull()
                            .first()
                    }
                }
            }

        if (scannedGame == null) {
            displayToast(getString(R.string.romm_download_complete))
            finish()
            return
        }

        // The virtual entry is replaced by the scanned local game, keeping the data the user
        // attached to it while it was not local, and the data of a local copy which the download
        // just replaced.
        withContext(Dispatchers.IO) {
            retrogradeDatabase.gameDao().update(
                scannedGame.copy(
                    lastPlayedAt = game.lastPlayedAt ?: scannedGame.lastPlayedAt,
                    isFavorite = scannedGame.isFavorite || game.isFavorite,
                    customName = game.customName ?: scannedGame.customName,
                    customCoverUri = game.customCoverUri ?: scannedGame.customCoverUri,
                ),
            )
            retrogradeDatabase.gameDao().delete(listOf(game))
        }

        gameLauncher.launchGameAsync(this, scannedGame, true, TVHelper.isTV(applicationContext))
        finish()
    }

    /**
     * A rom file which is fully written with a temporary name and only renamed at the end: an
     * interrupted download never leaves a truncated rom behind, which the scanner would index as
     * a playable local game.
     */
    private class PendingFile(
        val temp: DocumentFile,
        val fileName: String,
    )

    private suspend fun writeTempFile(
        directory: DocumentFile,
        fileName: String,
        input: InputStream,
        size: Long,
    ): PendingFile =
        withContext(Dispatchers.IO) {
            val tempName = "$fileName.rommtmp"
            directory.findFile(tempName)?.delete()
            val temp =
                directory.createFile(MIME, tempName)
                    ?: throw RomMException("Cannot create file $fileName")

            try {
                val outputStream =
                    contentResolver.openOutputStream(temp.uri, "wt")
                        ?: contentResolver.openOutputStream(temp.uri, "w")
                        ?: throw RomMException("Cannot write file $fileName")

                outputStream.use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        copied += read
                        if (size > 0) setProgress(copied * 100 / size)
                    }
                    out.flush()
                }

                PendingFile(temp, fileName)
            } catch (e: Throwable) {
                // The file is not in the caller's pending list yet: it cleans up after itself.
                withContext(NonCancellable) { temp.delete() }
                throw e
            }
        }

    private suspend fun finalizeFiles(
        directory: DocumentFile,
        files: List<PendingFile>,
    ): Unit =
        withContext(Dispatchers.IO) {
            files.forEach { pending ->
                // A local file with the same name is overwritten with the RomM version.
                directory.findFile(pending.fileName)?.delete()
                if (!pending.temp.renameTo(pending.fileName)) {
                    throw RomMException("Cannot finalize file ${pending.fileName}")
                }
            }
        }

    private fun findScannedFileUri(
        directory: DocumentFile,
        romFiles: List<String>,
        primaryFileName: String,
    ): String? {
        // Multi-part roms are scanned with the cue/m3u sheet as their primary file.
        val primary = romFiles.firstOrNull { it.endsWith(".cue", true) || it.endsWith(".m3u", true) }
        val fileName = if (romFiles.size > 1) primary ?: romFiles.first() else primaryFileName
        return directory.findFile(fileName)?.uri.toString()
    }

    /**
     * The rom library folder as a DocumentFile, either from the system folder picker (mobile) or
     * as a plain path (TV devices without the system picker).
     */
    private suspend fun resolveTargetDirectory(): DocumentFile? =
        withContext(Dispatchers.IO) {
            val preferences = SharedPreferencesHelper.getLegacySharedPreferences(this@RomMRomDownloadActivity)

            val root =
                preferences.getString(getString(libR.string.pref_key_extenral_folder), null)?.let { folder ->
                    val root =
                        DocumentFile.fromTreeUri(this@RomMRomDownloadActivity, Uri.parse(folder))
                            ?: return@withContext null

                    // Older versions persisted only read access on the library folder. Downloads
                    // need write access too: try to upgrade the persisted permission, the user
                    // re-selects the folder in the settings if the system denies it.
                    if (contentResolver.persistedUriPermissions.none { it.uri.toString() == folder && it.isWritePermission }) {
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                Uri.parse(folder),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                            )
                        }
                    }
                    root
                } ?: preferences.getString(getString(libR.string.pref_key_legacy_external_folder), null)?.let { path ->
                    DocumentFile.fromFile(File(path))
                } ?: return@withContext null

            // Subfolders follow the Lemuroid naming convention, which the scanner matches against
            // the system identifiers.
            val systemFolderName = GameSystem.findById(game.systemId).id.dbname
            root.findFile(systemFolderName)?.takeIf { it.isDirectory }
                ?: root.createDirectory(systemFolderName)
                ?: return@withContext null
        }

    private suspend fun setStatusText(text: String) =
        withContext(Dispatchers.Main) {
            statusText.text = text
        }

    private suspend fun setProgress(percent: Long) =
        withContext(Dispatchers.Main) {
            progressBar.isIndeterminate = false
            progressBar.progress = percent.toInt()
        }

    private fun buildContentView(): View {
        val padding = (resources.displayMetrics.density * 24).toInt()

        statusText =
            TextView(this).apply {
                text = getString(R.string.romm_download_progress)
                gravity = Gravity.CENTER
                isVisible = false
            }

        progressBar =
            ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                isVisible = false
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
            }

        val layout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(padding, padding, padding, padding)
                addView(progressBar)
                addView(statusText)
            }

        return FrameLayout(this).apply { addView(layout) }
    }

    private fun createClient(): RomMClient {
        if (!romMConfig.isConfigured()) throw RomMException("RomM is not configured")
        return RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())
    }

    companion object {
        private const val EXTRA_GAME = "game"
        private const val MIME = "application/octet-stream"
        private const val RESCAN_TIMEOUT_MS = 5 * 60 * 1000L

        fun start(
            activity: Activity,
            game: Game,
        ) {
            activity.startActivity(Intent(activity, RomMRomDownloadActivity::class.java).putExtra(EXTRA_GAME, game))
        }
    }
}
