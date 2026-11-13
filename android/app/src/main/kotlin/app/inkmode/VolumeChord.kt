package app.inkmode

/**
 * The volume keys when they are the page's only controls: each turns a page, both pressed together
 * open the menu. A press waits up to [WAIT_MS] for the other key before it turns (or turns at once
 * when released sooner), so a chord does not turn a page on its way to the menu.
 *
 * [post] runs an action after a delay and returns what cancels it.
 */
class VolumeChord(
    private val post: (delayMs: Long, action: () -> Unit) -> () -> Unit,
    private val onTurn: (forward: Boolean) -> Unit,
    private val onChord: () -> Unit,
) {
    private val held = mutableSetOf<Boolean>()
    private var cancelTurn: (() -> Unit)? = null
    private var turnForward = false
    /** Both keys went down together; nothing more happens until both are up. */
    private var chorded = false

    /** A key went down (its first event, not a repeat). */
    fun down(forward: Boolean) {
        held += forward
        if (held.size == 2) {
            if (!chorded) {
                chorded = true
                dropTurn()
                onChord()
            }
            return
        }
        if (chorded) return
        dropTurn()
        turnForward = forward
        cancelTurn = post(WAIT_MS) {
            cancelTurn = null
            onTurn(forward)
        }
    }

    /** A key came up; returns whether it was one this chord was following. */
    fun up(forward: Boolean): Boolean {
        val was = held.remove(forward)
        if (cancelTurn != null && turnForward == forward) {
            dropTurn()
            onTurn(forward)
        }
        if (held.isEmpty()) chorded = false
        return was
    }

    /** Forgets keys whose release will not come here (the window lost focus, the page closed). */
    fun reset() {
        dropTurn()
        held.clear()
        chorded = false
    }

    private fun dropTurn() {
        cancelTurn?.invoke()
        cancelTurn = null
    }

    companion object {
        /** How far apart two presses still count as together: people press a pair within about a tenth of a second. */
        const val WAIT_MS = 150L
    }
}
