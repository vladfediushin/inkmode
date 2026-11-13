package app.inkmode

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Fonts the reader added for the page (TTF, OTF, a TTC's first font). Each file is copied inside the
 * app; files of one family (regular, italic, bold…) make one choice, named by the family name the font
 * itself carries. A family without italic or bold gets them from the system's synthetic styles.
 */
class CustomFonts(filesDir: File) {

    private val dir = File(filesDir, "fonts")
    private val typefaces = mutableMapOf<String, Typeface>()

    data class Family(val id: String, val name: String, val files: List<File>)

    class NotAFontException(message: String) : IOException(message)

    /** The families on the device, by name. Reads only the files' headers. */
    @Synchronized
    fun families(): List<Family> = (dir.listFiles() ?: emptyArray())
        .filter { it.isFile && !it.name.startsWith(".") }
        .map { file -> nameOf(file) to file }
        .groupBy({ idOf(it.first) }, { it })
        .map { (id, entries) -> Family(id, entries.first().first, entries.map { it.second }.sortedBy { it.name }) }
        .sortedBy { it.name.lowercase() }

    /**
     * Takes a font file in: checks that Android can use it, copies it in under a name of its content
     * (the same file twice is one file), and returns its family.
     */
    @Synchronized
    fun add(input: InputStream, fileName: String): Family {
        val bytes = input.use { it.readCapped(MAX_BYTES) } ?: throw NotAFontException("Font file too large")
        val buffer = ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
        try {
            Font.Builder(buffer).build()
        } catch (e: Exception) {
            throw NotAFontException("Not a font: ${e.javaClass.simpleName}")
        }
        dir.mkdirs()
        val ext = fileName.substringAfterLast('.', "").lowercase().takeIf { it in setOf("ttf", "otf", "ttc", "otc") } ?: "ttf"
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(20)
        val target = File(dir, "$hash.$ext")
        if (!target.exists()) {
            val tmp = File(dir, ".$hash.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) throw IOException("Could not keep the font file")
        }
        val name = nameOf(target)
        typefaces.remove(idOf(name))
        return families().first { it.id == idOf(name) }
    }

    @Synchronized
    fun delete(id: String) {
        families().firstOrNull { it.id == id }?.files?.forEach(File::delete)
        typefaces.remove(id)
    }

    /** The family's typeface for the page, or null when its files are gone. */
    @Synchronized
    fun typeface(id: String): Typeface? = typefaces[id] ?: run {
        val family = families().firstOrNull { it.id == id } ?: return null
        val fonts = family.files.mapNotNull { runCatching { Font.Builder(it).build() }.getOrNull() }
            // A family takes one font per style: a second regular (two versions of one file) is left out.
            .distinctBy { it.style.weight to it.style.slant }
        if (fonts.isEmpty()) return null
        // Regular first: it is the one used when a style asked for is missing.
        val ordered = fonts.sortedBy { kotlin.math.abs(it.style.weight - 400) + if (it.style.slant != 0) 1000 else 0 }
        val builder = FontFamily.Builder(ordered.first())
        ordered.drop(1).forEach(builder::addFont)
        Typeface.CustomFallbackBuilder(builder.build()).setSystemFallback("serif").build().also { typefaces[id] = it }
    }

    private fun File.readHeadOnly(): ByteArray = inputStream().use { it.readNBytesCompat(HEAD_BYTES) }

    /** The family name from the head of the file, from the whole file if the table lies further, else a name of the file. */
    private fun nameOf(file: File): String =
        runCatching { familyName(file.readHeadOnly()) ?: familyName(file.readBytes()) }.getOrNull()?.takeIf(String::isNotBlank)
            ?: "Font ${file.nameWithoutExtension.take(4)}"

    companion object {
        /** Big CJK fonts reach 20 MB; anything larger is not a book font. */
        private const val MAX_BYTES = 32 * 1024 * 1024
        /** The table directory and the name table sit near the start of most fonts; a file is read whole when they do not. */
        private const val HEAD_BYTES = 256 * 1024

        fun idOf(name: String) = name.trim().lowercase()

        /**
         * The family name from the font's `name` table: the typographic family (16) if there is one,
         * else the family (1); Windows Unicode names first, Mac Roman otherwise. Null when the bytes
         * do not reach the table.
         */
        fun familyName(bytes: ByteArray): String? {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            fun u16(at: Int) = b.getShort(at).toInt() and 0xFFFF
            fun u32(at: Int) = b.getInt(at).toLong() and 0xFFFFFFFFL
            var base = 0
            if (bytes.size >= 16 && String(bytes, 0, 4, Charsets.US_ASCII) == "ttcf") base = u32(12).toInt()
            if (base + 12 > bytes.size) return null
            val tables = u16(base + 4)
            var nameOffset = -1
            for (i in 0 until tables) {
                val record = base + 12 + i * 16
                if (record + 16 > bytes.size) return null
                if (String(bytes, record, 4, Charsets.US_ASCII) == "name") nameOffset = u32(record + 8).toInt()
            }
            if (nameOffset < 0 || nameOffset + 6 > bytes.size) return null
            val count = u16(nameOffset + 2)
            val strings = nameOffset + u16(nameOffset + 4)
            data class Entry(val platform: Int, val language: Int, val id: Int, val text: String)
            val entries = (0 until count).mapNotNull { i ->
                val r = nameOffset + 6 + i * 12
                if (r + 12 > bytes.size) return@mapNotNull null
                val platform = u16(r)
                val language = u16(r + 4)
                val id = u16(r + 6)
                if (id != 1 && id != 16) return@mapNotNull null
                val length = u16(r + 8)
                val at = strings + u16(r + 10)
                if (at + length > bytes.size) return@mapNotNull null
                val text = when (platform) {
                    0, 3 -> String(bytes, at, length, Charsets.UTF_16BE)
                    1 -> String(bytes, at, length, Charsets.ISO_8859_1)
                    else -> return@mapNotNull null
                }.trim()
                Entry(platform, language, id, text).takeIf { text.isNotEmpty() }
            }
            return entries.sortedWith(
                compareBy<Entry>({ if (it.id == 16) 0 else 1 }, { if (it.platform == 1) 1 else 0 }, { if (it.language == 0x409 || it.platform == 1) 0 else 1 }),
            ).firstOrNull()?.text
        }

        private fun InputStream.readCapped(max: Int): ByteArray? {
            val bytes = readNBytesCompat(max + 1)
            return bytes.takeIf { it.size <= max }
        }

        private fun InputStream.readNBytesCompat(max: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (out.size() < max) {
                val read = read(chunk, 0, minOf(chunk.size, max - out.size()))
                if (read < 0) break
                out.write(chunk, 0, read)
            }
            return out.toByteArray()
        }
    }
}
