package app.inkmode.formats

import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.Position
import app.inkmode.model.ResourceProvider
import app.inkmode.model.TocEntry
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile

/** EPUB 2 and 3: metadata from the OPF, reading order from the spine, contents from nav or NCX. */
object EpubParser {

    const val CONTAINER_PATH = "META-INF/container.xml"

    fun parse(file: File, fallbackTitle: String): Book = try {
        ZipFile(file).use { zip -> Reader(zip, file, fallbackTitle).read() }
    } catch (e: BookParseException) {
        throw e
    } catch (e: Exception) {
        throw BookParseException("Broken EPUB: ${e.message}", e)
    }

    private class ManifestItem(val path: String, val mediaType: String, val properties: String)

    /** Where one spine document ended up: it may be split into several chapters. */
    private class SpineDoc(val path: String, val firstChapter: Int, val partStarts: List<Int>, val anchors: Map<String, Int>)

    private class Reader(private val zip: ZipFile, private val file: File, private val fallbackTitle: String) {

        private val budget = ReadBudget()

        fun read(): Book {
            val container = xml(CONTAINER_PATH) ?: throw BookParseException("No container.xml")
            val opfPath = container.selectFirst("rootfile")?.attr("full-path")?.takeIf { it.isNotEmpty() }
                ?: throw BookParseException("No package document")
            val opf = xml(opfPath) ?: throw BookParseException("Missing $opfPath")
            val opfDir = dirOf(opfPath)

            val manifest = opf.select("manifest > item").associate { item ->
                item.attr("id") to ManifestItem(
                    path = resolvePath(opfDir, item.attr("href")),
                    mediaType = item.attr("media-type"),
                    properties = item.attr("properties"),
                )
            }

            val chapters = mutableListOf<Chapter>()
            val docs = mutableListOf<SpineDoc>()
            val noteRefs = mutableSetOf<String>()
            for (path in spinePaths(opf, manifest)) {
                val html = text(path) ?: continue
                val body = parseHtml(html).body() ?: continue
                // A bare "#id" points into this same document.
                val converted = HtmlToBlocks { href -> if (href.startsWith('#')) path + href else resolvePath(dirOf(path), href) }.convert(body)
                noteRefs += converted.noteRefs
                if (converted.blocks.isEmpty()) continue
                val parts = ChapterSplitter.split(converted.blocks)
                docs += SpineDoc(path, chapters.size, parts.map { it.first }, converted.anchors)
                for (range in parts) chapters += Chapter(null, converted.blocks.subList(range.first, range.last + 1).toList())
            }
            if (chapters.isEmpty()) throw BookParseException("EPUB has no readable content")

            val toc = readToc(opf, manifest, docs)
            val titled = chapters.mapIndexed { index, chapter ->
                val title = toc.firstOrNull { it.position.chapter == index && it.position.block == 0 }?.title
                    ?: firstHeading(chapter)
                Chapter(title, chapter.blocks)
            }

            val meta = BookMeta(
                title = opf.selectFirst("metadata > dc|title, metadata > title")?.text()?.trim()?.ifEmpty { null } ?: fallbackTitle,
                authors = opf.select("metadata > dc|creator, metadata > creator").map { it.text().trim() }.filter { it.isNotEmpty() },
                language = opf.selectFirst("metadata > dc|language, metadata > language")?.text()?.trim()?.ifEmpty { null },
                cover = coverPath(opf, manifest),
            )
            val notes = noteRefs.mapNotNull { ref -> positionOf(ref, docs, strict = true)?.let { ref to it } }.toMap()
            return Book(meta, titled, toc, resources(file), notes)
        }

        /**
         * The cover image: marked as such in EPUB 3, named by a meta in EPUB 2, or failing both an
         * image whose id or file name says "cover".
         */
        private fun coverPath(opf: Document, manifest: Map<String, ManifestItem>): String? {
            val images = manifest.filterValues { it.mediaType.startsWith("image/") }
            val marked = images.values.firstOrNull { "cover-image" in it.properties.split(' ') }
            val named = opf.select("metadata > meta[name=cover]").firstNotNullOfOrNull { images[it.attr("content")] }
            val guessed = images.entries.firstOrNull { (id, item) ->
                id.contains("cover", ignoreCase = true) || item.path.substringAfterLast('/').contains("cover", ignoreCase = true)
            }?.value
            return (marked ?: named ?: guessed)?.path
        }

        /** Linear documents first, then non-linear ones (often footnotes) so their text is not lost. */
        private fun spinePaths(opf: Document, manifest: Map<String, ManifestItem>): List<String> {
            val refs = opf.select("spine > itemref")
            val (linear, nonLinear) = refs.partition { it.attr("linear") != "no" }
            return (linear + nonLinear)
                .mapNotNull { manifest[it.attr("idref")] }
                .filter { it.mediaType.contains("html") }
                .map { it.path }
                .distinct()
        }

        private fun readToc(opf: Document, manifest: Map<String, ManifestItem>, docs: List<SpineDoc>): List<TocEntry> {
            val entries = mutableListOf<Pair<String, Pair<String, Int>>>() // href → (title, level)
            val navItem = manifest.values.firstOrNull { "nav" in it.properties.split(' ') }
            if (navItem != null) {
                text(navItem.path)?.let { readNav(parseHtml(it), dirOf(navItem.path), entries) }
            }
            if (entries.isEmpty()) {
                val ncxId = opf.selectFirst("spine")?.attr("toc")
                val ncx = manifest[ncxId] ?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
                if (ncx != null) xml(ncx.path)?.let { readNcx(it, dirOf(ncx.path), entries) }
            }
            return entries.mapNotNull { (href, info) ->
                positionOf(href, docs)?.let { TocEntry(info.first, it, info.second) }
            }
        }

