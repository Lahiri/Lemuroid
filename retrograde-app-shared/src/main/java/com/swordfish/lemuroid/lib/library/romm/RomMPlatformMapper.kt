package com.swordfish.lemuroid.lib.library.romm

import com.swordfish.lemuroid.lib.library.SystemID

/**
 * Maps RomM platforms to Lemuroid systems. RomM identifies a platform with a slug (e.g. "ngp") and
 * a folder slug (e.g. "neo-geo-pocket"), which differ for some platforms, so both are accepted.
 * Platforms with no mapping, or not supported by Lemuroid cores, are ignored.
 */
object RomMPlatformMapper {
    private val SLUGS_TO_SYSTEM: Map<String, SystemID> =
        buildMap {
            fun system(
                system: SystemID,
                vararg slugs: String,
            ) {
                slugs.forEach { put(it.lowercase(), system) }
            }

            system(SystemID.NES, "nes", "famicom")
            system(SystemID.SNES, "snes", "sfam", "super-famicom")
            system(SystemID.GB, "gb")
            system(SystemID.GBC, "gbc")
            system(SystemID.GBA, "gba")
            system(SystemID.N64, "n64")
            system(SystemID.NDS, "nds")
            system(SystemID.NINTENDO_3DS, "3ds", "n3ds")
            system(SystemID.DOS, "dos")
            system(SystemID.PSX, "psx")
            system(SystemID.PSP, "psp")
            system(SystemID.GENESIS, "genesis", "mega-drive", "megadrive")
            system(SystemID.SEGACD, "segacd", "sega-cd", "mega-cd")
            system(SystemID.SMS, "sms")
            system(SystemID.GG, "gamegear", "game-gear")
            system(SystemID.ATARI2600, "atari2600")
            system(SystemID.ATARI7800, "atari7800")
            system(SystemID.LYNX, "lynx")
            system(SystemID.PC_ENGINE, "pce", "pc-engine", "pcengine", "tg16", "turbografx-16")
            system(SystemID.NGP, "ngp", "neo-geo-pocket")
            system(SystemID.NGC, "ngpc", "neo-geo-pocket-color")
            system(SystemID.WS, "wonderswan")
            system(SystemID.WSC, "wonderswan-color")
            system(SystemID.FBNEO, "arcade", "neogeo", "neogeoaes", "neogeomvs", "fbneo")
        }

    fun mapToSystem(vararg slugs: String?): SystemID? =
        slugs.firstNotNullOfOrNull { slug ->
            slug?.let { SLUGS_TO_SYSTEM[it.lowercase()] }
        }
}
