package app.inkmode

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeChordTest {

    private val events = mutableListOf<String>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val chord = VolumeChord(
        post = { delay, action ->
            val timer = delay to action
            timers += timer
            { timers.remove(timer) }
        },
        onTurn = { events += if (it) "forward" else "back" },
        onChord = { events += "menu" },
    )

    private fun fireTimers() {
        val due = timers.toList()
        timers.clear()
        due.forEach { it.second() }
    }

    @Test
    fun quickPressTurnsOnRelease() {
        chord.down(forward = true)
        assertEquals(emptyList<String>(), events)
        chord.up(forward = true)
        assertEquals(listOf("forward"), events)
        fireTimers()
        assertEquals(listOf("forward"), events)
    }

    @Test
    fun heldPressTurnsAfterTheWait() {
        chord.down(forward = false)
        assertEquals(VolumeChord.WAIT_MS, timers.single().first)
        fireTimers()
        assertEquals(listOf("back"), events)
        chord.up(forward = false)
        assertEquals(listOf("back"), events)
    }

    @Test
    fun bothTogetherOpenTheMenuWithoutTurning() {
        chord.down(forward = true)
        chord.down(forward = false)
        chord.up(forward = true)
        chord.up(forward = false)
        fireTimers()
        assertEquals(listOf("menu"), events)
    }

    @Test
    fun chordFiresOnceUntilBothAreUp() {
        chord.down(forward = true)
        chord.down(forward = false)
        chord.up(forward = false)
        chord.down(forward = false)
        chord.up(forward = true)
        chord.up(forward = false)
        assertEquals(listOf("menu"), events)
        chord.down(forward = true)
        chord.up(forward = true)
        assertEquals(listOf("menu", "forward"), events)
    }

    @Test
    fun resetForgetsAHeldKey() {
        chord.down(forward = true)
        chord.reset()
        chord.down(forward = false)
        chord.up(forward = false)
        assertEquals(listOf("back"), events)
    }
}
