package app.inkmode

import android.content.res.AssetManager
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Bundled variable fonts turned into real families, so bold and italic in the text use the
 * font's own weights instead of synthetic ones.
 *
 * The font files are stored uncompressed in the APK (`noCompress` in the build) and mapped from
 * it, each once: every weight of the page and of the interface shares the one mapping, so the fonts
 * cost no heap or native copy, only pages of the APK the system can drop and read back.
 */
class Fonts(private val assets: AssetManager, val custom: CustomFonts) {

    /** The page's typeface: the reader's own font while one is chosen and still there, else the bundled choice. */
    fun pageTypeface(appearance: Appearance): Typeface = appearance.customFont?.let(custom::typeface) ?: typeface(appearance.font)


    private val files = mutableMapOf<String, ByteBuffer>()
    private val page = mutableMapOf<FontChoice, Typeface>()
    private val ui = mutableMapOf<FontChoice, Typeface>()

    /** For the page: regular and bold, upright and italic. Thread-safe; the first call per font maps it, so make it off the main thread. */
    @Synchronized
    fun typeface(choice: FontChoice): Typeface = page.getOrPut(choice) {
        family(choice, uprightWeights = listOf(REGULAR, BOLD), italicWeights = listOf(REGULAR, BOLD))
    }

    /** For the interface, which also uses the medium and semi-bold weights. Thread-safe, as [typeface]. */
    @Synchronized
    fun interfaceTypeface(choice: FontChoice): Typeface = ui.getOrPut(choice) {
        family(choice, uprightWeights = listOf(REGULAR, MEDIUM, SEMI_BOLD, BOLD), italicWeights = listOf(REGULAR))
    }

    private fun family(choice: FontChoice, uprightWeights: List<Int>, italicWeights: List<Int>): Typeface {
        val (upright, italic, fallback) = when (choice) {
            FontChoice.LITERATA -> Triple("fonts/Literata.ttf", "fonts/Literata-Italic.ttf", "serif")
            FontChoice.SOURCE_SANS -> Triple("fonts/SourceSans3.ttf", "fonts/SourceSans3-Italic.ttf", "sans-serif")
        }
        val fonts = uprightWeights.map { font(upright, it, false) } + italicWeights.map { font(italic, it, true) }
        val family = FontFamily.Builder(fonts.first()).apply { fonts.drop(1).forEach(::addFont) }.build()
        return Typeface.CustomFallbackBuilder(family).setSystemFallback(fallback).build()
    }

    private fun font(path: String, weight: Int, isItalic: Boolean) = Font.Builder(file(path))
        .setWeight(weight)
        .setSlant(if (isItalic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
        .setFontVariationSettings("'wght' $weight")
        .build()

    /** The font file mapped from the APK; read into memory only if it was packed compressed after all. */
    private fun file(path: String): ByteBuffer = files.getOrPut(path) {
        try {
            assets.openFd(path).use { fd ->
                FileInputStream(fd.fileDescriptor).channel.use { channel ->
                    channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                }
            }
        } catch (e: FileNotFoundException) {
            // openFd refuses compressed assets.
            val bytes = assets.open(path).use { it.readBytes() }
            ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
        }
    }

    private companion object {
        const val REGULAR = 400
        const val MEDIUM = 500
        const val SEMI_BOLD = 600
        const val BOLD = 700
    }
}
