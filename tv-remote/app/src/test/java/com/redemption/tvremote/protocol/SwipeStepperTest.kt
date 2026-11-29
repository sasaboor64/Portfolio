package com.redemption.tvremote.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeStepperTest {
    private val density = 2.6f // a typical phone
    private fun stepper(sensitivity: String = "medium") =
        SwipeStepper(SwipeStepper.STEP_DP.getValue(sensitivity) * density, SwipeStepper.FLICK_MIN_DP * density)

    /** Swipes [distanceDp] to the right over [durationMs], with touch events every 16 ms. */
    private fun swipe(s: SwipeStepper, distanceDp: Float, durationMs: Long, dy: Float = 0f): List<Int> {
        val keys = mutableListOf<Int>()
        s.start(0)
        val frames = (durationMs / 16).coerceAtLeast(1)
        val perFrame = distanceDp * density / frames
        for (i in 1..frames) s.move(perFrame, dy * density / frames, i * 16)?.let(keys::add)
        s.end(frames * 16)?.let(keys::add)
        return keys
    }

    @Test fun quickFlickMovesExactlyOneTile() {
        assertEquals(listOf(KeyCode.DPAD_RIGHT), swipe(stepper(), 20f, 80))
    }

    @Test fun fastLongSwipeNoLongerFiresABurst() {
        // A fast 3 cm swipe in 150 ms used to send ~6 steps; now at most 2.
        val keys = swipe(stepper(), 120f, 150)
        assertTrue("got ${keys.size} steps", keys.size in 1..2)
    }

    @Test fun slowDragMovesOneTilePerStepLength() {
        // 4 step-lengths dragged slowly (1.2 s) gives about 4 steps.
        val keys = swipe(stepper(), 52f * 3.6f, 1200)
        assertTrue("got ${keys.size} steps", keys.size in 3..4)
        assertTrue(keys.all { it == KeyCode.DPAD_RIGHT })
    }

    @Test fun tinyJitterIsNotAStep() {
        assertTrue(swipe(stepper(), 4f, 60).isEmpty())
    }

    @Test fun diagonalDoesNotGuess() {
        // Equal right and down movement: no step until one direction clearly wins.
        val keys = swipe(stepper(), 25f, 400, dy = 25f)
        assertTrue(keys.isEmpty() || keys.size == 1)
    }

    @Test fun sensitivityChangesStepLength() {
        val low = swipe(stepper("low"), 200f, 1600).size
        val high = swipe(stepper("high"), 200f, 1600).size
        assertTrue("low=$low high=$high", high > low)
    }

    @Test fun pauseDoesNotBankSteps() {
        val s = stepper()
        s.start(0)
        // Drag a long way within one frame (as after a stutter): only one step results.
        val k1 = s.move(300f * density, 0f, 16)
        val k2 = s.move(0f, 0f, 400)
        assertEquals(KeyCode.DPAD_RIGHT, k1)
        assertEquals(null, k2)
    }
}
