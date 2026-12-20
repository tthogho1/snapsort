package com.snapsort.camera

import com.snapsort.inference.TargetHit

/**
 * When to take an auto-capture photo (O-05): once per appearance of a target.
 *
 * - [State.WATCHING]: waits for a target in [framesToFire] frames in a row, then fires.
 * - [State.WAITING_FOR_ABSENCE]: after firing, waits until no target has been seen for
 *   [rearmMillis] (and at least [framesToRearm] frames in a row), so the object still in view is
 *   not photographed again. Time, not only frames: detections flicker for a few frames at a time
 *   (seen on the emulator: ~0.5 s gaps), and the frame rate depends on the device.
 *
 * A frame seen while a capture is still saving (`busy`) neither fires nor counts toward firing.
 * A fired capture that fails to save also waits for absence: retrying at once would repeat the same
 * failure (e.g. a lost folder permission) every few frames.
 * Pure Kotlin and not thread-safe: the analyzer calls it from its one thread.
 */
class AutoCaptureTrigger(
    private val framesToFire: Int = FRAMES_TO_FIRE,
    private val framesToRearm: Int = FRAMES_TO_REARM,
    private val rearmMillis: Long = REARM_MILLIS,
) {
    enum class State { WATCHING, WAITING_FOR_ABSENCE }

    init {
        require(framesToFire >= 1 && framesToRearm >= 1 && rearmMillis >= 0)
    }

    var state: State = State.WATCHING
        private set

    private var seen = 0
    private var missed = 0
    private var lastSeenAt = 0L

    /**
     * Feeds one analyzed frame.
     * @param hit the target found in the frame, or null.
     * @param busy a capture (manual or auto) is still saving.
     * @param nowMillis a monotonic time of the frame (e.g. `SystemClock.elapsedRealtime()`).
     * @return the hit to photograph now, or null.
     */
    fun onFrame(
        hit: TargetHit?,
        busy: Boolean,
        nowMillis: Long,
    ): TargetHit? {
        when (state) {
            State.WATCHING -> {
                if (hit == null || busy) {
                    seen = 0
                    return null
                }
                if (++seen < framesToFire) return null
                seen = 0
                missed = 0
                lastSeenAt = nowMillis
                state = State.WAITING_FOR_ABSENCE
                return hit
            }

            State.WAITING_FOR_ABSENCE -> {
                if (hit != null) {
                    missed = 0
                    lastSeenAt = nowMillis
                } else if (++missed >= framesToRearm && nowMillis - lastSeenAt >= rearmMillis) {
                    missed = 0
                    state = State.WATCHING
                }
                return null
            }
        }
    }

    /** Back to [State.WATCHING] with no history (auto-capture switched on, targets changed). */
    fun reset() {
        state = State.WATCHING
        seen = 0
        missed = 0
    }

    companion object {
        /** A target must be seen in this many frames in a row (fewer false triggers). */
        const val FRAMES_TO_FIRE = 2

        /** A target counts as gone after this many frames without it (no re-trigger on flicker). */
        const val FRAMES_TO_REARM = 3

        /** ...and for at least this long (no re-trigger on flicker, whatever the frame rate). */
        const val REARM_MILLIS = 2_000L
    }
}
