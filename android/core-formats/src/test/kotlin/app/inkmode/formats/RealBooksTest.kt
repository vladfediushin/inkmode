package app.inkmode.formats

import app.inkmode.model.Block
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Smoke test on real books. Runs only when READER_TEST_BOOKS points to a directory of files;
 * the books themselves are not stored in the repository.
 */
class RealBooksTest {

    @Test
    fun `every book in the test directory parses`() {
        val dir = System.getProperty("readerTestBooks")?.let(::File) ?: return
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".fb2cache") }.orEmpty().sortedBy { it.name }
        for (file in files) {
            val started = System.nanoTime()
            val book = BookParser.parse(file)
            val millis = (System.nanoTime() - started) / 1_000_000
            val largestBlock = book.chapters.maxOf { chapter -> chapter.blocks.maxOfOrNull { it.length } ?: 0 }
            val images = book.chapters.flatMap { it.blocks }.filterIsInstance<Block.Image>()
            val imagesStarted = System.nanoTime()
            try {
                for (image in images) assertNotNull(book.resources.open(image.resource), "${file.name}: ${image.resource}")
            } finally {
                Fb2Parser.documentCache(file).delete()
            }
            val imageMillis = (System.nanoTime() - imagesStarted) / 1_000_000
            println(
                "${file.name}: \"${book.meta.title}\" by ${book.meta.authors}, ${book.chapters.size} chapters, " +
                    "${book.toc.size} toc entries, ${book.length} chars, largest block $largestBlock, $millis ms, " +
                    "${images.size} images in $imageMillis ms",
            )
            book.chapters.take(3).forEachIndexed { i, chapter ->
                println("  [$i] ${chapter.title}: " + chapter.blocks.take(4).joinToString(" | ") { it.toString().take(90) })
            }
            assertTrue(book.length > 1000, "${file.name} has almost no text")
        }
    }
}
