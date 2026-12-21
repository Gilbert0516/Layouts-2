package com.dylan.remotepad.core.data.review

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReviewPromptRulesTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_000L * day

    private fun controllerSessions(
        times: Int,
        process: String,
        from: ReviewUsageState = ReviewUsageState(),
        thresholds: ReviewPromptRules.Thresholds = ReviewPromptRules.Thresholds(),
    ) = (1..times).fold(from) { state, _ -> ReviewPromptRules.onControllerSession(state, process, thresholds) }

    private fun should(state: ReviewUsageState, process: String = "p2", used: Boolean = false, at: Long = now, enabled: Boolean = true) =
        ReviewPromptRules.shouldPrompt(state, at, process, used, ReviewPromptRules.Policy(enabled = enabled))

    @Test
    fun `nothing used never prompts`() {
        assertFalse(should(ReviewUsageState()))
    }

    @Test
    fun `one controller session is not enough`() {
        val state = controllerSessions(1, "p1")
        assertFalse(state.eligible)
        assertFalse(should(state))
    }

    @Test
    fun `second controller session makes it eligible but not in the same process`() {
        val state = controllerSessions(2, "p1")
        assertTrue(state.eligible)
        assertEquals(ReviewPromptRules.SOURCE_CONTROLLER, state.eligibleSource)
        assertFalse(should(state, process = "p1"))
        assertTrue(should(state, process = "p2"))
    }

    @Test
    fun `stream milestone prompts on next cold start`() {
        val state = ReviewPromptRules.onStreamMilestone(ReviewUsageState(), "p1")
        assertEquals(ReviewPromptRules.SOURCE_STREAM, state.eligibleSource)
        assertFalse(should(state, process = "p1"))
        assertTrue(should(state, process = "p2"))
    }

    @Test
    fun `session already used in this process skips`() {
        val state = ReviewPromptRules.onStreamMilestone(ReviewUsageState(), "p1")
        assertFalse(should(state, process = "p2", used = true))
    }

    @Test
    fun `remote config off never prompts`() {
        val state = ReviewPromptRules.onStreamMilestone(ReviewUsageState(), "p1")
        assertFalse(should(state, enabled = false))
    }

    @Test
    fun `prompting clears eligibility and controller count`() {
        val prompted = ReviewPromptRules.onPrompted(controllerSessions(2, "p1"), now)
        assertFalse(prompted.eligible)
        assertEquals(0, prompted.controllerSessions)
        assertEquals(1, prompted.promptCount)
        assertFalse(should(prompted, process = "p3"))
    }

    @Test
    fun `second prompt needs condition again and cooldown passed`() {
        val first = ReviewPromptRules.onPrompted(ReviewPromptRules.onStreamMilestone(ReviewUsageState(), "p1"), now)
        // 條件再次達成，但還在冷卻期
        val again = controllerSessions(2, "p3", first)
        assertTrue(again.eligible)
        assertFalse(should(again, process = "p4", at = now + 59 * day))
        assertTrue(should(again, process = "p4", at = now + 60 * day))
    }

    @Test
    fun `clock moved backwards counts as cooldown`() {
        val first = ReviewPromptRules.onPrompted(ReviewUsageState(), now)
        val again = ReviewPromptRules.onStreamMilestone(first, "p3")
        assertFalse(should(again, process = "p4", at = now - day))
    }

    @Test
    fun `two prompts is the lifetime limit`() {
        var state = ReviewUsageState()
        repeat(2) { i ->
            state = ReviewPromptRules.onStreamMilestone(state, "a$i")
            state = ReviewPromptRules.onPrompted(state, now + i * 100 * day)
        }
        assertEquals(2, state.promptCount)
        // 用完額度後不再記資格
        state = ReviewPromptRules.onStreamMilestone(state, "a9")
        assertFalse(state.eligible)
        assertFalse(should(state.copy(eligibleProcess = "a9"), process = "b", at = now + 400 * day))
    }

    @Test
    fun `earliest eligibility is kept`() {
        val state = ReviewPromptRules.onStreamMilestone(ReviewUsageState(), "p1")
        val later = controllerSessions(2, "p2", state)
        assertEquals("p1", later.eligibleProcess)
        assertEquals(ReviewPromptRules.SOURCE_STREAM, later.eligibleSource)
    }
}

class ReviewThresholdsTest {

    @Test
    fun `defaults are five minutes and two sessions`() {
        val defaults = ReviewPromptRules.Thresholds()
        assertEquals(5 * 60_000L, defaults.streamMillis)
        assertEquals(2, defaults.controllerSessions)
    }

    @Test
    fun `remote values are used when positive`() {
        val thresholds = ReviewPromptRules.Thresholds.fromRemote(streamMinutes = 12, controllerSessions = 4)
        assertEquals(12 * 60_000L, thresholds.streamMillis)
        assertEquals(4, thresholds.controllerSessions)
    }

    @Test
    fun `zero or negative remote values fall back to defaults one by one`() {
        val zero = ReviewPromptRules.Thresholds.fromRemote(streamMinutes = 0, controllerSessions = -3)
        assertEquals(ReviewPromptRules.Thresholds(), zero)
        val mixed = ReviewPromptRules.Thresholds.fromRemote(streamMinutes = -1, controllerSessions = 7)
        assertEquals(ReviewPromptRules.STREAM_MILLIS, mixed.streamMillis)
        assertEquals(7, mixed.controllerSessions)
    }

    @Test
    fun `huge remote values do not overflow`() {
        val huge = ReviewPromptRules.Thresholds.fromRemote(streamMinutes = Long.MAX_VALUE, controllerSessions = Long.MAX_VALUE)
        assertTrue(huge.streamMillis > 0)
        assertEquals(Int.MAX_VALUE, huge.controllerSessions)
    }

    @Test
    fun `controller threshold comes from the parameter`() {
        val five = ReviewPromptRules.Thresholds(controllerSessions = 5)
        var state = ReviewUsageState()
        repeat(4) { state = ReviewPromptRules.onControllerSession(state, "p1", five) }
        assertFalse(state.eligible)
        state = ReviewPromptRules.onControllerSession(state, "p1", five)
        assertTrue(state.eligible)
    }
}

class StreamPlayClockTest {

    @Test
    fun `accumulates across pauses without resetting`() {
        val clock = StreamPlayClock()
        clock.resume(0)
        clock.pause(10 * 60_000L)
        // 重連期間不計
        assertEquals(10 * 60_000L, clock.elapsed(15 * 60_000L))
        clock.resume(15 * 60_000L)
        assertEquals(20 * 60_000L, clock.elapsed(25 * 60_000L))
    }

    @Test
    fun `repeated resume and pause are ignored`() {
        val clock = StreamPlayClock()
        clock.pause(5)
        clock.resume(100)
        clock.resume(200)
        clock.pause(300)
        clock.pause(400)
        assertEquals(200, clock.elapsed(1_000))
        clock.reset()
        assertEquals(0, clock.elapsed(2_000))
        assertFalse(clock.running)
    }
}
