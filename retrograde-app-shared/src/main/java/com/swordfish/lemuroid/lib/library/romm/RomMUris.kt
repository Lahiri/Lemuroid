package com.swordfish.lemuroid.lib.library.romm

/** Helpers for the pseudo fileUri scheme which identifies remote RomM games in the games table. */
object RomMUris {
    private const val SCHEME = "romm://"

    fun remoteUri(romId: Int): String = "$SCHEME$romId"

    fun isRemoteUri(fileUri: String): Boolean = fileUri.startsWith(SCHEME)

    fun romId(fileUri: String): Int? = fileUri.removePrefix(SCHEME).toIntOrNull()
}
