package app.inkmode

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Every interface language has every string: a missing one shows in English in the middle of the screen. */
class TranslationsTest {

    private val modules = listOf("src/main/res", "../core-mode/src/main/res")
    private val languageDir = Regex("""values-([a-z]{2})(-r[A-Z]{2})?""")
    private val placeholder = Regex("""%(\d+\$)?[sd]""")

    private fun languages(res: File) = res.listFiles { f -> f.isDirectory && f.name.matches(languageDir) }.orEmpty().sortedBy { it.name }

    /** Name → its texts with their quantity: one for a string (quantity ""), one per quantity for plurals. Untranslatable strings are left out. */
    private fun texts(dir: File): Map<String, List<Pair<String, String>>> {
        val result = mutableMapOf<String, List<Pair<String, String>>>()
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        for (file in dir.listFiles { f -> f.name.endsWith(".xml") }.orEmpty()) {
            val root = builder.parse(file).documentElement
            val children = root.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                if (node.getAttribute("translatable") == "false") continue
                val name = node.getAttribute("name")
                result[name] = when (node.tagName) {
                    "string" -> listOf("" to node.textContent)
                    "plurals" -> node.getElementsByTagName("item").let { items ->
                        (0 until items.length).map { (items.item(it) as Element).let { item -> item.getAttribute("quantity") to item.textContent } }
                    }
                    else -> continue
                }
            }
        }
        return result
    }

    private fun placeholders(text: String) = placeholder.findAll(text).map { it.value }.sorted().toList()

    @Test
    fun everyLanguageHasEveryString() {
        for (module in modules) {
            val res = File(module)
            val base = texts(File(res, "values")).keys
            val languages = languages(res)
            assertTrue("no languages in $res", languages.isNotEmpty())
            for (dir in languages) {
                val keys = texts(dir).keys
                assertTrue("${dir.path} misses ${base - keys}", (base - keys).isEmpty())
                assertTrue("${dir.path} has strings English does not: ${keys - base}", (keys - base).isEmpty())
            }
        }
    }

    /** A lost or extra %1$s either crashes the formatting or shows the wrong value. */
    @Test
    fun placeholdersMatchEnglish() {
        for (module in modules) {
            val res = File(module)
            val base = texts(File(res, "values"))
            for (dir in languages(res)) {
                for ((name, translated) in texts(dir)) {
                    val english = base[name] ?: continue
                    // Every quantity of a plural shows the number, like the English "other". Arabic spells out
                    // exactly 0, 1 and 2 in words ("دقيقتين", two minutes), as Android's own Arabic does.
                    val expected = placeholders(english.last().second)
                    for ((quantity, text) in translated) {
                        if (dir.name == "values-ar" && quantity in setOf("zero", "one", "two") && placeholders(text).isEmpty()) continue
                        assertEquals("${dir.name}/$name: \"$text\"", expected, placeholders(text))
                    }
                }
            }
        }
    }

    /** A translation outside localeFilters is silently stripped from the APK. */
    @Test
    fun localeFiltersMatchTranslations() {
        val gradle = File("build.gradle.kts").readText()
        val list = Regex("""localeFilters \+= listOf\(([^)]*)\)""").find(gradle)!!.groupValues[1]
        val filters = Regex(""""([^"]+)"""").findAll(list).map { it.groupValues[1] }.toSet()
        val dirs = languages(File("src/main/res")).map { it.name.removePrefix("values-") }.toSet() + "en"
        assertEquals(dirs.sorted(), filters.sorted())
        for (module in modules.drop(1)) {
            assertEquals(dirs - "en", languages(File(module)).map { it.name.removePrefix("values-") }.toSet())
        }
    }

    /** The system's language picker lists exactly the translations, by their BCP 47 tags ("tl" → "fil", "zh-rCN" → "zh-CN"). */
    @Test
    fun localeConfigListsEveryTranslation() {
        val config = File("src/main/res/xml/locales_config.xml").readText()
        val listed = Regex("""<locale android:name="([^"]+)"""").findAll(config).map { it.groupValues[1] }.toList()
        val tags = mapOf("in" to "id", "tl" to "fil")
        val expected = languages(File("src/main/res")).map { it.name.removePrefix("values-") }
            .map { tags[it] ?: it.replace("-r", "-") } + "en"
        assertEquals(expected.sorted(), listed.sorted())
    }
}
