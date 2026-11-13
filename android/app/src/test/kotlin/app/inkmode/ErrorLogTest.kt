package app.inkmode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ErrorLogTest {

    private fun assertLeftOut(text: String, vararg words: String) {
        val redacted = ErrorLog.redact(text)
        for (word in words) assertFalse(word in redacted, "\"$word\" left in: $redacted")
    }

    @Test
    fun nameWithSpacesAfterAColon() {
        assertEquals(
            "java.io.FileNotFoundException: <file>.epub (No such file or directory)",
            ErrorLog.redact("java.io.FileNotFoundException: My Book.epub (No such file or directory)"),
        )
    }

    @Test
    fun nameWithSpacesInQuotes() {
        assertEquals("Cannot open \"<file>.fb2\"", ErrorLog.redact("Cannot open \"Война и мир, том 1.fb2\""))
        assertEquals("Opening «<file>.txt» failed", ErrorLog.redact("Opening «Капитанская дочка.txt» failed"))
        assertLeftOut("Opening “Quiet Evenings by the Sea.epub” failed", "Quiet", "Evenings", "Sea")
        assertLeftOut("Can't open 'Tom's Big Book.epub'", "Tom", "Big", "Book")
    }

    @Test
    fun nameAfterAPathSeparator() {
        assertLeftOut("open failed: /Download/Anna Karenina part 2.fb2.zip: EACCES", "Anna", "Karenina", "part 2")
        assertLeftOut("C:\\Users\\me\\Books\\Dead Souls.txt", "Dead", "Souls")
        assertLeftOut("/storage/emulated/0/Download/My Book.epub", "My", "Book", "storage")
    }

    @Test
    fun nameAtTheStartOfALine() {
        assertEquals("<file>.epub is damaged", ErrorLog.redact("War and Peace.epub is damaged"))
        assertEquals("first\n<file>.TXT.", ErrorLog.redact("first\nNotes of a Madman.TXT."))
    }

    @Test
    fun severalNamesOnALine() {
        assertEquals(
            "Skipped: <file>.epub, <file>.fb2; <file>.txt",
            ErrorLog.redact("Skipped: One Book.epub, Two Books.fb2; Three.txt"),
        )
    }

    @Test
    fun classNamesFramesAndOurOwnLinesStay() {
        val text = """
            Import failed (BROKEN): file #1a2b3c4d, epub, 1234 bytes
            java.util.zip.ZipException: invalid entry
            	at java.util.zip.ZipFile${'$'}Source.<init>(ZipFile.java:1300)
            	at app.inkmode.formats.EpubParser.parse(EpubParser.kt:52)
        """.trimIndent()
        assertEquals(text, ErrorLog.redact(text))
    }
}
