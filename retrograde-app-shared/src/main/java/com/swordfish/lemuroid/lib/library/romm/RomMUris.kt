package com.swordfish.lemuroid.lib.library.romm

import com.swordfish.lemuroid.lib.savesync.romm.RomMRom

/** IGDB covers are vertical posters: the smaller variant is enough for Lemuroid's square grid. */
fun RomMRom.smallCoverUrl(): String? = urlCover?.replace("/t_original/", "/t_cover_big/")

/** Helpers for the pseudo fileUri scheme which identifies remote RomM games in the games table. */
object RomMUris {
    private const val SCHEME = "romm://"

    fun remoteUri(romId: Int): String = "$SCHEME$romId"

    fun isRemoteUri(fileUri: String): Boolean = fileUri.startsWith(SCHEME)

    fun romId(fileUri: String): Int? = fileUri.removePrefix(SCHEME).toIntOrNull()
}
