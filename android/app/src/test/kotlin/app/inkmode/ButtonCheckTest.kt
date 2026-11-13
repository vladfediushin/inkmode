package app.inkmode

import app.inkmode.ButtonCheck.Both
import app.inkmode.ButtonCheck.Stage
import app.inkmode.VolumeButton.DOWN
import app.inkmode.VolumeButton.UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonCheckTest {

    private fun ButtonCheck.press(button: VolumeButton) = down(button).up(button)

    @Test
    fun theFirstPressedGoesForwardTheOtherBack() {
        val check = ButtonCheck().press(UP).press(DOWN)
        assertEquals(UP, check.forward)
        assertEquals(DOWN, check.back)
        assertEquals(Stage.BOTH, check.stage)
    }

    @Test
    fun theSameButtonTwiceIsNotTakenForBack() {
        val check = ButtonCheck().press(DOWN).press(DOWN)
        assertEquals(Stage.BACK, check.stage)
        assertTrue(check.sameButton)
        val fixed = check.press(UP)
        assertEquals(UP, fixed.back)
        assertFalse(fixed.sameButton)
    }

    @Test
    fun bothMustBeDownAtOnce() {
        val waiting = ButtonCheck().press(DOWN).press(UP).press(DOWN).press(UP)
        assertEquals(Stage.BOTH, waiting.stage)
        val done = waiting.down(DOWN).down(UP)
        assertEquals(Both.WORK, done.both)
        assertEquals(Stage.DONE, done.stage)
    }

    @Test
    fun bothCanBeSkipped() {
        val check = ButtonCheck().press(DOWN).press(UP).skipBoth()
        assertEquals(Both.SKIPPED, check.both)
        assertEquals(Stage.DONE, check.stage)
    }

    @Test
    fun skippingBothBeforeItsTurnDoesNothing() {
        assertEquals(Stage.FORWARD, ButtonCheck().skipBoth().stage)
    }

    @Test
    fun thePictureTurnsAsTheBookWould() {
        val check = ButtonCheck().press(DOWN)
        assertEquals(2, check.page)
        val back = check.press(UP)
        assertEquals(1, back.page)
        // Done: forward turns on, back turns back, never before the first page.
        val done = back.skipBoth().press(DOWN).press(DOWN).press(UP)
        assertEquals(2, done.page)
        assertEquals(1, done.press(UP).press(UP).page)
    }

    @Test
    fun aKeptButtonFromBeforeCountsForBoth() {
        // Forward still held when the back one goes down, then both are held: not yet the both step.
        val check = ButtonCheck().down(DOWN).down(UP)
        assertEquals(Stage.BOTH, check.stage)
        assertEquals(Both.WAITING, check.both)
        // Released and pressed together again: that is the both step.
        val done = check.up(DOWN).up(UP).down(UP).down(DOWN)
        assertEquals(Both.WORK, done.both)
    }

    @Test
    fun releaseForgetsHeldButtons() {
        val check = ButtonCheck().press(DOWN).press(UP).down(DOWN).release().down(UP)
        assertEquals(Both.WAITING, check.both)
    }
}
