package com.swordfish.lemuroid.lib.library.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.swordfish.lemuroid.lib.library.db.entity.RomMRomEntity

@Dao
interface RomMRomDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(roms: List<RomMRomEntity>)

    @Query("DELETE FROM romm_roms")
    suspend fun deleteAll()

    @Query("SELECT * FROM romm_roms")
    suspend fun selectAll(): List<RomMRomEntity>

    // The optional system filter prevents file names shared across platforms from picking up the
    // metadata of another platform.
    @Query(
        "SELECT * FROM romm_roms WHERE fsName = :fsName COLLATE NOCASE " +
            "AND (:systemId IS NULL OR systemId = :systemId) LIMIT 1",
    )
    suspend fun findByFsName(
        fsName: String,
        systemId: String? = null,
    ): RomMRomEntity?

    @Query(
        "SELECT * FROM romm_roms WHERE fsNameNoExt = :fsNameNoExt COLLATE NOCASE " +
            "AND (:systemId IS NULL OR systemId = :systemId) LIMIT 1",
    )
    suspend fun findByFsNameNoExt(
        fsNameNoExt: String,
        systemId: String? = null,
    ): RomMRomEntity?

    @Query(
        "SELECT * FROM romm_roms WHERE crcHash = :crcHash COLLATE NOCASE " +
            "AND (:systemId IS NULL OR systemId = :systemId) LIMIT 1",
    )
    suspend fun findByCrcHash(
        crcHash: String,
        systemId: String? = null,
    ): RomMRomEntity?
}
