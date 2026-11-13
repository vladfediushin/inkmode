package app.inkmode

/** The two volume buttons, by where they sit, not by what they do in a book. */
enum class VolumeButton { UP, DOWN }

/**
 * The check of the volume buttons, in the intro and in Settings. It does not say which button goes
 * forward: the first one pressed does, the other one goes back, so the check also sets the
 * direction. Then both together, which open the menu when the page answers the buttons only; a
 * single rocker cannot do that, and that step can be skipped.
 *
 * [page] is the number on the pictured page: each press turns it as it would turn a book's.
 */
data class ButtonCheck(
    val forward: VolumeButton? = null,
    val back: VolumeButton? = null,
    val both: Both = Both.WAITING,
    /** The button already taken for forward was pressed again while waiting for the back one. */
    val sameButton: Boolean = false,
    val page: Int = 1,
    private val held: Set<VolumeButton> = emptySet(),
) {
    enum class Both { WAITING, WORK, SKIPPED }

    enum class Stage { FORWARD, BACK, BOTH, DONE }

    val stage: Stage
        get() = when {
            forward == null -> Stage.FORWARD
            back == null -> Stage.BACK
            both == Both.WAITING -> Stage.BOTH
            else -> Stage.DONE
        }

    /** A button went down (its first event, not a repeat). */
    fun down(button: VolumeButton): ButtonCheck {
        val now = held + button
        return when (stage) {
            Stage.FORWARD -> copy(forward = button, page = page + 1, held = now)
            Stage.BACK ->
                if (button == forward) copy(sameButton = true, held = now)
                else copy(back = button, sameButton = false, page = (page - 1).coerceAtLeast(1), held = now)
            Stage.BOTH -> if (now.size == 2) copy(both = Both.WORK, held = now) else copy(held = now)
            // Checked: the buttons turn the pictured page as they will turn a book's.
            Stage.DONE -> copy(page = if (button == forward) page + 1 else (page - 1).coerceAtLeast(1), held = now)
        }
    }

    fun up(button: VolumeButton): ButtonCheck = copy(held = held - button)

    /** Both together could not be pressed: the menu stays with a tap or the back gesture. */
    fun skipBoth(): ButtonCheck = if (stage == Stage.BOTH) copy(both = Both.SKIPPED) else this

    /** Forgets buttons whose release will not come here (the window lost focus). */
    fun release(): ButtonCheck = copy(held = emptySet())
}
