package app.inkmode.formats

import org.mozilla.universalchardet.UniversalDetector
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Decodes plain-text books. Many older files, especially Russian ones, are in CP1251 or KOI8-R,
 * so the encoding is detected rather than assumed.
 */
object TextDecoder {

    fun decode(bytes: ByteArray): String {
        bomCharset(bytes)?.let { (charset, bomSize) ->
            return String(bytes, bomSize, bytes.size - bomSize, charset)
        }
        strictUtf8(bytes)?.let { return it }
        return String(bytes, detect(bytes))
    }

    fun hasUtf16Bom(bytes: ByteArray): Boolean = bomCharset(bytes)?.first?.name()?.startsWith("UTF-16") == true

    /** The charset a byte order mark names, and the size of the mark. */
    internal fun bomCharset(b: ByteArray): Pair<Charset, Int>? = when {
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
        else -> null
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        null
    }

    private fun detect(bytes: ByteArray): Charset {
        val detector = UniversalDetector()
        detector.handleData(bytes, 0, minOf(bytes.size, DETECT_LIMIT))
        detector.dataEnd()
        val name = detector.detectedCharset
        return if (name != null && Charset.isSupported(name)) Charset.forName(name) else FALLBACK
    }

    private const val DETECT_LIMIT = 256 * 1024
    private val FALLBACK: Charset = Charset.forName("windows-1252")
}
