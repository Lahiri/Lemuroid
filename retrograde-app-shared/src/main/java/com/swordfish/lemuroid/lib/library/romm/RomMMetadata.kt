package com.swordfish.lemuroid.lib.library.romm

/**
 * Helpers to decide when the built-in metadata database really matched a rom, and the RomM
 * metadata should not be applied.
 */
object RomMMetadata {
    /**
     * The built-in database contains junk entries which repeat the file name and generate dead
     * thumbnail urls: those count as failures, and the RomM identity wins. A real match has a
     * cover and a name which is not just the bare file name.
     */
    fun isRealBuiltInMatch(
        title: String?,
        fileName: String?,
        coverUrl: String?,
    ): Boolean = coverUrl != null && title != null && title != fileName?.substringBeforeLast('.')
}
