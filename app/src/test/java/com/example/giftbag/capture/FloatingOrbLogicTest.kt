package com.example.giftbag.capture

import com.example.giftbag.data.FloatingOrbConfig
import com.example.giftbag.data.FloatingShortcutAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingOrbLogicTest {
    @Test
    fun dialDisplayOverOneMinuteShowsMinutesAndSecondsArc() {
        val display = FloatingOrbLogic.computeDialDisplay(
            sessionState = MonitorSessionState.Idle,
            fastestRemainingMs = 5 * 60_000L + 30_000L,
            nowElapsed = 1000L,
        )
        assertEquals("5", display.centerText)
        assertEquals(180f, display.sweepDegrees, 0.5f)
        assertEquals(OrbTone.GREEN, display.tone)
        assertTrue(display.hasActiveCountdown)
    }

    @Test
    fun dialDisplayExactMinuteAndSubMinuteColors() {
        val exact = FloatingOrbLogic.computeDialDisplay(
            sessionState = MonitorSessionState.Idle,
            fastestRemainingMs = 5 * 60_000L,
            nowElapsed = 0L,
        )
        assertEquals("5", exact.centerText)
        assertEquals(360f, exact.sweepDegrees, 0.5f)
        assertEquals(OrbTone.GREEN, exact.tone)

        val amber = FloatingOrbLogic.computeDialDisplay(
            sessionState = MonitorSessionState.Idle,
            fastestRemainingMs = 45_000L,
            nowElapsed = 0L,
        )
        assertEquals("45s", amber.centerText)
        assertEquals(270f, amber.sweepDegrees, 0.5f)
        assertEquals(OrbTone.AMBER, amber.tone)

        val red = FloatingOrbLogic.computeDialDisplay(
            sessionState = MonitorSessionState.Idle,
            fastestRemainingMs = 12_000L,
            nowElapsed = 0L,
        )
        assertEquals("12s", red.centerText)
        assertEquals(OrbTone.RED, red.tone)
    }

    @Test
    fun dialDisplayIdleAndSessionStates() {
        val idle = FloatingOrbLogic.computeDialDisplay(MonitorSessionState.Idle, null, 0L)
        assertEquals("", idle.centerText)
        assertEquals(0f, idle.sweepDegrees, 0.01f)
        assertEquals(OrbTone.IDLE, idle.tone)
        assertFalse(idle.hasActiveCountdown)

        val scanning = FloatingOrbLogic.computeDialDisplay(
            MonitorSessionState.Scanning(
                roomId = 1L,
                roomName = "测试直播间",
                statusMessage = "识别中",
            ),
            120_000L,
            0L,
        )
        assertEquals("识", scanning.centerText)
        assertEquals(OrbTone.SCANNING, scanning.tone)

        val waiting = FloatingOrbLogic.computeDialDisplay(
            MonitorSessionState.WaitingManualLink(
                roomName = "测试",
                confirmedSeconds = 25,
                observedElapsedMs = 1000L,
                observedWallMs = 1000L,
                confidence = 0.9f,
                roi = null,
                rawText = "00:25",
                statusMessage = "待复制",
            ),
            null,
            6000L,
        )
        assertEquals("20s", waiting.centerText)
        assertEquals(OrbTone.WAITING_LINK, waiting.tone)

        val saved = FloatingOrbLogic.computeDialDisplay(
            MonitorSessionState.QuickSaved("测试", 100, 1000L),
            null,
            1500L,
        )
        assertEquals("✓", saved.centerText)
        assertEquals(OrbTone.QUICK_SAVED, saved.tone)

        val error = FloatingOrbLogic.computeDialDisplay(
            MonitorSessionState.Error(
                roomId = 1L,
                roomName = "测试",
                message = "失败",
            ),
            null,
            0L,
        )
        assertEquals("!", error.centerText)
        assertEquals(OrbTone.ERROR, error.tone)
    }

    @Test
    fun swipeDirectionRespectsDockedEdgeAndRejectsOutward() {
        assertEquals(OrbSwipeDirection.UP, FloatingOrbLogic.detectSwipeDirection(0f, -60f, true, 34f))
        assertEquals(OrbSwipeDirection.DOWN, FloatingOrbLogic.detectSwipeDirection(8f, 58f, false, 34f))
        assertEquals(OrbSwipeDirection.INWARD, FloatingOrbLogic.detectSwipeDirection(-60f, 5f, true, 34f))
        assertEquals(OrbSwipeDirection.NONE, FloatingOrbLogic.detectSwipeDirection(60f, 0f, true, 34f))
        assertEquals(OrbSwipeDirection.INWARD, FloatingOrbLogic.detectSwipeDirection(60f, 0f, false, 34f))
        assertEquals(OrbSwipeDirection.NONE, FloatingOrbLogic.detectSwipeDirection(-60f, 0f, false, 34f))
        assertEquals(OrbSwipeDirection.NONE, FloatingOrbLogic.detectSwipeDirection(10f, -15f, true, 34f))
    }

    @Test
    fun resolveShortcutActionHonorsGesturesEnabledToggle() {
        val defaultCfg = FloatingOrbConfig()
        assertEquals(
            FloatingShortcutAction.CAPTURE,
            FloatingOrbLogic.resolveShortcutAction(OrbSwipeDirection.DOWN, defaultCfg),
        )
        assertEquals(
            FloatingShortcutAction.JUMP_FASTEST,
            FloatingOrbLogic.resolveShortcutAction(OrbSwipeDirection.UP, defaultCfg),
        )
        assertEquals(
            FloatingShortcutAction.NONE,
            FloatingOrbLogic.resolveShortcutAction(OrbSwipeDirection.INWARD, defaultCfg),
        )

        val disabledCfg = defaultCfg.copy(gesturesEnabled = false)
        assertEquals(
            FloatingShortcutAction.NONE,
            FloatingOrbLogic.resolveShortcutAction(OrbSwipeDirection.DOWN, disabledCfg),
        )
    }

    @Test
    fun autoHideOptionsCoverExpectedDurationsAndDefaultFiveSeconds() {
        assertEquals(com.example.giftbag.data.FloatingOrbAutoHideOption.SEC_5, FloatingOrbConfig().autoHideOption)
        assertEquals(
            listOf(1_000L, 3_000L, 5_000L, 10_000L, null),
            com.example.giftbag.data.FloatingOrbAutoHideOption.entries.map { it.delayMs },
        )
        assertEquals(
            listOf("1 秒", "3 秒", "5 秒", "10 秒", "不隐藏"),
            com.example.giftbag.data.FloatingOrbAutoHideOption.entries.map { it.label },
        )
    }
}
