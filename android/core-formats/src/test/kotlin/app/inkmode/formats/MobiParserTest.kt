package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.SpanStyle
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class MobiParserTest {

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

    @Test
    fun `palmdoc literals, space pairs and back references`() {
        val data = byteArrayOf('a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), 0x80.toByte(), 0x18, 0xC1.toByte(), 0x02, 0xE9.toByte(), 0x80.toByte())
        assertEquals("abcabc Aé\u0080", String(PalmDoc.decompress(data), Charsets.ISO_8859_1))
    }

    @Test
    fun `trailing entries are cut from text records`() {
        // Text, the multibyte overlap (flag bit 0: one byte plus its count), then an entry of 3 bytes
        // (flag bit 1) whose size, a backward varint, ends it.
        val record = "text".toByteArray() + byteArrayOf(0x7A, 0x01) + byteArrayOf(0x41, 0x42, 0x83.toByte())
        assertEquals(5, MobiParser.trailingSize(record, 0b11))
    }

    /** A Palm database: the MOBI header with EXTH, one text record, one image. */
    private fun mobi(text: String, compressed: Boolean = false, encrypted: Boolean = false): File {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        val textRecord = if (compressed) literalsOnly(textBytes) else textBytes
        val name = "Full Name".toByteArray()

        val exth = ByteArrayOutputStream().also { out ->
            val records = listOf(100 to "Jane Author".toByteArray(), 503 to "Kindle Title".toByteArray(), 524 to "en".toByteArray(), 201 to int(0))
            val body = ByteArrayOutputStream()
            for ((type, value) in records) body.write(int(type) + int(value.size + 8) + value)
            out.write("EXTH".toByteArray()); out.write(int(12 + body.size())); out.write(int(records.size)); out.write(body.toByteArray())
        }.toByteArray()

        val mobiHeaderLength = 0xE8
        val record0 = ByteArray(16 + mobiHeaderLength + exth.size + name.size)
        fun putShort(at: Int, v: Int) { record0[at] = (v shr 8).toByte(); record0[at + 1] = v.toByte() }
        fun putInt(at: Int, v: Int) = int(v).copyInto(record0, at)
        putShort(0, if (compressed) 2 else 1)
        putInt(4, textBytes.size)
        putShort(8, 1)
        putShort(10, 4096)
        putShort(12, if (encrypted) 2 else 0)
        "MOBI".toByteArray().copyInto(record0, 16)
        putInt(20, mobiHeaderLength)
        putInt(28, 65001)
        putInt(0x54, 16 + mobiHeaderLength + exth.size)
        putInt(0x58, name.size)
        putInt(0x6C, 2)
        putInt(0x80, 0x40)
        putShort(0xF2, 0)
        exth.copyInto(record0, 16 + mobiHeaderLength)
        name.copyInto(record0, 16 + mobiHeaderLength + exth.size)

        val records = listOf(record0, textRecord, png)
        val file = File.createTempFile("test", ".mobi").apply { deleteOnExit() }
        DataOutputStream(file.outputStream()).use { out ->
            val head = ByteArray(78)
            "Test book".toByteArray().copyInto(head)
            "BOOKMOBI".toByteArray().copyInto(head, 60)
            head[76] = 0; head[77] = records.size.toByte()
            out.write(head)
            var offset = 78 + records.size * 8 + 2
            for ((i, record) in records.withIndex()) {
                out.writeInt(offset); out.writeInt(i)
                offset += record.size
            }
            out.writeShort(0)
            for (record in records) out.write(record)
        }
        return file
    }

    /** PalmDOC with literals only: bytes outside 0x09..0x7F go in runs of one. */
    private fun literalsOnly(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v in 0x09..0x7F) out.write(v) else { out.write(1); out.write(v) }
        }
    }.toByteArray()

    private fun int(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private val html = run {
        val head = "<html><head><guide></guide></head><body><h2>Глава</h2><p>Текст<a filepos=@@@@@@@@@@>1</a>.</p>" +
            "<p><img recindex=\"00001\"/></p><mbp:pagebreak/><p>"
        val note = "1. Сноска.</p></body></html>"
        val target = head.replace("@@@@@@@@@@", "0000000000").toByteArray(Charsets.UTF_8).size
        head.replace("@@@@@@@@@@", "%010d".format(target)) + note
    }

    @Test
    fun `mobi is detected, with metadata, text, images and filepos notes`() {
        for (compressed in listOf(false, true)) {
            val file = mobi(html, compressed)
            assertEquals(SourceFormat.MOBI, BookParser.detect(file))
            val book = BookParser.parse(file)
            assertEquals("Kindle Title", book.meta.title)
            assertEquals(listOf("Jane Author"), book.meta.authors)
            assertEquals("en", book.meta.language)
            assertEquals("mobi:2", book.meta.cover)
            // The page break starts a new chapter, so the note begins on a page of its own.
            assertEquals(2, book.chapters.size)
            assertEquals("1. Сноска.", (book.chapters[1].blocks[0] as Block.Paragraph).text)
            val blocks = book.chapters.flatMap { it.blocks }
            assertEquals(Block.Heading("Глава", 2), blocks[0])
            val p = blocks[1] as Block.Paragraph
            assertEquals("Текст1.", p.text)
            assertEquals(Block.Image("mobi:2"), blocks[2])
            assertContentEquals(png, assertNotNull(book.resources.open("mobi:2")))
            val ref = p.spans.single { it.style == SpanStyle.FOOTNOTE_REF }.ref
            assertEquals(listOf("1. Сноска."), book.note(assertNotNull(ref)).map { it.text })
        }
    }

    @Test
    fun `books with DRM are refused`() {
        assertFailsWith<UnsupportedFormatException> { BookParser.parse(mobi(html, encrypted = true)) }
    }
}
