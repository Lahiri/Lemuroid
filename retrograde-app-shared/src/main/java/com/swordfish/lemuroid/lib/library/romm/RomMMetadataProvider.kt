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
 * "Advance Wars (USA) (Rev 1).gba"). It is inactive when no RomM server is configured, so users
 * who do not use the integration only pay for one null check per scan.
 */
class RomMMetadataProvider(
    private val appContext: Context,
    private val retrogradeDatabase: RetrogradeDatabase,
    private val delegate: GameMetadataProvider,
) : GameMetadataProvider {
    override suspend fun retrieveMetadata(storageFile: StorageFile): GameMetadata? {
        val local = delegate.retrieveMetadata(storageFile)

        // A thumbnail and a name different from the file name mean the built-in database really
        // matched the file: RomM is only a fallback. The database also contains junk entries
        // which repeat the file name and generate dead thumbnail urls: those count as failures.
        val matchedLocally = local?.thumbnail != null && local.name != storageFile.extensionlessName
        if (matchedLocally || !RomMConfig(appContext).isConfigured()) {
            return local
        }

        val romm = findRomMMetadata(storageFile) ?: return local

        return GameMetadata(
            name = romm.name ?: local?.name,
            system = local?.system ?: romm.systemId,
            romName = local?.romName ?: storageFile.name,
            developer = local?.developer,
            thumbnail = romm.coverUrl,
        )
    }

    private suspend fun findRomMMetadata(storageFile: StorageFile): RomMRomEntity? {
        val dao = retrogradeDatabase.romMRomDao()
        val entity =
            dao.findByFsName(storageFile.name)
                ?: dao.findByFsNameNoExt(storageFile.extensionlessName)
                ?: storageFile.crc?.let { crc -> dao.findByCrcHash(crc) }
        if (entity == null) {
            Timber.d("RomM: no mirror match for ${storageFile.name}")
        }
        return entity
    }
}
