package com.swordfish.lemuroid.lib.library.romm

import com.swordfish.lemuroid.lib.library.SystemID
import org.junit.Assert.assertEquals
import org.junit.Test

class RomMPlatformMapperTest {
    @Test
    fun mapsSlugsOfBothRomMConventions() {
        assertEquals(SystemID.GENESIS, RomMPlatformMapper.mapToSystem("genesis"))
        assertEquals(SystemID.GENESIS, RomMPlatformMapper.mapToSystem("mega-drive"))
        assertEquals(SystemID.SEGACD, RomMPlatformMapper.mapToSystem("sega-cd"))
        assertEquals(SystemID.SEGACD, RomMPlatformMapper.mapToSystem("segacd"))
        assertEquals(SystemID.GENESIS, RomMPlatformMapper.mapToSystem(null, "megadrive"))
        assertEquals(SystemID.FBNEO, RomMPlatformMapper.mapToSystem("neogeoaes"))
        assertEquals(SystemID.FBNEO, RomMPlatformMapper.mapToSystem("neogeomvs"))
        assertEquals(SystemID.FBNEO, RomMPlatformMapper.mapToSystem("arcade"))
    }

    @Test
    fun neoGeoPocketColorIsNotGameCube() {
        assertEquals(SystemID.NGC, RomMPlatformMapper.mapToSystem("ngpc"))
        assertEquals(SystemID.NGC, RomMPlatformMapper.mapToSystem("neo-geo-pocket-color"))
        assertEquals(SystemID.NGP, RomMPlatformMapper.mapToSystem("ngp"))
    }

    @Test
    fun ignoresUnknownAndUnsupportedPlatforms() {
        assertEquals(null, RomMPlatformMapper.mapToSystem("gamecube"))
        assertEquals(null, RomMPlatformMapper.mapToSystem("wii"))
        assertEquals(null, RomMPlatformMapper.mapToSystem(null, null))
    }

    @Test
    fun fallsBackToTheFolderSlug() {
        assertEquals(SystemID.SNES, RomMPlatformMapper.mapToSystem("snes", "super-famicom"))
        assertEquals(SystemID.WSC, RomMPlatformMapper.mapToSystem(null, "wonderswan-color"))
        // The first match wins when both slugs are known.
        assertEquals(SystemID.NES, RomMPlatformMapper.mapToSystem("nes", "super-famicom"))
    }
}
