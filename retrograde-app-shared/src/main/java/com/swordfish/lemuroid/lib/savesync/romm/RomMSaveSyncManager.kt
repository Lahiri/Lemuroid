package com.swordfish.lemuroid.lib.savesync.romm

import android.content.Context
import android.net.Uri
import com.swordfish.lemuroid.common.kotlin.calculateMd5
import com.swordfish.lemuroid.lib.library.CoreID
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.saves.StatesManager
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
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Locale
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

    private var lastSyncTimestamp: Long
        get() = romMConfig.getLastSyncTimestamp()
        set(value) = romMConfig.setLastSyncTimestamp(value)

    override fun getProvider(): String = PROVIDER_NAME

    override fun getSettingsActivity(): Class<out android.app.Activity>? = null

    override fun isSupported(): Boolean = true

    override fun isConfigured(): Boolean = romMConfig.isConfigured()

    override fun getLastSyncInfo(): String {
        val dateString =
            if (lastSyncTimestamp > 0) {
                SimpleDateFormat.getDateTimeInstance().format(lastSyncTimestamp)
            } else {
                "-"
            }
        return appContext.getString(com.swordfish.lemuroid.lib.R.string.romm_last_sync_completed, dateString)
    }

    override fun getConfigInfo(): String {
        return if (romMConfig.isConfigured()) {
            appContext.getString(com.swordfish.lemuroid.lib.R.string.romm_connected_summary, romMConfig.getServerUrl())
        } else {
            appContext.getString(com.swordfish.lemuroid.lib.R.string.romm_connected_none_summary)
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

        val remoteRoms = client.getAllRoms()
        val remoteSaves = dedupeRemoteAssets(client.getAllSaves())
        val remoteStates = dedupeRemoteAssets(client.getAllStates())

        val romMatcher = RomMatcher(remoteRoms)
        val games = retrogradeDatabase.gameDao().selectAll()
        val gamesByFileName = games.associateBy { it.fileName }
        val gamesByRomId: Map<Int, Game> =
            games.mapNotNull { game ->
                romMatcher.matchRom(game.fileName, game)?.let { rom: RomMRom -> rom.id to game }
            }.toMap()

        syncFolder(
            client = client,
            localDirectory = directoriesManager.getSavesDirectory(),
            remoteAssets = remoteSaves,
            isState = false,
            localFilesFilter = { it.extension.equals(SAVE_EXTENSION, ignoreCase = true) },
            romMatcher = romMatcher,
            gamesByFileName = gamesByFileName,
            gamesByRomId = gamesByRomId,
        )

        if (cores.isNotEmpty()) {
            for (core in cores.map { it.coreName }) {
                syncFolder(
                    client = client,
                    localDirectory = File(directoriesManager.getStatesDirectory(), core),
                    remoteAssets = remoteStates,
                    isState = true,
                    localFilesFilter = { file ->
                        isStateFile(file.name) && !file.name.endsWith(STATE_METADATA_SUFFIX)
                    },
                    romMatcher = romMatcher,
                    gamesByFileName = gamesByFileName,
                    gamesByRomId = gamesByRomId,
                    emulator = core,
                )
            }
        }

        lastSyncTimestamp = System.currentTimeMillis()
    }

    /** In case the server returns multiple versions for the same asset, only the latest one is synced. */
    private fun dedupeRemoteAssets(assets: List<RomMAsset>): List<RomMAsset> {
        return assets
            .groupBy { it.romId to it.fileName.lowercase(Locale.getDefault()) }
            .map { (_, versions) -> versions.maxByOrNull { it.updatedAt ?: "" }!! }
    }

    /** Syncs a local folder of save/state files against the corresponding remote assets. */
    private suspend fun syncFolder(
        client: RomMClient,
        localDirectory: File,
        remoteAssets: List<RomMAsset>,
        isState: Boolean,
        localFilesFilter: (File) -> Boolean,
        romMatcher: RomMatcher,
        gamesByFileName: Map<String, Game>,
        gamesByRomId: Map<Int, Game>,
        emulator: String? = null,
    ) {
        if (!localDirectory.exists()) return

        val localFiles =
            localDirectory.walkBottomUp()
                .filter { it.isFile && it.length() > 0 && localFilesFilter(it) }
                .toList()

        val matchedRemoteKeys = mutableSetOf<Pair<Int, String>>()

        // Push and update local files.
        localFiles.forEach { localFile ->
            val info = resolveLocalFileInfo(localFile, romMatcher, gamesByFileName, isState) ?: return@forEach
            val remoteAsset = findLatestRemoteAsset(remoteAssets, info.rom.id, info.remoteFileName)
            handleLocalFile(client, localFile, remoteAsset, info, isState, emulator)
            remoteAsset?.let { matchedRemoteKeys.add(assetKey(it)) }
        }

        // Download remote files which do not exist locally.
        remoteAssets
            .filter { it.fileSizeBytes != 0L }
            .forEach { asset ->
                if (matchedRemoteKeys.contains(assetKey(asset))) return@forEach
                val rom = romMatcher.getRomById(asset.romId) ?: return@forEach
                val localFile = computeLocalFile(rom, asset, gamesByRomId, localDirectory, isState) ?: return@forEach
                handleRemoteOnlyFile(client, asset, localFile, isState)
            }
    }

    private fun assetKey(asset: RomMAsset) = asset.romId to asset.fileName.lowercase(Locale.getDefault())

    private suspend fun handleLocalFile(
        client: RomMClient,
        localFile: File,
        remoteAsset: RomMAsset?,
        info: LocalFileInfo,
        isState: Boolean,
        emulator: String?,
    ) {
        if (remoteAsset == null) {
            Timber.i("RomM: uploading local-only file $localFile")
            uploadAsset(client, localFile, info.remoteFileName, emulator, isState, null, info.rom.id)
            return
        }

        val remoteUpdatedAt = parseTimestamp(remoteAsset.updatedAt) ?: 0

        when {
            remoteAsset.updatedAt == null -> return
            remoteUpdatedAt < localFile.lastModified() -> {
                if (isSameContent(remoteAsset, localFile)) return
                Timber.i("RomM: uploading updated file $localFile")
                uploadAsset(client, localFile, info.remoteFileName, emulator, isState, remoteAsset.id, info.rom.id)
            }
            remoteUpdatedAt > localFile.lastModified() -> {
                Timber.i("RomM: downloading updated file $localFile")
                client.downloadAsset(remoteAsset, isState, localFile)
                localFile.setLastModified(remoteUpdatedAt)
            }
        }
    }

    private suspend fun handleRemoteOnlyFile(
        client: RomMClient,
        asset: RomMAsset,
        localFile: File,
        isState: Boolean,
    ) {
        Timber.i("RomM: downloading remote-only file ${asset.fileName}")
        client.downloadAsset(asset, isState, localFile)
        parseTimestamp(asset.updatedAt)?.let { localFile.setLastModified(it) }
    }

    private suspend fun uploadAsset(
        client: RomMClient,
        localFile: File,
        remoteFileName: String,
        emulator: String?,
        isState: Boolean,
        existingAssetId: Int?,
        romId: Int,
    ): RomMAsset? {
        return runCatching {
            if (existingAssetId != null) {
                if (isState) {
                    client.updateState(existingAssetId, localFile, remoteFileName, emulator, romId)
                } else {
                    client.updateSave(existingAssetId, localFile, remoteFileName, emulator, romId)
                }
            } else {
                if (isState) {
                    client.uploadState(localFile, remoteFileName, emulator, romId)
                } else {
                    client.uploadSave(localFile, remoteFileName, emulator, romId)
                }
            }
        }.onFailure {
            Timber.e(it, "RomM: failed to upload $localFile")
        }.getOrNull()?.also { uploadedAsset ->
            // Stamp the local file with the server timestamp, so that the next sync is a no-op.
            parseTimestamp(uploadedAsset.updatedAt)?.let { localFile.setLastModified(it) }
        }
    }

    /** Extracts the rom and the remote file name for a local save/state file, or null if unmatched. */
    private fun resolveLocalFileInfo(
        localFile: File,
        romMatcher: RomMatcher,
        gamesByFileName: Map<String, Game>,
        isState: Boolean,
    ): LocalFileInfo? {
        val gameFileName = extractGameFileName(localFile.name, isState) ?: return null
        val game = gamesByFileName[gameFileName]
        val rom = romMatcher.matchRom(gameFileName, game) ?: return null
        return LocalFileInfo(rom, computeRemoteFileName(rom, localFile.name, isState))
    }

    /** Removes state suffixes (.state, .slotN) from a state file name to get back the game file name. */
    private fun extractGameFileName(
        fileName: String,
        isState: Boolean,
    ): String? {
        if (!isState) return fileName.substringBeforeLast(".", "")
        return when {
            fileName.endsWith(".state") -> fileName.removeSuffix(".state")
            STATE_SLOT_REGEX.containsMatchIn(fileName) -> fileName.substringBeforeLast(".slot")
            else -> null
        }
    }

    private fun computeRemoteFileName(
        rom: RomMRom,
        localFileName: String,
        isState: Boolean,
    ): String {
        // Local state names are <gameFileName>.state or <gameFileName>.slotN; keep the suffix.
        val suffix =
            when {
                !isState -> ".$SAVE_EXTENSION"
                localFileName.endsWith(".state") -> ".state"
                STATE_SLOT_REGEX.containsMatchIn(localFileName) -> "." + localFileName.substringAfterLast(".slot")
                else -> ".state"
            }
        return "${rom.fsNameNoExt}$suffix"
    }

    private fun computeLocalFile(
        rom: RomMRom,
        asset: RomMAsset,
        gamesByRomId: Map<Int, Game>,
        localDirectory: File,
        isState: Boolean,
    ): File? {
        // Only assets which follow Lemuroid's own naming scheme are downloaded. Assets created
        // by other clients (e.g. the RomM web player snapshots) are left untouched on the server.
        val suffix = computeLemuroidSuffix(rom, asset.fileName, isState) ?: return null

        // The local file name is derived from the local game file name, which may differ from fsNameNoExt.
        val game = gamesByRomId[rom.id] ?: return null

        val localFileName =
            if (isState) {
                "${game.fileName}$suffix"
            } else {
                "${game.fileName.substringBeforeLast(".", "")}.$SAVE_EXTENSION"
            }
        return File(localDirectory, localFileName)
    }

    /** The suffix of the remote file name if it matches Lemuroid's naming scheme, or null otherwise. */
    private fun computeLemuroidSuffix(
        rom: RomMRom,
        fileName: String,
        isState: Boolean,
    ): String? {
        val baseName = rom.fsNameNoExt.lowercase(Locale.getDefault())
        val assetName = fileName.lowercase(Locale.getDefault())
        return when {
            assetName == "$baseName.$SAVE_EXTENSION" -> ".$SAVE_EXTENSION"
            isState && assetName == "$baseName.state" -> ".state"
            isState ->
                (1..StatesManager.MAX_STATES).firstNotNullOfOrNull { slot ->
                    if (assetName == "$baseName.slot$slot") ".slot$slot" else null
                }
            else -> null
        }
    }

    private fun findLatestRemoteAsset(
        remoteAssets: List<RomMAsset>,
        romId: Int,
        remoteFileName: String,
    ): RomMAsset? {
        return remoteAssets
            .filter { it.romId == romId && it.fileName.equals(remoteFileName, ignoreCase = true) }
            .maxByOrNull { it.updatedAt ?: "" }
    }

    private fun isSameContent(
        remoteAsset: RomMAsset,
        localFile: File,
    ): Boolean {
        val remoteHash = remoteAsset.contentHash ?: return false
        return runCatching { localFile.calculateMd5() }
            .getOrNull()
            ?.equals(remoteHash, ignoreCase = true) == true
    }

    private fun isStateFile(fileName: String): Boolean {
        return fileName.endsWith(".state") || STATE_SLOT_REGEX.containsMatchIn(fileName)
    }

    private fun parseTimestamp(timestamp: String?): Long? {
        if (timestamp == null) return null
        return try {
            OffsetDateTime.parse(timestamp).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            null
        }
    }

    private data class LocalFileInfo(
        val rom: RomMRom,
        val remoteFileName: String,
    )

    /** Matches local games to remote ROMs, first by filename and then by hashes. */
    private inner class RomMatcher(remoteRoms: List<RomMRom>) {
        private val romsById = remoteRoms.associateBy { it.id }
        private val romsByFileName = remoteRoms.associateBy { it.fsName.lowercase(Locale.getDefault()) }
        private val romsByFileNameNoExt =
            remoteRoms.associateBy { it.fsNameNoExt.lowercase(Locale.getDefault()) }
        private val romsByMd5 =
            remoteRoms.filter { it.md5Hash != null }.associateBy { it.md5Hash!!.lowercase(Locale.getDefault()) }
        private val romsBySha1 =
            remoteRoms.filter { it.sha1Hash != null }.associateBy { it.sha1Hash!!.lowercase(Locale.getDefault()) }
        private val romsByCrc32 =
            remoteRoms.filter { it.crcHash != null }.associateBy { it.crcHash!!.lowercase(Locale.getDefault()) }

        fun getRomById(id: Int): RomMRom? = romsById[id]

        fun matchRom(
            gameFileName: String,
            game: Game?,
        ): RomMRom? {
            matchByName(gameFileName)?.let { return it }

            // Hash fallback requires reading the local rom file, so it's only used for unmatched games.
            if (game != null) {
                matchByHash(game)?.let { return it }
            }

            return null
        }

        private fun matchByName(gameFileName: String): RomMRom? {
            val name = gameFileName.lowercase(Locale.getDefault())
            val nameNoExt = gameFileName.substringBeforeLast(".", "").lowercase(Locale.getDefault())
            return romsByFileNameNoExt[nameNoExt] ?: romsByFileName[name]
        }

        private fun matchByHash(game: Game): RomMRom? {
            val hashes = calculateGameHashes(game) ?: return null
            return romsBySha1[hashes.third]
                ?: romsByMd5[hashes.second]
                ?: romsByCrc32[hashes.first]
        }
    }

    /** Computes crc32/md5/sha1 of a game file, or of its first entry for zip files. */
    private fun calculateGameHashes(game: Game): Triple<String, String, String>? {
        return runCatching {
            val uri = Uri.parse(game.fileUri)
            appContext.contentResolver.openInputStream(uri)?.use { inputStream ->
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
        private const val SAVE_EXTENSION = "srm"
        private const val STATE_METADATA_SUFFIX = ".metadata"
        private val STATE_SLOT_REGEX = Regex("\\.slot\\d+$")
    }
}
