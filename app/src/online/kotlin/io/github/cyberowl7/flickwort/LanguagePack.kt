// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import io.github.cyberowl7.flickwort.typing.Language
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** A file with the data of a language, such as `net_de.bin`. */
data class LanguageFile(val name: String, val size: Long, val sha256: String)

/** What has to be downloaded for a language. The [id] is its code, with [TRANSLATION] before it for what translates it. */
data class LanguagePack(val id: String, val downloadSize: Long, val files: List<LanguageFile>) {
    /** The language that this has the words of, or null. */
    val language get() = Language.of(id)

    /** The code of the language that this translates to English and back, or null. */
    val translated get() = id.removePrefix(TRANSLATION).takeIf { it != id }

    /** The name of the download is the same in every release. */
    val fileName get() = if (translated == null) "language-$id.zip" else "$id.zip"
}

private const val TRANSLATION = "translation-"


/** Reads the list that PackLanguages in build.gradle.kts makes. Languages that this version doesn't know are left out. */
fun readLanguagePacks(list: String): List<LanguagePack> {
    val packs = mutableListOf<Triple<String, Long, MutableList<LanguageFile>>>()
    for (line in list.lines().filter(String::isNotBlank)) {
        val parts = line.split(' ')
        if (parts.size == 2) packs += Triple(parts[0], parts[1].toLong(), mutableListOf())
        else packs.last().third += LanguageFile(parts[0], parts[1].toLong(), parts[2])
    }
    return packs.map { (id, size, files) -> LanguagePack(id, size, files) }.filter { it.language != null || it.translated != null }
}

/**
 * Keeps the downloaded files. Each is named after its SHA-256, so an update of the app keeps what has not changed, and
 * never takes an old file for a new one.
 */
class LanguageFolder(private val folder: File) {
    /** Where [file] is, or null if it is not there. */
    fun find(file: LanguageFile): File? = place(file).takeIf { it.length() == file.size }

    fun has(pack: LanguagePack) = pack.files.all { find(it) != null }

    /** Takes the files of [pack] out of its download. Throws an [IOException] unless they are exactly the ones in the list. */
    fun unpack(pack: LanguagePack, download: InputStream) {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for languages")
        ZipInputStream(download.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val file = pack.files.find { it.name == entry.name } ?: throw IOException("${entry.name} does not belong here")
                store(file, zip)
            }
        }
        if (!has(pack)) throw IOException("${pack.fileName} is not complete")
    }

    private fun store(file: LanguageFile, from: InputStream) {
        val part = File(folder, "${file.sha256}.part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            part.outputStream().use { to ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val count = from.read(buffer)
                    if (count < 0) break
                    size += count
                    if (size > file.size) throw IOException("${file.name} is too long")
                    digest.update(buffer, 0, count)
                    to.write(buffer, 0, count)
                }
                to.fd.sync() // from here on, only the size is looked at
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != file.sha256) throw IOException("${file.name} is not the right file")
            if (!part.renameTo(place(file))) throw IOException("${file.name} can't be stored")
        } finally {
            part.delete()
        }
    }

    /** Deletes everything that is not in [packs]. Engines that still use a file can go on with it. */
    fun keepOnly(packs: List<LanguagePack>) {
        val kept = packs.flatMap { it.files }.map { it.sha256 }.toSet()
        folder.listFiles().orEmpty().filter { it.name !in kept }.forEach(File::delete)
    }

    private fun place(file: LanguageFile) = File(folder, file.sha256)
}
