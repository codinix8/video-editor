package de.codinix.videoeditor

import java.io.File

/**
 * Temporary audio files in the cache dir. Uncompressed audio is about 11 MB per minute, so leftovers add up
 * quickly: export mix, review mix and the decoded PCM cache.
 */
object TempFiles {
    private val AUDIO = listOf("ovl_mix_", "ovl_pcm_", "pcm_", "review_ovl_", "silence_")

    fun isTempAudio(name: String): Boolean = AUDIO.any { name.startsWith(it) }

    /** App start: nothing plays or exports yet, so every leftover belongs to a finished or killed process. */
    fun purgeAudio(cacheDir: File) = purge(cacheDir) { isTempAudio(it) }

    /** Review mixes except [keep]; call only when no player uses them any more. */
    fun purgeReviewMixes(cacheDir: File, keep: File? = null) =
        purge(cacheDir) { it.startsWith("review_ovl_") && it != keep?.name }

    private fun purge(dir: File, match: (String) -> Boolean) {
        dir.listFiles()?.filter { it.isFile && match(it.name) }?.forEach { it.delete() }
    }
}
