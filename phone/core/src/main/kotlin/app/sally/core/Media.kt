package app.sally.core

import java.io.File
import java.security.MessageDigest

/** A file that a worker made for a job. */
data class MadeFile(val id: String, val name: String, val size: Long, val sha256: String?)

/**
 * The files that jobs brought back, copied into Sally's own storage so the chat
 * can show them, also when Mika is closed. They sit at folder/job/number, so a
 * name from outside never becomes part of a path.
 */
class Media(private val folder: File) {
    /** Where a job's file is, whether or not it has arrived. Null for an odd job ID or number. */
    private fun place(job: String, number: Int): File? =
        if (JOB.matches(job) && number in 0 until MOST_FILES) File(File(folder, job), number.toString()) else null

    fun file(job: String, number: Int): File? = place(job, number)?.takeIf { it.isFile }

    /** Copies one file over, a piece at a time. True once all of it is here. */
    fun fetch(job: String, number: Int, made: MadeFile, link: Mika): Boolean {
        val target = place(job, number) ?: return false
        if (made.size !in 0..MOST_BYTES) return false
        if (target.isFile && target.length() == made.size) return true

        val part = File(target.path + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            target.parentFile?.mkdirs()
            var offset = 0L
            part.outputStream().use { out ->
                while (offset < made.size) {
                    val bytes = link.piece(job, made.id, offset)
                    // Nothing more, or more than was promised: not this file.
                    if (bytes.isEmpty() || offset + bytes.size > made.size) break
                    out.write(bytes)
                    digest.update(bytes)
                    offset += bytes.size
                }
            }
            val whole = offset == made.size &&
                (made.sha256 == null || made.sha256.equals(digest.digest().joinToString("") { "%02x".format(it) }, ignoreCase = true))
            whole && part.renameTo(target)
        } catch (error: Exception) {
            false
        } finally {
            part.delete()
        }
    }

    fun delete(job: String) {
        if (JOB.matches(job)) File(folder, job).deleteRecursively()
    }

    companion object {
        /** The most files of one job, and the largest file, that Sally copies. */
        const val MOST_FILES = 9
        const val MOST_BYTES = 100_000_000L
        private val JOB = Regex("[A-Za-z0-9_-]{1,80}")

        private val TYPES = mapOf(
            "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
            "webp" to "image/webp", "bmp" to "image/bmp",
            "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "3gp" to "video/3gpp",
            "mkv" to "video/x-matroska", "mov" to "video/quicktime",
            "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg", "oga" to "audio/ogg",
            "opus" to "audio/ogg", "wav" to "audio/wav", "flac" to "audio/flac", "amr" to "audio/amr",
            "pdf" to "application/pdf", "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv",
        )

        /** The type that a file's name says it is. Null when Sally doesn't know it. */
        fun type(name: String): String? = TYPES[name.substringAfterLast('.', "").lowercase()]

        /** "picture", "video" or "sound", which the chat can show by itself. Otherwise "file". */
        fun kind(name: String): String = when (type(name)?.substringBefore('/')) {
            "image" -> "picture"
            "video" -> "video"
            "audio" -> "sound"
            else -> "file"
        }
    }
}
