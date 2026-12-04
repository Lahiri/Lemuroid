package com.swordfish.lemuroid.lib.library.romm

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.swordfish.lemuroid.lib.library.SystemID
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.library.db.entity.RomMRomEntity
import com.swordfish.lemuroid.lib.savesync.romm.RomMClient
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.savesync.romm.RomMRom
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.util.Locale

/**
 * Synchronizes the roms of the connected RomM server into the local library, as virtual games
 * with a romm:// fileUri which are downloaded on demand when opened. No-op when no server is
 * configured, so users without the integration are unaffected.
 */
class RomMLibrarySyncer(
    private val appContext: Context,
    private val romMConfig: RomMConfig,
    private val retrogradeDatabase: RetrogradeDatabase,
) {
    private val mutex = Mutex()

    /** [enabledSystemIds] holds the Lemuroid systems the user selected; empty means all of them. */
    suspend fun syncLibrary(
        enabledSystemIds: Set<SystemID>,
        isActive: suspend () -> Boolean,
    ) = mutex.withLock {
        if (!isActive()) return@withLock

        val client = RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())

        // Each rom carries the slugs of its platform, in both RomM conventions. Platforms which
        // are not supported by Lemuroid cores, or not selected, are ignored.
        val romsBySystem =
            client.getAllRoms(withExtra = true)
                .mapNotNull { rom ->
                    RomMPlatformMapper.mapToSystem(rom.platformSlug, rom.platformFsSlug)
                        ?.takeIf { it in enabledSystemIds }
                        ?.let { rom to it }
                }

        if (!isActive()) return@withLock
        updateMirror(romsBySystem)
        syncVirtualGames(romsBySystem)

        romMConfig.setLastLibrarySyncError(null)
        romMConfig.setLastLibrarySyncTimestamp(System.currentTimeMillis())
        Timber.i("RomM library sync completed with %d roms", romsBySystem.size)
    }

    /**
     * Virtual entries are a view of the server library: they are removed when the library sync is
     * disabled or the RomM server is disconnected, together with the stale mirror data. Downloaded
     * copies are ordinary local games and are never touched.
     */
    suspend fun removeRemoteGames(shouldRemove: suspend () -> Boolean) =
        mutex.withLock {
            if (!shouldRemove()) return@withLock
            retrogradeDatabase.withTransaction {
                retrogradeDatabase.gameDao().deleteRemoteGames()
                retrogradeDatabase.romMRomDao().deleteAll()
            }
            Timber.i("RomM remote games removed")
        }

    /** The whole mirror is rewritten at each sync: the server listing is its exact content. */
    private suspend fun updateMirror(romsBySystem: List<Pair<RomMRom, SystemID>>) {
        val entries = romsBySystem.map { (rom, system) -> rom.toEntity(system) }
        retrogradeDatabase.withTransaction {
            retrogradeDatabase.romMRomDao().deleteAll()
            retrogradeDatabase.romMRomDao().upsertAll(entries)
        }
    }

    private suspend fun syncVirtualGames(romsBySystem: List<Pair<RomMRom, SystemID>>) {
        val gameDao = retrogradeDatabase.gameDao()
        val romIds = romsBySystem.map { it.first.id }.toSet()

        // A local game with the same file name is the same rom: no virtual entry is created for it.
        // The scanner indexes zipped roms with the name inside the archive, so index the document
        // name too. Data files also identify local multi-part roms.
        val localGamesByKey = buildMap {
            val localGames = gameDao.selectAll().filterNot { RomMUris.isRemoteUri(it.fileUri) }
            val localGamesById = localGames.associateBy { it.id }
            localGames.forEach { game ->
                val sourceName = localDocumentName(appContext, Uri.parse(game.fileUri))
                localFileNames(game.fileName, sourceName).forEach { put(game.systemId to it, game) }
            }
            retrogradeDatabase.dataFileDao().selectAll().forEach { dataFile ->
                localGamesById[dataFile.gameId]?.let { game ->
                    put(
                        game.systemId to fileNameWithoutExtension(dataFile.fileName).lowercase(Locale.ROOT),
                        game,
                    )
                }
            }
        }

        val existingRemoteGames =
            gameDao.selectRemoteGames().mapNotNull { game ->
                RomMUris.romId(game.fileUri)?.let { it to game }
            }.toMap()

        val now = System.currentTimeMillis()
        val toInsert = mutableListOf<Game>()
        val toUpdate = mutableListOf<Game>()
        val locallyAvailableRomIds = mutableSetOf<Int>()

        for ((rom, system) in romsBySystem) {
            val localGame =
                localGamesByKey[system.dbname to rom.fsName.lowercase(Locale.ROOT)]
                    ?: localGamesByKey[system.dbname to rom.fsNameNoExt.lowercase(Locale.ROOT)]
            if (localGame != null) {
                locallyAvailableRomIds.add(rom.id)
                reconcileMetadata(rom, localGame)?.let { toUpdate.add(it) }
                continue
            }

            val game = rom.toVirtualGame(system, now)
            val existing = existingRemoteGames[rom.id]
            if (existing == null) {
                toInsert.add(game)
            } else {
                // Preserve the data the user attached to the remote entry while it was not local.
                toUpdate.add(
                    game.copy(
                        id = existing.id,
                        lastPlayedAt = existing.lastPlayedAt,
                        isFavorite = existing.isFavorite,
                        customName = existing.customName,
                        customCoverUri = existing.customCoverUri,
                    ),
                )
            }
        }

        // Virtual entries of roms which are gone from the server, are no longer selected, or have
        // been downloaded locally, are removed. Downloaded copies are ordinary local games and are
        // never touched.
        val toDelete =
            existingRemoteGames
                .filterKeys { it !in romIds || it in locallyAvailableRomIds }
                .values.toList()

        gameDao.insert(toInsert)
        gameDao.update(toUpdate)
        gameDao.delete(toDelete)
    }

    /**
     * The scanner never re-reads the metadata of games which are already in the database, so a
     * local copy whose file name the built-in database cannot match keeps the bare file name and
     * a dead thumbnail url. When that happens, the RomM identity wins: the server name and cover
     * are applied to the local game, which also enables save/state sync for it. Genuine built-in
     * matches keep their name, but their thumbnail points at the dead libretro CDN, so it is
     * replaced with the RomM cover.
     */
    private fun reconcileMetadata(
        rom: RomMRom,
        localGame: Game,
    ): Game? {
        val coverUrl = rom.smallCoverUrl(romMConfig.getServerUrl())

        if (RomMMetadata.isRealBuiltInMatch(localGame.title, localGame.fileName, localGame.coverFrontUrl)) {
            if (!RomMMetadata.isLibretroThumbnail(localGame.coverFrontUrl) || coverUrl == null) return null
            return if (coverUrl == localGame.coverFrontUrl) null else localGame.copy(coverFrontUrl = coverUrl)
        }

        val name = rom.name ?: localGame.title
        val newCoverUrl = coverUrl ?: localGame.coverFrontUrl
        if (name == localGame.title && newCoverUrl == localGame.coverFrontUrl) return null

        return localGame.copy(title = name, coverFrontUrl = newCoverUrl)
    }

    private fun RomMRom.toEntity(system: SystemID) =
        RomMRomEntity(
            romId = id,
            systemId = system.dbname,
            fsName = fsName,
            fsNameNoExt = fsNameNoExt,
            name = name,
            coverUrl = smallCoverUrl(romMConfig.getServerUrl()),
            crcHash = crcHash,
        )

    private fun RomMRom.toVirtualGame(
        system: SystemID,
        lastIndexedAt: Long,
    ) = Game(
        fileName = fsName,
        fileUri = RomMUris.remoteUri(id),
        title = name ?: fsNameNoExt,
        systemId = system.dbname,
        developer = null,
        coverFrontUrl = smallCoverUrl(romMConfig.getServerUrl()),
        lastIndexedAt = lastIndexedAt,
    )
}

internal fun fileNameWithoutExtension(fileName: String) = fileName.substringBeforeLast('.')

internal fun localDocumentName(
    context: Context,
    uri: Uri,
): String? =
    when (uri.scheme) {
        "file" -> uri.lastPathSegment
        "content" -> DocumentFile.fromSingleUri(context, uri)?.name
        else -> null
    }

internal fun localFileNames(
    scannedName: String,
    sourceName: String?,
): Set<String> =
    listOfNotNull(scannedName, sourceName).flatMap { name ->
        val normalized = name.lowercase(Locale.ROOT)
        listOf(normalized, fileNameWithoutExtension(normalized))
    }.toSet()