        private fun readNav(doc: Document, dir: String, out: MutableList<Pair<String, Pair<String, Int>>>) {
            val navs = doc.select("nav")
            val toc = navs.firstOrNull { "toc" in it.attr("epub:type") } ?: navs.firstOrNull() ?: return
            fun walk(list: Element, level: Int) {
                if (level > MAX_TOC_DEPTH) return
                for (li in list.children().filter { it.normalName() == "li" }) {
                    val link = li.children().firstOrNull { it.normalName() == "a" }
                    val title = (link ?: li.children().firstOrNull { it.normalName() == "span" })?.text()?.trim().orEmpty()
                    if (link != null && title.isNotEmpty()) out += resolvePath(dir, link.attr("href")) to (title to level)
                    li.children().firstOrNull { it.normalName() == "ol" }?.let { walk(it, level + 1) }
                }
            }
            toc.selectFirst("ol")?.let { walk(it, 0) }
        }

        private fun readNcx(doc: Document, dir: String, out: MutableList<Pair<String, Pair<String, Int>>>) {
            fun walk(parent: Element, level: Int) {
                if (level > MAX_TOC_DEPTH) return
                for (point in parent.children().filter { it.normalName() == "navpoint" }) {
                    val title = point.selectFirst("navLabel text, navlabel text")?.text()?.trim().orEmpty()
                    val src = point.selectFirst("content")?.attr("src").orEmpty()
                    if (title.isNotEmpty() && src.isNotEmpty()) out += resolvePath(dir, src) to (title to level)
                    walk(point, level + 1)
                }
            }
            doc.selectFirst("navMap, navmap")?.let { walk(it, 0) }
        }

        /** With [strict], an anchor that is not found gives null instead of the start of its document. */
        private fun positionOf(href: String, docs: List<SpineDoc>, strict: Boolean = false): Position? {
            val path = href.substringBefore('#')
            val fragment = href.substringAfter('#', "")
            val doc = docs.firstOrNull { it.path == path } ?: return null
            val block = if (fragment.isEmpty()) 0 else doc.anchors[fragment] ?: if (strict) return null else 0
            val part = doc.partStarts.indexOfLast { it <= block }.coerceAtLeast(0)
            return Position(doc.firstChapter + part, block - doc.partStarts[part], 0)
        }

        private fun firstHeading(chapter: Chapter): String? =
            chapter.blocks.firstNotNullOfOrNull { (it as? app.inkmode.model.Block.Heading)?.text?.replace('\n', ' ') }

        private fun bytes(path: String): ByteArray? {
            val entry = zip.getEntry(path) ?: return null
            val bytes = zip.getInputStream(entry).use { it.readBounded(Limits.DOCUMENT_BYTES, path, entry.size) }
            budget.spend(bytes.size.toLong())
            return bytes
        }

        private fun text(path: String): String? = bytes(path)?.let { TextDecoder.decode(it) }

        private fun xml(path: String): Document? = text(path)?.let { Jsoup.parse(it, "", Parser.xmlParser()) }
    }

    /** XHTML should be well-formed XML; if a sloppy file breaks the XML parser, the HTML parser still copes. */
    private fun parseHtml(source: String): Document {
        val doc = Jsoup.parse(source, "", Parser.xmlParser())
        return if (doc.selectFirst("body") != null) doc.also { it.outputSettings().prettyPrint(false) } else Jsoup.parse(source)
    }

    private fun Document.body(): Element? = selectFirst("body")

    private fun dirOf(path: String) = path.substringBeforeLast('/', "")

    /** Resolves an href against a directory inside the archive, keeping any #fragment. */
    internal fun resolvePath(dir: String, href: String): String {
        val fragment = href.substringAfter('#', "")
        val encoded = href.substringBefore('#')
        // A stray '%', as in "100%.png", is not an escape: such hrefs are meant literally.
        val raw = try {
            URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            encoded
        }
        val parts = ArrayDeque<String>()
        if (!raw.startsWith("/")) dir.split('/').filter { it.isNotEmpty() }.forEach { parts.addLast(it) }
        for (segment in raw.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(segment)
            }
        }
        val path = parts.joinToString("/")
        return if (fragment.isEmpty()) path else "$path#$fragment"
    }

    /** Images of an EPUB [file], for a book restored from [BookStore] rather than parsed. */
    fun resources(file: File): ResourceProvider = ZipResources(file)

    /**
     * Images are read from the archive on demand, so the book does not hold them in memory.
     * An image over [Limits.IMAGE_BYTES] is treated as missing rather than risking memory in layout or drawing.
     *
     * The archive is opened per read on purpose: a provider has no owner to close it, an archive left open
     * until finalization is reported as a leak by StrictMode and keeps a deleted book's file alive, and reads
     * happen off the UI thread (layout, prefetch and the renderer's decode thread), where opening is cheap.
     */
    internal class ZipResources(private val file: File) : ResourceProvider {
        override fun open(path: String): ByteArray? = try {
            ZipFile(file).use { zip ->
                zip.getEntry(path)?.let { e -> zip.getInputStream(e).use { it.readBounded(Limits.IMAGE_BYTES, path, e.size) } }
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** Contents nested deeper than this are dropped: real books nest a few levels, and recursion needs stack. */
    private const val MAX_TOC_DEPTH = 32
}
