package com.swordfish.lemuroid.lib.savesync.romm

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.swordfish.lemuroid.common.kotlin.calculateMd5
import com.swordfish.lemuroid.lib.R
import com.swordfish.lemuroid.lib.library.CoreID
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.savesync.SaveSyncManager
import com.swordfish.lemuroid.lib.storage.DirectoriesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipInputStream

/**
 * Cloud sync implementation for self-hosted RomM instances, based on the classic saves/states
 * endpoints. Files are matched to ROMs by filename first, and by rom hashes as a fallback.
 * Conflicts are resolved with last-write-wins, exactly like the Google Drive provider.
 */
class RomMSaveSyncManager(
    private val appContext: Context,
    private val directoriesManager: DirectoriesManager,
    private val retrogradeDatabase: RetrogradeDatabase,
) : SaveSyncManager() {
    private val romMConfig = RomMConfig(appContext)
    private val syncMutex = Mutex()

    override fun getProvider(): String = PROVIDER_NAME

    override fun getSettingsActivity(): Class<out Activity>? = null

    override fun isSupported(): Boolean = true

    override fun isConfigured(): Boolean = romMConfig.isConfigured()

    override fun getLastSyncInfo(): String {
        val lastSyncTimestamp = romMConfig.getLastSyncTimestamp()
        val dateString =
            if (lastSyncTimestamp > 0) {
                SimpleDateFormat.getDateTimeInstance().format(lastSyncTimestamp)
            } else {
                "-"
            }
        return appContext.getString(R.string.romm_last_sync_completed, dateString)
    }

    override fun getConfigInfo(): String {
        return if (romMConfig.isConfigured()) {
            appContext.getString(R.string.romm_connected_summary, romMConfig.getServerUrl())
        } else {
            appContext.getString(R.string.romm_connected_none_summary)
        }
    }

    override fun computeSavesSpace(): String = getSizeHumanReadable(directoriesManager.getSavesDirectory())

    override fun computeStatesSpace(core: CoreID): String =
        getSizeHumanReadable(File(directoriesManager.getStatesDirectory(), core.coreName))

    private fun getSizeHumanReadable(directory: File): String {
        val size =
            directory.walkBottomUp()
                .fold(0L) { acc, file -> acc + file.length() }
        return android.text.format.Formatter.formatShortFileSize(appContext, size)
    }

    override suspend fun sync(cores: Set<CoreID>): Unit =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runCatching {
                    performSync(cores)
                }.onFailure {
                    Timber.e(it, "Error while performing RomM save sync.")
                }
            }
        }

    private suspend fun performSync(cores: Set<CoreID>) {
        if (!romMConfig.isConfigured()) return

        val client = RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())
        val romMatcher = RomMatcher(client.getAllRoms(), retrogradeDatabase.gameDao().selectAll())

        syncFolder(
            client = client,
            localDirectory = directoriesManager.getSavesDirectory(),
            remoteAssets = client.getAllSaves(),
            romMatcher = romMatcher,
            emulator = null,
        )

        if (cores.isNotEmpty()) {
            val remoteStates = client.getAllStates()
            cores.forEach { core ->
                syncFolder(
                    client = client,
                    localDirectory = File(directoriesManager.getStatesDirectory(), core.coreName),
                    remoteAssets = remoteStates,
                    romMatcher = romMatcher,
                    emulator = core.coreName,
                )
            }
        }

        romMConfig.setLastSyncTimestamp(System.currentTimeMillis())
    }

    /** Syncs a local folder of saves (emulator is null) or states against the corresponding remote assets. */
    private suspend fun syncFolder(
        client: RomMClient,
        localDirectory: File,
        remoteAssets: List<RomMAsset>,
        romMatcher: RomMatcher,
        emulator: String?,
    ) {
        val isState = emulator != null

        // In case the server returns multiple versions for the same asset, only the latest one is synced.
        val remoteAssetsByKey =
            remoteAssets
                .groupBy { assetKey(it.romId, it.fileName) }
                .mapValues { (_, versions) -> versions.maxBy { it.updatedAt.orEmpty() } }

        val handledKeys = mutableSetOf<Pair<Int, String>>()

        localDirectory.listFiles().orEmpty()
            .filter { it.isFile && it.length() > 0 }
            .forEach { localFile ->
                val (baseName, suffix) = splitFileName(localFile.name, isState) ?: return@forEach
                val game = romMatcher.findGameForLocalFile(baseName, isState) ?: return@forEach
                val rom = romMatcher.findRomForGame(game) ?: return@forEach
                val remoteFileName = "${remoteBaseName(rom, emulator)}$suffix"
                val key = assetKey(rom.id, remoteFileName)
                handledKeys.add(key)

                runCatching {
                    handleLocalFile(client, localFile, remoteAssetsByKey[key], remoteFileName, rom.id, emulator)
                }.onFailure {
                    Timber.e(it, "RomM: failed to sync $localFile")
                }
            }

        remoteAssetsByKey
            .filterKeys { it !in handledKeys }
            .values
            .filter { it.fileSizeBytes != 0L }
            .forEach { asset ->
                val localFile = computeLocalFile(asset, romMatcher, localDirectory, emulator) ?: return@forEach

                // Never overwrite a local file which could not be paired with its remote counterpart.
                if (localFile.exists()) return@forEach

                runCatching {
                    Timber.i("RomM: downloading remote-only file ${asset.fileName}")
                    downloadAsset(client, asset, isState, localFile)
                }.onFailure {
                    Timber.e(it, "RomM: failed to download ${asset.fileName}")
                }
            }
    }

    private fun assetKey(
        romId: Int,
        fileName: String,
    ) = romId to fileName.lowercase(Locale.ROOT)

    private suspend fun handleLocalFile(
        client: RomMClient,
        localFile: File,
        remoteAsset: RomMAsset?,
        remoteFileName: String,
        romId: Int,
        emulator: String?,
    ) {
        if (remoteAsset == null) {
            Timber.i("RomM: uploading local-only file $localFile")
            uploadAsset(client, localFile, remoteFileName, romId, emulator, null)
            return
        }

        val remoteUpdatedAt = parseTimestamp(remoteAsset.updatedAt) ?: return
        val localUpdatedAt = localFile.lastModified()

        if (remoteUpdatedAt == localUpdatedAt) return

        if (isSameContent(remoteAsset, localFile)) {
            // Align the timestamps, so that the next sync doesn't need to compare the content again.
            localFile.setLastModified(remoteUpdatedAt)
            return
        }

        if (remoteUpdatedAt < localUpdatedAt) {
            Timber.i("RomM: uploading updated file $localFile")
            uploadAsset(client, localFile, remoteFileName, romId, emulator, remoteAsset.id)
        } else {
            Timber.i("RomM: downloading updated file $localFile")
            downloadAsset(client, remoteAsset, emulator != null, localFile)
        }
    }

    private suspend fun downloadAsset(
        client: RomMClient,
        asset: RomMAsset,
        isState: Boolean,
        localFile: File,
    ) {
        client.downloadAsset(asset, isState, localFile)
        parseTimestamp(asset.updatedAt)?.let { localFile.setLastModified(it) }
    }

    private suspend fun uploadAsset(
        client: RomMClient,
        localFile: File,
        remoteFileName: String,
        romId: Int,
        emulator: String?,
        existingAssetId: Int?,
    ) {
        val uploadedAsset =
            if (emulator != null) {
                client.uploadState(localFile, remoteFileName, romId, emulator, existingAssetId)
            } else {
                client.uploadSave(localFile, remoteFileName, romId, existingAssetId)
            }

        // Stamp the local file with the server timestamp, so that the next sync is a no-op.
        parseTimestamp(uploadedAsset?.updatedAt)?.let { localFile.setLastModified(it) }
    }

    /**
     * Only the assets which follow Lemuroid's own naming scheme are downloaded. Assets created by
     * other clients (e.g. the RomM web player snapshots) are left untouched on the server.
     */
    private fun computeLocalFile(
        asset: RomMAsset,
        romMatcher: RomMatcher,
        localDirectory: File,
        emulator: String?,
    ): File? {
        val isState = emulator != null
        val rom = romMatcher.getRomById(asset.romId) ?: return null
        val (baseName, suffix) = splitFileName(asset.fileName, isState) ?: return null
        if (!baseName.equals(remoteBaseName(rom, emulator), ignoreCase = true)) return null

        // The local file name is derived from the local game file name, which may differ from the remote one.
        val game = romMatcher.findGameForRom(rom.id) ?: return null
        return File(localDirectory, "${localBaseName(game, isState)}$suffix")
    }

    /**
     * States are not portable across cores, so the core is part of the remote state name. The server
     * identifies assets by name, and doesn't reliably keep the emulator, so this keeps them separated.
     */
    private fun remoteBaseName(
        rom: RomMRom,
        emulator: String?,
    ): String = if (emulator != null) "${rom.fsNameNoExt}.$emulator" else rom.fsNameNoExt

    private fun isSameContent(
        remoteAsset: RomMAsset,
        localFile: File,
    ): Boolean {
        val remoteHash = remoteAsset.contentHash ?: return false
        return runCatching { localFile.calculateMd5() }
            .getOrNull()
            .equals(remoteHash, ignoreCase = true)
    }

    /** Matches local games to remote ROMs, first by filename and then by hashes. */
    private inner class RomMatcher(remoteRoms: List<RomMRom>, private val games: List<Game>) {
        private val romsById = remoteRoms.associateBy { it.id }
        private val romsByFileName = remoteRoms.associateBy { it.fsName.lowercase(Locale.ROOT) }
        private val romsByFileNameNoExt = remoteRoms.associateBy { it.fsNameNoExt.lowercase(Locale.ROOT) }
        private val romsByHash =
            remoteRoms
                .flatMap { rom -> listOfNotNull(rom.sha1Hash, rom.md5Hash, rom.crcHash).map { it.lowercase() to rom } }
                .toMap()

        private val gamesByStateName = games.associateBy { localBaseName(it, isState = true) }
        private val gamesBySaveName = games.associateBy { localBaseName(it, isState = false) }

        private val romsByGameId = mutableMapOf<Int, RomMRom?>()

        private val gamesByRomIdFromName by lazy {
            games.mapNotNull { game -> matchByName(game)?.let { it.id to game } }.toMap()
        }

        // Hashing requires reading whole rom files, so it's done only if name matching is not enough.
        private val gamesByRomIdFromHash by lazy {
            games.mapNotNull { game -> findRomForGame(game)?.let { it.id to game } }.toMap()
        }

        fun getRomById(id: Int): RomMRom? = romsById[id]

        fun findGameForLocalFile(
            baseName: String,
            isState: Boolean,
        ): Game? = if (isState) gamesByStateName[baseName] else gamesBySaveName[baseName]

        fun findGameForRom(romId: Int): Game? = gamesByRomIdFromName[romId] ?: gamesByRomIdFromHash[romId]

        fun findRomForGame(game: Game): RomMRom? {
            if (game.id !in romsByGameId) {
                romsByGameId[game.id] = matchByName(game) ?: matchByHash(game)
            }
            return romsByGameId[game.id]
        }

        private fun matchByName(game: Game): RomMRom? {
            val name = game.fileName.lowercase(Locale.ROOT)
            return romsByFileName[name] ?: romsByFileNameNoExt[name.substringBeforeLast(".")]
        }

        private fun matchByHash(game: Game): RomMRom? {
            if (romsByHash.isEmpty()) return null
            val (crc32, md5, sha1) = calculateGameHashes(game) ?: return null
            return romsByHash[sha1] ?: romsByHash[md5] ?: romsByHash[crc32]
        }
    }

    /** Computes crc32/md5/sha1 of a game file, or of its first entry for zip files. */
    private fun calculateGameHashes(game: Game): Triple<String, String, String>? {
        return runCatching {
            appContext.contentResolver.openInputStream(Uri.parse(game.fileUri))?.use { inputStream ->
                if (game.fileName.endsWith(".zip", ignoreCase = true)) {
                    ZipInputStream(inputStream).use { zipStream ->
                        zipStream.nextEntry ?: throw RomMException("Empty zip file ${game.fileName}")
                        calculateHashesForStream(zipStream)
                    }
                } else {
                    calculateHashesForStream(inputStream)
                }
            }
        }.getOrNull()
    }

    private fun calculateHashesForStream(stream: InputStream): Triple<String, String, String> {
        val crc32 = CRC32()
        val md5Digest = MessageDigest.getInstance("MD5")
        val sha1Digest = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(64 * 1024)

        var bytesRead: Int
        while (stream.read(buffer).also { bytesRead = it } != -1) {
            crc32.update(buffer, 0, bytesRead)
            md5Digest.update(buffer, 0, bytesRead)
            sha1Digest.update(buffer, 0, bytesRead)
        }

        val crc = "%08x".format(crc32.value)
        val md5 = md5Digest.digest().joinToString("") { "%02x".format(it) }
        val sha1 = sha1Digest.digest().joinToString("") { "%02x".format(it) }
        return Triple(crc, md5, sha1)
    }

    companion object {
        const val PROVIDER_NAME = "RomM"

        // Mirrors the naming scheme of SavesManager (<game>.srm) and StatesManager (<game.ext>.state/.slotN).
        // State metadata (states version, disk index) is required to load a state, so it's synced as well.
        private val SAVE_SUFFIX_REGEX = Regex("\\.srm$")
        private val STATE_SUFFIX_REGEX = Regex("\\.(state|slot\\d+)(\\.metadata)?$")

        // ISO 8601, as returned by RomM (e.g. 2024-05-01T12:34:56.123456+00:00).
        private val TIMESTAMP_REGEX =
            Regex("(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.\\d+)?(Z|[+-]\\d{2}:?\\d{2})?")

        private fun localBaseName(
            game: Game,
            isState: Boolean,
        ): String = if (isState) game.fileName else game.fileName.substringBeforeLast(".")

        /** Splits a save/state file name into its base name and its Lemuroid suffix, or null if it doesn't match. */
        private fun splitFileName(
            fileName: String,
            isState: Boolean,
        ): Pair<String, String>? {
            val regex = if (isState) STATE_SUFFIX_REGEX else SAVE_SUFFIX_REGEX
            val match = regex.find(fileName) ?: return null
            return fileName.substring(0, match.range.first) to match.value
        }

        /**
         * java.time is not available on all the supported API levels, so timestamps are parsed manually.
         * Fractional seconds are dropped: a freshly created asset is returned with sub-second precision,
         * but it is listed with whole seconds afterwards, which would otherwise look like a remote change.
         */
        internal fun parseTimestamp(timestamp: String?): Long? {
            val match = timestamp?.let { TIMESTAMP_REGEX.matchEntire(it) } ?: return null
            val (dateTime, offset) = match.destructured

            val format =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
            val seconds = runCatching { format.parse(dateTime) }.getOrNull()?.time ?: return null

            val offsetMillis =
                if (offset.isEmpty() || offset == "Z") {
                    0L
                } else {
                    val digits = offset.drop(1).replace(":", "")
                    val minutes = digits.take(2).toLong() * 60 + digits.drop(2).toLong()
                    (if (offset.startsWith("-")) -minutes else minutes) * 60_000
                }

            return seconds - offsetMillis
        }
    }
}
