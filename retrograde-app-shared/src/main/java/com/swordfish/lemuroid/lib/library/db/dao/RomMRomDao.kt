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

    @Query("DELETE FROM romm_roms WHERE romId NOT IN (:romIds)")
    suspend fun deleteNotIn(romIds: List<Int>)

    @Query("DELETE FROM romm_roms")
    suspend fun deleteAll()

    @Query("SELECT * FROM romm_roms")
    suspend fun selectAll(): List<RomMRomEntity>

    @Query("SELECT * FROM romm_roms WHERE fsName = :fsName COLLATE NOCASE LIMIT 1")
    suspend fun findByFsName(fsName: String): RomMRomEntity?

    @Query("SELECT * FROM romm_roms WHERE fsNameNoExt = :fsNameNoExt COLLATE NOCASE LIMIT 1")
    suspend fun findByFsNameNoExt(fsNameNoExt: String): RomMRomEntity?

    @Query("SELECT * FROM romm_roms WHERE crcHash = :crcHash COLLATE NOCASE LIMIT 1")
    suspend fun findByCrcHash(crcHash: String): RomMRomEntity?
}
