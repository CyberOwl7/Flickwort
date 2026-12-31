// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import io.github.cyberowl7.flickwort.typing.Language
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanguagePackTest {
    private val temporary = createTempDirectory().toFile()
    private val folder = LanguageFolder(File(temporary, "languages"))
    private val contents = mapOf("words_de.bin" to "Wörter", "net_de.bin" to "Netz")
    private val pack = readLanguagePacks(listOf("de 99").plus(contents.map { (name, text) -> line(name, text) }).joinToString("\n")).single()

    @AfterTest
    fun deleteFiles() {
        temporary.deleteRecursively()
    }

    private fun line(name: String, text: String): String {
        val bytes = text.toByteArray()
        return "$name ${bytes.size} ${MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }}"
    }

    private fun zip(files: Map<String, String>) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
            }
        }
    }.toByteArray()

    private fun unpack(files: Map<String, String>) = folder.unpack(pack, ByteArrayInputStream(zip(files)))

    @Test
    fun `reads the list, without languages that are unknown`() {
        val packs = readLanguagePacks("de 10\nwords_de.bin 3 ab\nnet_de.bin 4 cd\nxx 20\nwords_xx.bin 5 ef\n")
        assertEquals(listOf(LanguagePack("de", 10, listOf(LanguageFile("words_de.bin", 3, "ab"), LanguageFile("net_de.bin", 4, "cd")))), packs)
        assertEquals(Language.GERMAN, packs.single().language)
        assertEquals("language-de.zip", packs.single().fileName)
    }

    @Test
    fun `knows what translates`() {
        val pack = readLanguagePacks("translation-de 10\ntranslate_de_en.model 3 ab\n").single()
        assertEquals("de", pack.translated)
        assertNull(pack.language)
        assertEquals("translation-de.zip", pack.fileName)
    }

    @Test
    fun `keeps a language that is what the list says`() {
        assertFalse(folder.has(pack))
        unpack(contents)
        assertTrue(folder.has(pack))
        assertEquals(contents.values.toList(), pack.files.map { folder.find(it)?.readText() })
    }

    @Test
    fun `refuses other files`() {
        val wrong = listOf(
            contents + ("net_de.bin" to "Nest"), // as long as the right one
            contents + ("net_de.bin" to "Netzwerk"),
            contents + ("net_de.bin" to "Ne"),
            contents - "net_de.bin",
            mapOf("../../evil" to "x") + contents,
        )
        for (files in wrong) {
            assertFailsWith<IOException> { unpack(files) }
            assertFalse(folder.has(pack))
        }
        assertEquals(listOf("languages"), temporary.list()?.toList())
        assertTrue(File(temporary, "languages").list().orEmpty().none { it.endsWith(".part") })
    }

    @Test
    fun `refuses a download that broke off`() {
        val bytes = zip(contents)
        assertFailsWith<IOException> { folder.unpack(pack, ByteArrayInputStream(bytes.copyOf(bytes.size / 4))) }
        assertFalse(folder.has(pack))
        unpack(contents) // and can start over
        assertTrue(folder.has(pack))
    }

    @Test
    fun `after an update, only the files that changed are missing`() {
        unpack(contents)
        val newer = pack.copy(files = pack.files.dropLast(1) + LanguageFile("net_de.bin", 4, "0".repeat(64)))
        assertFalse(folder.has(newer))
        folder.keepOnly(listOf(newer))
        assertEquals("Wörter", folder.find(pack.files[0])?.readText())
        assertNull(folder.find(pack.files[1]))
    }
}
