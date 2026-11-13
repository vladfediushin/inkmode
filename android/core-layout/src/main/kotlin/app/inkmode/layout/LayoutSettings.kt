package app.inkmode.layout

import android.graphics.Typeface

/** Everything that changes where lines break. A new value means the book is paginated again. */
data class LayoutSettings(
    /** Text area, without margins. */
    val pageWidth: Int,
    val pageHeight: Int,
    val textSizePx: Float,
    val lineSpacing: Float,
    val typeface: Typeface,
    /** Hyphenation plus justification instead of the default ragged right. */
    val justify: Boolean = false,
)
