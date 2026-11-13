package app.inkmode.model

sealed interface Block {
    /** Characters this block contributes to positions and progress. Non-text blocks count as one. */
    val length: Int

    data class Paragraph(
        val text: String,
        val spans: List<Span> = emptyList(),
        val kind: ParagraphKind = ParagraphKind.NORMAL,
    ) : Block {
        override val length: Int get() = text.length
    }

    data class Heading(
        val text: String,
        /** 1 is the largest; deeper levels are clamped to 3. */
        val level: Int = 1,
        val spans: List<Span> = emptyList(),
    ) : Block {
        override val length: Int get() = text.length
    }

    data class Image(
        /** Path for [ResourceProvider.open]. */
        val resource: String,
        val alt: String? = null,
    ) : Block {
        override val length: Int get() = 1
    }

    data object Separator : Block {
        override val length: Int get() = 1
    }

    /**
     * A whole page of a fixed-layout book (PDF, DjVu): the only block of its chapter. Its length
     * gives positions room to name how far down the page the reader is, in [FIXED_PAGE_UNITS].
     */
    data object FixedPage : Block {
        override val length: Int get() = FIXED_PAGE_UNITS
    }
}

/** How finely a position names a place down a fixed page: the page height is this many units. */
const val FIXED_PAGE_UNITS = 10_000

enum class ParagraphKind {
    NORMAL,
    QUOTE,
    EPIGRAPH,

    /** One line of verse: no first-line indent, never justified. */
    POEM,

    /** The first line of a stanza that follows another stanza: verse with a gap above. */
    POEM_STANZA,
    CENTERED,

    /**
     * The rest of a NORMAL paragraph cut into parts because it was too long to lay out at once:
     * set like the paragraph it continues, but without a first-line indent.
     */
    CONTINUATION,
}

/** Inline styling over [start, end) of the block text. */
data class Span(
    val start: Int,
    val end: Int,
    val style: SpanStyle,
    /** For a [SpanStyle.FOOTNOTE_REF]: the key of its note in [Book.notes], if the note was found. */
    val ref: String? = null,
)

enum class SpanStyle {
    ITALIC,
    BOLD,
    SUPERSCRIPT,

    /** A footnote marker. Shown as superscript; a tap on it shows the note. */
    FOOTNOTE_REF,

    /** Last so that ordinals already stored by `BookStore` keep their meaning. */
    SUBSCRIPT,
}
