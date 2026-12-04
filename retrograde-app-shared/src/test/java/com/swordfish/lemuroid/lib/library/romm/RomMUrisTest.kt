package com.swordfish.lemuroid.lib.library.romm

import com.swordfish.lemuroid.lib.library.db.entity.RomMRomEntity
import com.swordfish.lemuroid.lib.savesync.romm.RomMRom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RomMUrisTest {
    private fun rom(
        fsName: String = "Game (USA).gba",
        urlCover: String? = null,
        pathCoverSmall: String? = null,
        pathCoverS: String? = null,
    ) = RomMRom(
        id = 1,
        platformId = 1,
        fsName = fsName,
        fsNameNoExt = fsName.substringBeforeLast('.'),
        urlCover = urlCover,
        pathCoverSmall = pathCoverSmall,
        pathCoverS = pathCoverS,
    )

    @Test
    fun remoteUrisRoundTripTheRomId() {
        assertEquals(42, RomMUris.romId(RomMUris.remoteUri(42)))
        assertEquals(true, RomMUris.isRemoteUri(RomMUris.remoteUri(42)))
        assertEquals(false, RomMUris.isRemoteUri("content://folder/Game.zip"))
        assertNull(RomMUris.romId("content://folder/Game.zip"))
    }

    @Test
    fun prefersCoversServedByRomM() {
        assertEquals(
            "https://romm.example.com/assets/romm/resources/roms/1/1/cover/small.png?ts=2026",
            rom(pathCoverSmall = "/assets/romm/resources/roms/1/1/cover/small.png?ts=2026")
                .smallCoverUrl("https://romm.example.com/"),
        )
    }

    @Test
    fun fallsBackToTheRomM4CoverPathThenToTheExternalUrl() {
        assertEquals(
            "https://romm.example.com/assets/romm/resources/1/cover/s.png",
            rom(pathCoverS = "/assets/romm/resources/1/cover/s.png").smallCoverUrl("https://romm.example.com/"),
        )
        assertEquals(
            "https://images.igdb.com/igdb/image/upload/t_cover_big/co1r7r.jpg",
            rom(urlCover = "https://images.igdb.com/igdb/image/upload/t_original/co1r7r.jpg")
                .smallCoverUrl("https://romm.example.com/"),
        )
        assertNull(rom().smallCoverUrl("https://romm.example.com/"))
    }
}

class RomMMetadataTest {
    @Test
    fun localArchiveMatchesItsDocumentNameAndInnerRomName() {
        assertEquals(
            setOf("inner.gba", "inner", "archive.zip", "archive"),
            localFileNames("Inner.gba", "Archive.zip"),
        )
        assertEquals(setOf("game.gba", "game"), localFileNames("Game.gba", null))
    }

    @Test
    fun refusesMatchesAcrossDifferentSystems() {
        val gba = RomMRomEntity(1, "gba", "Tetris.zip", "Tetris")
        val gb = RomMRomEntity(2, "gb", "Tetris.zip", "Tetris")
        assertNull(emptyList<RomMRomEntity>().singleSystemMatch())
        assertEquals(gba, listOf(gba, gba.copy(romId = 3)).singleSystemMatch())
        assertNull(listOf(gba, gb).singleSystemMatch())
    }

    @Test
    fun builtInJunkEntriesAreNotRealMatches() {
        // Junk entries repeat the file name and generate a thumbnail url.
        assertEquals(false, RomMMetadata.isRealBuiltInMatch("Advance Wars", "Advance Wars.gba", "http://thumb"))
        // Without a cover there is nothing to show.
        assertEquals(false, RomMMetadata.isRealBuiltInMatch("Advance Wars", "Advance Wars (USA).gba", null))
    }

    @Test
    fun builtInMatchesWithARealNameAndCoverAreRealMatches() {
        assertEquals(
            true,
            RomMMetadata.isRealBuiltInMatch("Advance Wars (USA) (Rev 1)", "Advance Wars.gba", "http://thumb"),
        )
    }

    @Test
    fun libretroThumbnailsAreRecognizedAsDead() {
        assertEquals(
            true,
            RomMMetadata.isLibretroThumbnail("http://thumbnails.libretro.com/Sony - PlayStation/Named_Boxarts/Xenogears (USA).png"),
        )
        assertEquals(
            true,
            RomMMetadata.isLibretroThumbnail("https://thumbnails.libretro.com/Nintendo - Game Boy Advance/Named_Boxarts/Mario.png"),
        )
        assertEquals(false, RomMMetadata.isLibretroThumbnail("https://romm.example.com/assets/cover.png"))
        assertEquals(false, RomMMetadata.isLibretroThumbnail(null))
    }
}
