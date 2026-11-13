package app.inkmode.formats

import app.inkmode.model.Span
import app.inkmode.model.SpanStyle

/**
 * Spans without duplicates and without a superscript inside a footnote marker. Books mark notes as
 * `<a epub:type="noteref"><sup>1</sup></a>` or the FB2 equivalent; the marker is already shown as
 * superscript, and keeping both would raise and shrink the number twice.
 */
internal fun List<Span>.withoutStackedSuperscript(): List<Span> {
    val refs = filter { it.style == SpanStyle.FOOTNOTE_REF }
    val distinct = distinct()
    if (refs.isEmpty()) return distinct
    return distinct.filterNot { s -> s.style == SpanStyle.SUPERSCRIPT && refs.any { it.start <= s.start && s.end <= it.end } }
}
