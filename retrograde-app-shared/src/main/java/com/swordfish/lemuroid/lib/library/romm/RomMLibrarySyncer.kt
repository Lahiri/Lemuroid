package com.swordfish.lemuroid.lib.library.romm

import android.content.Context
import com.swordfish.lemuroid.lib.library.SystemID
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.library.db.entity.RomMRomEntity
import com.swordfish.lemuroid.lib.savesync.romm.RomMClient
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.savesync.romm.RomMRom
import timber.log.Timber
import java.util.Locale

/**
 * Synchronizes the roms of the connected RomM server into the local library, as virtual games
 * with a romm:// fileUri which are downloaded on demand when opened. No-op when no server is
 * configured, so users without the integration are unaffected.
 */
class RomMLibrarySyncer(
    private val appContext: Context,
    private val retrogradeDatabase: RetrogradeDatabase,
) {
    /** [enabledSystemIds] holds the Lemuroid systems the user selected; empty means all of them. */
    suspend fun syncLibrary(enabledSystemIds: Set<SystemID>) {
        val romMConfig = RomMConfig(appContext)
        if (!romMConfig.isConfigured()) return

        val client = RomMClient(romMConfig.getServerUrl(), romMConfig.getApiToken())

        // RomM identifies a platform with a slug and a folder slug; both are mapped, and platforms
        // which are not supported by Lemuroid cores, or not selected, are ignored.
        val systemsByPlatformId =
            client.getAllPlatforms()
                .mapNotNull { platform ->
                    RomMPlatformMapper.mapToSystem(platform.slug, platform.fsSlug)
                        .takeIf { it in enabledSystemIds }
                        ?.let { platform.id to it }
                }
                .toMap()

        val roms = client.getAllRoms(withExtra = true).filter { it.platformId in systemsByPlatformId }

        retrogradeDatabase.romMRomDao().upsertAll(roms.map { it.toEntity(systemsByPlatformId.getValue(it.platformId)) })
        retrogradeDatabase.romMRomDao().deleteNotIn(roms.map { it.id })

        syncVirtualGames(roms, systemsByPlatformId)

        romMConfig.setLastLibrarySyncError(null)
        romMConfig.setLastLibrarySyncTimestamp(System.currentTimeMillis())
        Timber.i("RomM library sync completed with %d roms", roms.size)
    }

    /**
     * Virtual entries are a view of the server library: they are removed when the library sync is
     * disabled or the RomM server is disconnected. Downloaded copies are ordinary local games and
     * are never touched.
     */
    suspend fun removeRemoteGames() {
        retrogradeDatabase.gameDao().deleteRemoteGames()
        Timber.i("RomM remote games removed")
    }

    private suspend fun syncVirtualGames(
        roms: List<RomMRom>,
        systemsByPlatformId: Map<Int, SystemID>,
    ) {
        val gameDao = retrogradeDatabase.gameDao()
        val romIds = roms.map { it.id }.toSet()

        // A local game with the same file name is the same rom: no virtual entry is created for it.
        // The scanner indexes zipped roms with the name of the inner file, so the extension is
        // dropped before comparing with the server's fs_name_no_ext.
        val localGamesByKey =
            gameDao.selectAll()
                .filter { !RomMUris.isRemoteUri(it.fileUri) }
                .associateBy { it.systemId to fileNameWithoutExtension(it.fileName).lowercase(Locale.ROOT) }

        val existingRemoteGames =
            gameDao.selectRemoteGames().mapNotNull { game ->
                RomMUris.romId(game.fileUri)?.let { it to game }
            }.toMap()

        val now = System.currentTimeMillis()
        val toInsert = mutableListOf<Game>()
        val toUpdate = mutableListOf<Game>()
        val locallyAvailableRomIds = mutableSetOf<Int>()

        for (rom in roms) {
            val system = systemsByPlatformId.getValue(rom.platformId)
            val localGame = localGamesByKey[system.dbname to rom.fsNameNoExt.lowercase(Locale.ROOT)]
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

    private fun fileNameWithoutExtension(fileName: String) = fileName.substringBeforeLast('.')

    /**
     * The scanner never re-reads the metadata of games which are already in the database, so a
     * local copy whose file name the built-in database cannot match keeps the bare file name and
     * a dead thumbnail url. When that happens, the RomM identity wins: the server name and cover
     * are applied to the local game, which also enables save/state sync for it.
     */
    private fun reconcileMetadata(
        rom: RomMRom,
        localGame: Game,
    ): Game? {
        val matchedLocally =
            localGame.coverFrontUrl != null &&
                localGame.title != fileNameWithoutExtension(localGame.fileName)
        if (matchedLocally) return null

        val name = rom.name ?: localGame.title
        val coverUrl = rom.smallCoverUrl() ?: localGame.coverFrontUrl
        if (name == localGame.title && coverUrl == localGame.coverFrontUrl) return null

        return localGame.copy(title = name, coverFrontUrl = coverUrl)
    }

    private fun RomMRom.toEntity(system: SystemID) =
        RomMRomEntity(
            romId = id,
            systemId = system.dbname,
            fsName = fsName,
            fsNameNoExt = fsNameNoExt,
            name = name,
            coverUrl = smallCoverUrl(),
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
        coverFrontUrl = smallCoverUrl(),
        lastIndexedAt = lastIndexedAt,
    )
}
