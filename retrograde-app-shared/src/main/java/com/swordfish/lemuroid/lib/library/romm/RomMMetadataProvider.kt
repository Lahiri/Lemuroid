package com.swordfish.lemuroid.lib.library.romm

import android.content.Context
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import com.swordfish.lemuroid.lib.library.db.entity.RomMRomEntity
import com.swordfish.lemuroid.lib.library.metadata.GameMetadata
import com.swordfish.lemuroid.lib.library.metadata.GameMetadataProvider
import com.swordfish.lemuroid.lib.savesync.romm.RomMConfig
import com.swordfish.lemuroid.lib.storage.StorageFile
import timber.log.Timber

/**
 * A metadata provider which delegates to the built-in libretro database and falls back to the
 * RomM mirror table when that fails to match a file (typically because of a file name like
 * "Advance Wars (USA) (Rev 1).gba"). It is inactive when no RomM server is configured, which for
 * users without the integration is a cheap preferences read.
 */
class RomMMetadataProvider(
    private val appContext: Context,
    private val romMConfig: RomMConfig,
    private val retrogradeDatabase: RetrogradeDatabase,
    private val delegate: GameMetadataProvider,
) : GameMetadataProvider {
    override suspend fun retrieveMetadata(storageFile: StorageFile): GameMetadata? {
        val local = delegate.retrieveMetadata(storageFile)

        if (!romMConfig.isConfigured()) return local

        // A genuine built-in match keeps its identity, but its thumbnail points at the dead
        // libretro CDN: the RomM cover is used instead when the mirror knows the rom.
        if (RomMMetadata.isRealBuiltInMatch(local?.name, storageFile.name, local?.thumbnail)) {
            if (!RomMMetadata.isLibretroThumbnail(local?.thumbnail)) return local
            val rommCover =
                findRomMMetadata(storageFile, local?.system ?: storageFile.systemID?.dbname)?.coverUrl
            return if (local != null && rommCover != null) local.copy(thumbnail = rommCover) else local
        }

        val romm = findRomMMetadata(storageFile, local?.system ?: storageFile.systemID?.dbname) ?: return local

        return GameMetadata(
            name = romm.name ?: local?.name,
            system = local?.system ?: romm.systemId,
            romName = local?.romName ?: storageFile.name,
            developer = local?.developer,
            thumbnail = romm.coverUrl,
        )
    }

    private suspend fun findRomMMetadata(
        storageFile: StorageFile,
        systemId: String?,
    ): RomMRomEntity? {
        val dao = retrogradeDatabase.romMRomDao()
        val entity =
            dao.findByFsName(storageFile.name, systemId).singleSystemMatch()
                ?: dao.findByFsNameNoExt(storageFile.extensionlessName, systemId).singleSystemMatch()
                ?: localDocumentName(appContext, storageFile.uri)?.takeIf { it != storageFile.name }?.let { name ->
                    dao.findByFsName(name, systemId).singleSystemMatch()
                        ?: dao.findByFsNameNoExt(fileNameWithoutExtension(name), systemId).singleSystemMatch()
                }
                ?: storageFile.crc?.let { crc -> dao.findByCrcHash(crc, systemId).singleSystemMatch() }
        if (entity == null) {
            Timber.d("RomM: no mirror match for ${storageFile.name}")
        }

        return entity
    }
}

internal fun List<RomMRomEntity>.singleSystemMatch(): RomMRomEntity? {
    val first = firstOrNull() ?: return null
    return first.takeIf { all { match -> match.systemId == first.systemId } }
}
