package com.redemption.tvremote.protocol

import kotlin.math.abs

/**
 * Turns finger movement on the trackpad into D-pad steps.
 *
 * Tuned so one deliberate swipe moves a predictable number of tiles:
 * - the first step needs [firstStepPx] of travel, later ones [stepPx] each;
 * - at most one step per [minIntervalMs], and travel is never "banked" beyond one
 *   step, so a fast swipe can't fire a burst of steps and overshoot;
 * - a quick short flick that never reached a step still moves exactly one tile;
 * - a step goes in a direction only when that axis clearly dominates (diagonal
 *   movement waits instead of guessing).
 */
class SwipeStepper(
    var stepPx: Float,
    private val flickMinPx: Float,
    private val minIntervalMs: Long = 120,
    private val flickMaxMs: Long = 300,
) {
    private val firstStepPx get() = stepPx * 0.6f

    private var accX = 0f
    private var accY = 0f
    private var totalX = 0f
    private var totalY = 0f
    private var steps = 0
    private var startedAt = 0L
    private var lastStepAt = Long.MIN_VALUE / 2

    fun start(now: Long) {
        accX = 0f; accY = 0f; totalX = 0f; totalY = 0f
        steps = 0
        startedAt = now
        lastStepAt = Long.MIN_VALUE / 2
    }

    /** Finger moved by ([dx], [dy]) px. Returns the key to send, if any. */
    fun move(dx: Float, dy: Float, now: Long): Int? {
        accX += dx; accY += dy
        totalX += dx; totalY += dy
        val threshold = if (steps == 0) firstStepPx else stepPx
        // Never bank more than one step's worth of travel: no bursts after a pause.
        val cap = threshold * 1.25f
        accX = accX.coerceIn(-cap, cap)
        accY = accY.coerceIn(-cap, cap)

        val horizontal = abs(accX) >= abs(accY)
        val main = if (horizontal) accX else accY
        val other = if (horizontal) accY else accX
        if (abs(main) < threshold) return null
        if (abs(other) * 1.5f > abs(main)) return null // too diagonal to tell
        if (now - lastStepAt < minIntervalMs) return null

        val key = when {
            horizontal && main > 0 -> KeyCode.DPAD_RIGHT
            horizontal -> KeyCode.DPAD_LEFT
            main > 0 -> KeyCode.DPAD_DOWN
            else -> KeyCode.DPAD_UP
        }
        if (horizontal) { accX -= Math.signum(accX) * threshold; accY = 0f }
        else { accY -= Math.signum(accY) * threshold; accX = 0f }
        steps++
        lastStepAt = now
        return key
    }

    /** Finger lifted. Returns a key for a quick flick that produced no step yet. */
    fun end(now: Long): Int? {
        if (steps > 0 || now - startedAt > flickMaxMs) return null
        val ax = abs(totalX); val ay = abs(totalY)
        if (maxOf(ax, ay) < flickMinPx) return null
        return if (ax >= ay) (if (totalX > 0) KeyCode.DPAD_RIGHT else KeyCode.DPAD_LEFT)
        else (if (totalY > 0) KeyCode.DPAD_DOWN else KeyCode.DPAD_UP)
    }

    /** True once the finger has travelled far enough that this isn't a tap. */
    fun moved(slopPx: Float) = maxOf(abs(totalX), abs(totalY)) > slopPx

    companion object {
        /** Step length in dp for the Low / Medium / High sensitivity settings. */
        val STEP_DP = mapOf("low" to 72f, "medium" to 52f, "high" to 38f)
        const val FLICK_MIN_DP = 14f
    }
}
