package com.example.giftbag.patrol

import com.example.giftbag.data.AppSettings
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.RoomWithEvent
import com.example.giftbag.scheduler.ActiveJumpProtection
import com.example.giftbag.scheduler.GiftQueuePlanner

/**
 * Pure, deterministic state machine for 「循环巡检队列 + 两级防冲突排班」.
 *
 * Strictly zero Android framework dependencies so every scheduling, preemption,
 * timeout backoff, live-ended skip, and AFK coordination rule can be verified
 * deterministically on the JVM.
 *
 * Compliance invariant: emits ONLY room navigation, read-only observation transitions,
 * and user reminder commands — NEVER any gift-bag participation click action.
 */
class LoopPatrolEngine {
    private data class ActivePatrolRoom(
        val roomId: Long,
        val roomName: String,
        val roomUrl: String,
        val round: Int,
        val startedElapsedMs: Long,
        val settleUntilElapsedMs: Long,
        val deadlineElapsedMs: Long,
        val startedInPlace: Boolean,
        val badgeNotified: Boolean = false,
        val capturedEventId: Long? = null,
        val taskCompletedAtElapsedMs: Long = 0L,
    )

    private var masterEnabled: Boolean = false
    private var paused: Boolean = false
    private var phase: PatrolPhase = PatrolPhase.IDLE
    private var phaseBeforePause: PatrolPhase = PatrolPhase.IDLE
    private var pausedRemainingMs: Long = 0L

    private val pendingQueue = ArrayDeque<Long>()
    private val missRounds = mutableMapOf<Long, Int>()
    private val consecutiveNavFailures = mutableMapOf<Long, Int>()
    private val hibernatedRoomIds = mutableSetOf<Long>()
    private val taskDoneCooldownUntilMs = mutableMapOf<Long, Long>()
    private val participatedSkipUntilMs = mutableMapOf<Long, Long>()
    private val enqueuedEventIds = mutableSetOf<Long>()

    private var active: ActivePatrolRoom? = null
    private var waitingForTier1Gap: Boolean = false
    private var a11yOuterBadgeObserved: Boolean = false
    private var a11yProbeCompletedForCurrentActive: Boolean = false
    private var manuallySkippedInPlaceRoomId: Long? = null

    fun activeRoomId(): Long? = active?.roomId
    fun activeStartedInPlace(): Boolean = active?.startedInPlace == true
    fun currentPhase(): PatrolPhase = phase
    fun pendingQueueIds(): List<Long> = pendingQueue.toList()
    fun hibernatedIds(): Set<Long> = hibernatedRoomIds.toSet()
    fun missCountFor(roomId: Long): Int = missRounds[roomId] ?: 0
    fun isA11yOuterBadgeObserved(): Boolean = a11yOuterBadgeObserved

    fun isSettling(nowElapsed: Long): Boolean {
        val cur = active ?: return false
        return nowElapsed < cur.settleUntilElapsedMs
    }

    fun markA11yOuterBadgeObserved() {
        a11yOuterBadgeObserved = true
    }

    fun markA11yOuterBadgeProbeAttempted(roomId: Long) {
        if (active?.roomId == roomId) {
            a11yProbeCompletedForCurrentActive = true
        }
    }

    fun onRoomManuallyCaptured(roomId: Long) {
        missRounds.remove(roomId)
        consecutiveNavFailures.remove(roomId)
        hibernatedRoomIds.remove(roomId)
        pendingQueue.remove(roomId)
        val cur = active
        if (cur != null && cur.roomId == roomId && cur.capturedEventId == null) {
            active = null
            a11yProbeCompletedForCurrentActive = false
            phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.IDLE
        }
    }

    fun onTier1JumpExecuted(roomId: Long, nowElapsed: Long): List<PatrolCommand> {
        val cur = active ?: return emptyList()
        if (cur.roomId == roomId) return emptyList()
        return preemptActiveForTier1()
    }

    fun onOuterBadgeDetected(
        roomId: Long,
        nowElapsed: Long,
        viaAccessibility: Boolean = false,
    ): List<PatrolCommand> {
        if (viaAccessibility) {
            a11yOuterBadgeObserved = true
        }
        val cur = active ?: return emptyList()
        if (cur.roomId != roomId || paused) return emptyList()
        if (phase != PatrolPhase.WATCHING_BADGE) return emptyList()

        phase = PatrolPhase.BADGE_DETECTED
        val extendedDeadline = maxOf(cur.deadlineElapsedMs, nowElapsed + BADGE_INTERACTION_GRACE_MS)
        val shouldNotify = !cur.badgeNotified
        active = cur.copy(
            deadlineElapsedMs = extendedDeadline,
            badgeNotified = true,
        )
        return if (shouldNotify) {
            listOf(PatrolCommand.NotifyNewGiftBag(cur.roomId, cur.roomName))
        } else {
            emptyList()
        }
    }

    fun onSuperGiftSheetOpened(roomId: Long, nowElapsed: Long) {
        val cur = active ?: return
        if (cur.roomId != roomId || paused) return
        if (phase == PatrolPhase.WATCHING_BADGE || phase == PatrolPhase.BADGE_DETECTED) {
            phase = PatrolPhase.CAPTURING_SHEET
            active = cur.copy(
                deadlineElapsedMs = maxOf(cur.deadlineElapsedMs, nowElapsed + SHEET_CAPTURE_GRACE_MS),
            )
        }
    }

    /**
     * [CAPTURING_SHEET] turned out to be a non-gift popup (product/scent/coupon sheet, etc.):
     * revert to [PatrolPhase.WATCHING_BADGE] for the SAME active round WITHOUT recording a miss.
     */
    fun onFalseSheetCaptureAborted(roomId: Long, nowElapsed: Long): Boolean {
        val cur = active ?: return false
        if (cur.roomId != roomId || cur.capturedEventId != null || phase != PatrolPhase.CAPTURING_SHEET) {
            return false
        }
        phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.WATCHING_BADGE
        active = cur.copy(
            deadlineElapsedMs = maxOf(cur.deadlineElapsedMs, nowElapsed + FALSE_SHEET_MIN_WATCH_MS),
        )
        a11yProbeCompletedForCurrentActive = false
        return true
    }

    fun onCountdownCaptured(
        roomId: Long,
        capturedEventId: Long,
        taskAlreadyCompleted: Boolean,
        nowElapsed: Long,
    ) {
        val cur = active ?: return
        if (cur.roomId != roomId || cur.capturedEventId != null) return

        missRounds.remove(roomId)
        consecutiveNavFailures.remove(roomId)
        hibernatedRoomIds.remove(roomId)
        pendingQueue.remove(roomId)

        if (taskAlreadyCompleted) {
            active = cur.copy(
                capturedEventId = capturedEventId,
                taskCompletedAtElapsedMs = nowElapsed,
            )
            phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.ADVANCING_DELAY
            if (paused) phaseBeforePause = PatrolPhase.ADVANCING_DELAY
        } else {
            active = cur.copy(
                capturedEventId = capturedEventId,
                deadlineElapsedMs = nowElapsed + WAITING_TASK_DONE_TIMEOUT_MS,
            )
            phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.WAITING_TASK_DONE
            if (paused) phaseBeforePause = PatrolPhase.WAITING_TASK_DONE
        }
    }

    fun onTaskCompletedDetected(roomId: Long, nowElapsed: Long) {
        val cur = active ?: return
        if (cur.roomId != roomId) return
        if (phase == PatrolPhase.WAITING_TASK_DONE) {
            active = cur.copy(taskCompletedAtElapsedMs = nowElapsed)
            phase = PatrolPhase.ADVANCING_DELAY
        }
    }

    fun onBroadcastEndedDetected(roomId: Long): List<PatrolCommand> {
        val cur = active
        pendingQueue.remove(roomId)
        missRounds.remove(roomId)
        consecutiveNavFailures.remove(roomId)
        hibernatedRoomIds.remove(roomId)
        if (cur != null && cur.roomId == roomId) {
            active = null
            a11yProbeCompletedForCurrentActive = false
            phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.IDLE
            return listOf(PatrolCommand.MarkRoomExpired(cur.roomId, cur.roomName, cur.roomUrl))
        }
        return emptyList()
    }

    /**
     * Called when the active patrol room was never confirmed on the foreground screen
     * (deep-link blocked, jumped to wrong room, or user swiped away) and it still has
     * captured nothing (capturedEventId == null).
     *
     * - First consecutive navigation failure: rotates the room to the FIFO tail WITHOUT
     *   incrementing missRounds (other rooms get a turn instead of burning 60s timeouts).
     * - Consecutive repeat failures on the same room still use normal miss backoff so a
     *   permanently unreachable deep link cannot loop forever.
     */
    fun onActiveRoomNavigationFailed(roomId: Long): List<PatrolCommand> {
        val cur = active ?: return emptyList()
        if (cur.roomId != roomId || cur.capturedEventId != null) return emptyList()
        if (phase != PatrolPhase.WATCHING_BADGE &&
            phase != PatrolPhase.BADGE_DETECTED &&
            phase != PatrolPhase.CAPTURING_SHEET
        ) {
            return emptyList()
        }

        active = null
        a11yProbeCompletedForCurrentActive = false
        phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.IDLE
        pendingQueue.remove(roomId)

        val priorNavFails = consecutiveNavFailures[roomId] ?: 0
        consecutiveNavFailures[roomId] = priorNavFails + 1
        if (priorNavFails == 0) {
            if (roomId !in hibernatedRoomIds) {
                pendingQueue.addLast(roomId)
            }
            return emptyList()
        }

        val nextMiss = (missRounds[roomId] ?: 0) + 1
        return if (nextMiss < MAX_MISS_ROUNDS) {
            missRounds[roomId] = nextMiss
            pendingQueue.addLast(roomId)
            emptyList()
        } else {
            missRounds.remove(roomId)
            consecutiveNavFailures.remove(roomId)
            hibernatedRoomIds += roomId
            listOf(PatrolCommand.NotifyRoomHibernated(cur.roomId, cur.roomName))
        }
    }

    fun onManualNext(): Boolean {
        val cur = active ?: return false
        active = null
        a11yProbeCompletedForCurrentActive = false
        if (cur.capturedEventId != null) {
            // Already locked into Tier 1; finish cleanly without re-queuing
            missRounds.remove(cur.roomId)
            hibernatedRoomIds.remove(cur.roomId)
            if (manuallySkippedInPlaceRoomId == cur.roomId) {
                manuallySkippedInPlaceRoomId = null
            }
        } else if (pendingQueue.isNotEmpty()) {
            // Move skipped room to FIFO tail so next queued room opens immediately
            if (cur.roomId !in pendingQueue) {
                pendingQueue.addLast(cur.roomId)
            }
            // Prevent immediate in-place re-start of the just-skipped room when Tier 1 gap <= 60s
            manuallySkippedInPlaceRoomId = cur.roomId
        } else {
            // Single queued room skipped with empty queue -> do not immediately re-bootstrap in place
            manuallySkippedInPlaceRoomId = cur.roomId
        }
        if (paused) {
            paused = false
        }
        phase = PatrolPhase.IDLE
        return true
    }

    /**
     * Current room's outer badge shows 「已参与」 (without 「待参与」): this account has already joined
     * the current bag. Stop observing immediately (no miss penalty, no hibernation), drop from queue,
     * and suppress re-looping / re-detecting this bag until its countdown finishes drawing (or a bounded
     * fallback window when outer countdown seconds are unknown).
     */
    fun onActiveRoomAlreadyParticipated(
        roomId: Long,
        nowElapsed: Long,
        outerRemainingMs: Long? = null,
    ): Boolean {
        val remaining = outerRemainingMs?.coerceIn(15_000L, 30 * 60_000L)
            ?: ALREADY_PARTICIPATED_DEFAULT_SUPPRESS_MS
        val skipUntil = nowElapsed + remaining + GiftQueuePlanner.POST_DRAW_SETTLE_MS
        participatedSkipUntilMs[roomId] = maxOf(participatedSkipUntilMs[roomId] ?: 0L, skipUntil)
        pendingQueue.remove(roomId)
        missRounds.remove(roomId)
        consecutiveNavFailures.remove(roomId)
        hibernatedRoomIds.remove(roomId)
        if (active?.roomId == roomId) {
            active = null
            a11yProbeCompletedForCurrentActive = false
            phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.IDLE
        }
        return true
    }

    fun onTogglePause(nowElapsed: Long): Boolean {
        if (!masterEnabled) return false
        if (!paused) {
            paused = true
            phaseBeforePause = if (phase == PatrolPhase.CAPTURING_SHEET) {
                PatrolPhase.WATCHING_BADGE
            } else {
                phase
            }
            pausedRemainingMs = active?.let { (it.deadlineElapsedMs - nowElapsed).coerceAtLeast(1_000L) } ?: 0L
            phase = PatrolPhase.PAUSED
        } else {
            paused = false
            val cur = active
            if (cur != null) {
                val restoredPhase = if (phaseBeforePause == PatrolPhase.PAUSED || phaseBeforePause == PatrolPhase.IDLE) {
                    PatrolPhase.WATCHING_BADGE
                } else {
                    phaseBeforePause
                }
                phase = restoredPhase
                if (restoredPhase == PatrolPhase.ADVANCING_DELAY) {
                    active = cur.copy(taskCompletedAtElapsedMs = nowElapsed)
                } else {
                    active = cur.copy(deadlineElapsedMs = nowElapsed + pausedRemainingMs.coerceAtLeast(5_000L))
                }
            } else {
                phase = PatrolPhase.IDLE
            }
        }
        return paused
    }

    fun resetHibernation(
        requeueHibernated: Boolean = false,
        rooms: List<RoomWithEvent> = emptyList(),
        nowElapsed: Long = 0L,
        nowWall: Long = 0L,
    ) {
        val previouslyHibernated = hibernatedRoomIds.toList()
        hibernatedRoomIds.clear()
        missRounds.clear()
        consecutiveNavFailures.clear()
        participatedSkipUntilMs.clear()
        if (requeueHibernated && previouslyHibernated.isNotEmpty()) {
            val roomMap = rooms.associateBy { it.room.id }
            for (roomId in previouslyHibernated) {
                val entry = roomMap[roomId] ?: continue
                if (!entry.room.enabled || entry.room.linkExpired || !entry.room.loopPatrolEnabled) continue
                if (hasActiveFutureCountdown(entry, nowElapsed, nowWall)) continue
                if (roomId != active?.roomId && roomId !in pendingQueue) {
                    pendingQueue.addLast(roomId)
                }
            }
        }
    }

    fun onTick(
        rooms: List<RoomWithEvent>,
        settings: AppSettings,
        nowElapsed: Long,
        nowWall: Long,
        activeProtection: ActiveJumpProtection?,
        currentForegroundRoomId: Long?,
        isScreenUnlocked: Boolean,
    ): List<PatrolCommand> {
        val commands = mutableListOf<PatrolCommand>()

        // 1. Handle master toggle OFF / OFF -> ON transitions
        if (!settings.loopPatrolEnabled) {
            if (masterEnabled || active != null || pendingQueue.isNotEmpty() || hibernatedRoomIds.isNotEmpty()) {
                resetAllState()
            }
            masterEnabled = false
            return emptyList()
        }
        if (!masterEnabled) {
            masterEnabled = true
            paused = false
            hibernatedRoomIds.clear()
            missRounds.clear()
            participatedSkipUntilMs.clear()
            seedOldSettledEvents(rooms, nowElapsed, nowWall)
        }
        participatedSkipUntilMs.entries.removeAll { it.value <= nowElapsed }

        val roomMap = rooms.associateBy { it.room.id }

        // 2. Reconcile deleted / disabled / expired / un-looped / externally captured rooms
        reconcileWithRooms(roomMap, nowElapsed, nowWall)

        // 3. Enqueue newly settled loop-enabled rooms into FIFO queue (non-loop rooms NEVER enter!)
        enqueueNewlySettledLoopRooms(rooms, activeProtection, nowElapsed, nowWall)

        // Clear manual in-place skip guard once user leaves that room
        if (manuallySkippedInPlaceRoomId != null && currentForegroundRoomId != manuallySkippedInPlaceRoomId) {
            manuallySkippedInPlaceRoomId = null
        }

        // 4. Respect global silence (`allPaused`), physical screen lock, and user patrol pause
        if (settings.allPaused) {
            if (active != null) {
                commands += preemptActiveForTier1()
            }
            waitingForTier1Gap = false
            return commands
        }
        if (!isScreenUnlocked) {
            if (active != null && active?.capturedEventId == null) {
                commands += preemptActiveForTier1()
            }
            waitingForTier1Gap = false
            return commands
        }
        if (paused) {
            phase = PatrolPhase.PAUSED
            waitingForTier1Gap = false
            return commands
        }

        // 5. Tier 1 highest priority: active jump protection, still-settling TRIGGERED draws, & imminent triggers
        if (activeProtection != null && nowElapsed < activeProtection.protectedUntilElapsedMs) {
            if (active != null && active?.roomId != activeProtection.roomId) {
                commands += preemptActiveForTier1()
            }
            waitingForTier1Gap = pendingQueue.isNotEmpty()
            return commands
        }

        val settlingTriggeredRoomId = findActivelySettlingTriggeredRoomId(rooms, nowElapsed, nowWall)
        if (settlingTriggeredRoomId != null && settlingTriggeredRoomId != active?.roomId) {
            if (active != null) {
                commands += preemptActiveForTier1()
            }
            waitingForTier1Gap = pendingQueue.isNotEmpty()
            return commands
        }

        val plannedTier1 = GiftQueuePlanner.planQueue(
            rooms = rooms,
            settings = settings,
            nowElapsed = nowElapsed,
            nowWall = nowWall,
            activeProtectedUntilElapsed = activeProtection?.protectedUntilElapsedMs ?: 0L,
        ).filterNot { GiftQueuePlanner.isTooOverdueForAutoJump(it.remainingToTriggerMillis) }
        val nextTier1TriggerDelayMs = plannedTier1.firstOrNull()?.let { it.alarmAtElapsed - nowElapsed }
            ?: Long.MAX_VALUE

        if (nextTier1TriggerDelayMs <= TIER1_PREEMPT_BUFFER_MS) {
            if (active != null) {
                commands += preemptActiveForTier1()
            }
            waitingForTier1Gap = pendingQueue.isNotEmpty()
            return commands
        }

        // 6. Advance active patrol room timers
        val cur = active
        if (cur != null) {
            when (phase) {
                PatrolPhase.ADVANCING_DELAY -> {
                    if (nowElapsed - cur.taskCompletedAtElapsedMs >= TASK_DONE_ADVANCE_DELAY_MS) {
                        missRounds.remove(cur.roomId)
                        hibernatedRoomIds.remove(cur.roomId)
                        taskDoneCooldownUntilMs[cur.roomId] = nowElapsed + TASK_DONE_REBOOTSTRAP_COOLDOWN_MS
                        active = null
                        a11yProbeCompletedForCurrentActive = false
                        phase = PatrolPhase.IDLE
                    } else {
                        waitingForTier1Gap = false
                        return commands
                    }
                }
                PatrolPhase.WAITING_TASK_DONE -> {
                    if (nowElapsed >= cur.deadlineElapsedMs) {
                        // Countdown is already locked into Tier 1; bounded wait expired -> move on
                        missRounds.remove(cur.roomId)
                        hibernatedRoomIds.remove(cur.roomId)
                        active = null
                        a11yProbeCompletedForCurrentActive = false
                        phase = PatrolPhase.IDLE
                    } else {
                        waitingForTier1Gap = false
                        return commands
                    }
                }
                PatrolPhase.WATCHING_BADGE,
                PatrolPhase.BADGE_DETECTED,
                PatrolPhase.CAPTURING_SHEET,
                -> {
                    if (nowElapsed >= cur.deadlineElapsedMs) {
                        val nextMiss = (missRounds[cur.roomId] ?: 0) + 1
                        active = null
                        a11yProbeCompletedForCurrentActive = false
                        phase = PatrolPhase.IDLE
                        if (nextMiss < MAX_MISS_ROUNDS) {
                            missRounds[cur.roomId] = nextMiss
                            if (cur.roomId !in pendingQueue) {
                                pendingQueue.addLast(cur.roomId)
                            }
                        } else {
                            missRounds.remove(cur.roomId)
                            hibernatedRoomIds += cur.roomId
                            commands += PatrolCommand.NotifyRoomHibernated(cur.roomId, cur.roomName)
                        }
                    } else {
                        waitingForTier1Gap = false
                        return commands
                    }
                }
                PatrolPhase.IDLE,
                PatrolPhase.PAUSED,
                -> Unit
            }
        }

        // 6.5 Idle in-place bootstrap: queue is empty and user is ALREADY inside a loop-enabled room
        // -> watch THIS room in place (even if DB still holds an older countdown while screen has a new
        // bag). Never cross-room jumps to historical rooms, preserving anti-ambush rules.
        if (active == null && pendingQueue.isEmpty() && isScreenUnlocked &&
            nextTier1TriggerDelayMs > IN_ROOM_MIN_GAP_MS
        ) {
            val foregroundLoopEntry = currentForegroundRoomId
                ?.takeIf { it != manuallySkippedInPlaceRoomId && it !in hibernatedRoomIds &&
                    (taskDoneCooldownUntilMs[it] ?: 0L) <= nowElapsed &&
                    (participatedSkipUntilMs[it] ?: 0L) <= nowElapsed
                }
                ?.let { roomMap[it] }
                ?.takeIf { entry ->
                    entry.room.enabled && !entry.room.linkExpired && entry.room.loopPatrolEnabled &&
                        !hasActiveFutureCountdown(entry, nowElapsed, nowWall)
                }
            if (foregroundLoopEntry != null) {
                val room = foregroundLoopEntry.room
                val round = (missRounds[room.id] ?: 0) + 1
                active = ActivePatrolRoom(
                    roomId = room.id,
                    roomName = room.name,
                    roomUrl = room.url,
                    round = round,
                    startedElapsedMs = nowElapsed,
                    settleUntilElapsedMs = nowElapsed,
                    deadlineElapsedMs = nowElapsed + WAIT_WINDOW_MS,
                    startedInPlace = true,
                )
                phase = PatrolPhase.WATCHING_BADGE
                a11yProbeCompletedForCurrentActive = false
                waitingForTier1Gap = false
                commands += PatrolCommand.StartInPlaceWatch(room, round)
            }
        }

        // 7. Pick next patrol room from FIFO queue when idle
        if (active == null && pendingQueue.isNotEmpty()) {
            if (!isScreenUnlocked) {
                waitingForTier1Gap = false
                return commands
            }

            // Full window (> 60s): cross-room jump allowed in strict FIFO order
            if (nextTier1TriggerDelayMs > CROSS_ROOM_MIN_GAP_MS) {
                val nextEntry = popNextEligibleRoom(roomMap, nowElapsed)
                if (nextEntry != null) {
                    val room = nextEntry.room
                    val round = (missRounds[room.id] ?: 0) + 1
                    val inPlace = currentForegroundRoomId == room.id
                    manuallySkippedInPlaceRoomId = null
                    active = ActivePatrolRoom(
                        roomId = room.id,
                        roomName = room.name,
                        roomUrl = room.url,
                        round = round,
                        startedElapsedMs = nowElapsed,
                        settleUntilElapsedMs = if (inPlace) nowElapsed else nowElapsed + POST_JUMP_SETTLE_MS,
                        deadlineElapsedMs = nowElapsed + WAIT_WINDOW_MS,
                        startedInPlace = inPlace,
                    )
                    phase = PatrolPhase.WATCHING_BADGE
                    a11yProbeCompletedForCurrentActive = false
                    waitingForTier1Gap = false
                    commands += if (inPlace) {
                        PatrolCommand.StartInPlaceWatch(room, round)
                    } else {
                        PatrolCommand.JumpToRoom(room, round)
                    }
                } else {
                    waitingForTier1Gap = false
                }
            } else if (nextTier1TriggerDelayMs > IN_ROOM_MIN_GAP_MS) {
                // Gap in (8s, 60s]: cross-room forbidden, BUT opportunistic in-room watch allowed
                // if the user is ALREADY in one of the queued patrol rooms (and did not just skip it)!
                val inRoomEntry = currentForegroundRoomId
                    ?.takeIf { it != manuallySkippedInPlaceRoomId && it in pendingQueue }
                    ?.let { roomMap[it] }
                    ?.takeIf { it.room.enabled && !it.room.linkExpired && it.room.loopPatrolEnabled && (participatedSkipUntilMs[it.room.id] ?: 0L) <= nowElapsed }
                if (inRoomEntry != null) {
                    val room = inRoomEntry.room
                    pendingQueue.remove(room.id)
                    val round = (missRounds[room.id] ?: 0) + 1
                    active = ActivePatrolRoom(
                        roomId = room.id,
                        roomName = room.name,
                        roomUrl = room.url,
                        round = round,
                        startedElapsedMs = nowElapsed,
                        settleUntilElapsedMs = nowElapsed,
                        deadlineElapsedMs = nowElapsed + WAIT_WINDOW_MS,
                        startedInPlace = true,
                    )
                    phase = PatrolPhase.WATCHING_BADGE
                    a11yProbeCompletedForCurrentActive = false
                    waitingForTier1Gap = false
                    commands += PatrolCommand.StartInPlaceWatch(room, round)
                } else {
                    waitingForTier1Gap = true
                }
            } else {
                // <= 8s to next Tier 1 trigger: wait for Tier 1
                waitingForTier1Gap = true
            }
        } else {
            waitingForTier1Gap = false
        }

        return commands
    }

    fun snapshot(
        nowElapsed: Long,
        settings: AppSettings,
    ): PatrolUiState {
        if (!settings.loopPatrolEnabled) {
            return PatrolUiState(enabled = false)
        }
        val cur = active
        val waitRemaining = when {
            cur == null -> 0L
            paused -> pausedRemainingMs
            phase == PatrolPhase.ADVANCING_DELAY ->
                (TASK_DONE_ADVANCE_DELAY_MS - (nowElapsed - cur.taskCompletedAtElapsedMs)).coerceAtLeast(0L)
            else -> (cur.deadlineElapsedMs - nowElapsed).coerceAtLeast(0L)
        }
        val statusText = when {
            settings.allPaused -> "提醒已静默 · 巡检挂起"
            phase == PatrolPhase.PAUSED -> "巡检已暂停"
            phase == PatrolPhase.WATCHING_BADGE && (cur?.round ?: 1) >= 2 -> "第 2 轮复查 · 等待新福袋"
            phase == PatrolPhase.WATCHING_BADGE -> "巡检中 · 等待新福袋"
            phase == PatrolPhase.BADGE_DETECTED -> "新福袋已出 · 自动参与中"
            phase == PatrolPhase.CAPTURING_SHEET -> "识别超级福袋倒计时中…"
            phase == PatrolPhase.WAITING_TASK_DONE -> "已锁倒计时 · 自动参与任务中"
            phase == PatrolPhase.ADVANCING_DELAY -> "参与完成 · 即将切下一间"
            waitingForTier1Gap && pendingQueue.isNotEmpty() -> "优先等待倒计时跳转 · 排队 ${pendingQueue.size} 间"
            pendingQueue.isNotEmpty() -> "待巡检 · 排队 ${pendingQueue.size} 间"
            hibernatedRoomIds.isNotEmpty() -> "${hibernatedRoomIds.size} 个直播间已本轮休眠"
            else -> "循环巡检待命中"
        }
        // Round 1 uses 0-flash A11y-only once A11y badge detection has been observed;
        // if a room misses Round 1 and enters Round 2, automatically allow transparent OCR fallback
        // so non-A11y custom badges can NEVER be silently missed and hibernated.
        val needsTransparent = !settings.allPaused &&
            !paused &&
            phase == PatrolPhase.WATCHING_BADGE &&
            cur != null &&
            nowElapsed >= cur.settleUntilElapsedMs &&
            (!a11yOuterBadgeObserved || cur.round >= 2) &&
            a11yProbeCompletedForCurrentActive

        val hasWork = !settings.allPaused &&
            !paused &&
            (cur != null || pendingQueue.isNotEmpty())

        return PatrolUiState(
            enabled = true,
            phase = phase,
            activeRoomId = cur?.roomId,
            activeRoomName = cur?.roomName,
            activeRoomUrl = cur?.roomUrl,
            activeRound = cur?.round ?: 1,
            waitRemainingMs = waitRemaining,
            pendingCount = pendingQueue.size,
            hibernatedCount = hibernatedRoomIds.size,
            statusText = statusText,
            waitingForTier1Gap = waitingForTier1Gap,
            startedInPlace = cur?.startedInPlace == true,
            needsAfkTransparentWatch = needsTransparent,
            hasActivePatrolWork = hasWork,
        )
    }

    private fun preemptActiveForTier1(): List<PatrolCommand> {
        val cur = active ?: return emptyList()
        active = null
        a11yProbeCompletedForCurrentActive = false
        phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.IDLE
        // If countdown wasn't captured yet, preserve unfinished room at queue front with ZERO miss penalty!
        if (cur.capturedEventId == null && cur.roomId !in pendingQueue) {
            pendingQueue.addFirst(cur.roomId)
        }
        return listOf(PatrolCommand.YieldToTier1(cur.roomId))
    }

    private fun seedOldSettledEvents(
        rooms: List<RoomWithEvent>,
        nowElapsed: Long,
        nowWall: Long,
    ) {
        for (entry in rooms) {
            val event = entry.event ?: continue
            val drawElapsed = nowElapsed + event.remainingMillisAt(nowElapsed, nowWall)
            val settledAt = drawElapsed + GiftQueuePlanner.POST_DRAW_SETTLE_MS
            if (nowElapsed - settledAt > RECENT_SETTLE_ENQUEUE_MAX_AGE_MS) {
                enqueuedEventIds += event.id
            }
        }
    }

    private fun reconcileWithRooms(
        roomMap: Map<Long, RoomWithEvent>,
        nowElapsed: Long,
        nowWall: Long,
    ) {
        val iter = pendingQueue.iterator()
        while (iter.hasNext()) {
            val id = iter.next()
            val entry = roomMap[id]
            val invalid = entry == null ||
                !entry.room.enabled ||
                entry.room.linkExpired ||
                !entry.room.loopPatrolEnabled
            if (invalid) {
                iter.remove()
                missRounds.remove(id)
                hibernatedRoomIds.remove(id)
            } else if (hasActiveFutureCountdown(entry, nowElapsed, nowWall) ||
                (participatedSkipUntilMs[id] ?: 0L) > nowElapsed
            ) {
                iter.remove()
                if (hasActiveFutureCountdown(entry, nowElapsed, nowWall)) {
                    missRounds.remove(id)
                    hibernatedRoomIds.remove(id)
                }
            }
        }

        val staleIds = (missRounds.keys + hibernatedRoomIds).filter { id ->
            val entry = roomMap[id]
            entry == null || !entry.room.enabled || entry.room.linkExpired || !entry.room.loopPatrolEnabled
        }
        for (id in staleIds) {
            missRounds.remove(id)
            hibernatedRoomIds.remove(id)
            consecutiveNavFailures.remove(id)
        }
        consecutiveNavFailures.keys.retainAll(roomMap.keys)
        taskDoneCooldownUntilMs.entries.removeAll { (_, cooldownUntil) -> cooldownUntil <= nowElapsed }
        enqueuedEventIds.retainAll(roomMap.values.mapNotNull { it.event?.id }.toSet())

        // Wake hibernated rooms if they gained a brand-new active Tier 1 countdown
        val wokenIds = hibernatedRoomIds.filter { id ->
            val entry = roomMap[id]
            entry != null && hasActiveFutureCountdown(entry, nowElapsed, nowWall)
        }
        for (id in wokenIds) {
            hibernatedRoomIds.remove(id)
            missRounds.remove(id)
        }

        val cur = active
        if (cur != null) {
            val entry = roomMap[cur.roomId]
            val invalid = entry == null ||
                !entry.room.enabled ||
                entry.room.linkExpired ||
                !entry.room.loopPatrolEnabled
            if (invalid) {
                active = null
                a11yProbeCompletedForCurrentActive = false
                phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.IDLE
                missRounds.remove(cur.roomId)
                hibernatedRoomIds.remove(cur.roomId)
            } else {
                // Keep room name/url synced if user edited them
                if (entry.room.name != cur.roomName || entry.room.url != cur.roomUrl) {
                    active = cur.copy(roomName = entry.room.name, roomUrl = entry.room.url)
                }
                val ev = entry.event
                if (ev != null &&
                    phase != PatrolPhase.CAPTURING_SHEET &&
                    hasActiveFutureCountdown(entry, nowElapsed, nowWall) &&
                    ev.id != cur.capturedEventId
                ) {
                    // External manual capture updated this room's countdown
                    missRounds.remove(cur.roomId)
                    hibernatedRoomIds.remove(cur.roomId)
                    pendingQueue.remove(cur.roomId)
                    active = null
                    a11yProbeCompletedForCurrentActive = false
                    phase = if (paused) PatrolPhase.PAUSED else PatrolPhase.IDLE
                }
            }
        }
    }

    private fun enqueueNewlySettledLoopRooms(
        rooms: List<RoomWithEvent>,
        activeProtection: ActiveJumpProtection?,
        nowElapsed: Long,
        nowWall: Long,
    ) {
        val candidates = mutableListOf<Pair<Long, RoomWithEvent>>()
        for (entry in rooms) {
            val room = entry.room
            if (!room.enabled || room.linkExpired || !room.loopPatrolEnabled) continue
            if (room.id in hibernatedRoomIds) continue
            if ((participatedSkipUntilMs[room.id] ?: 0L) > nowElapsed) continue
            val event = entry.event ?: continue
            if (event.id in enqueuedEventIds) continue
            if (event.status == EventStatus.CANCELLED || event.status == EventStatus.NEEDS_CONFIRMATION) continue

            val remainingMs = event.remainingMillisAt(nowElapsed, nowWall)
            val drawElapsed = nowElapsed + remainingMs
            val settledAt = drawElapsed + GiftQueuePlanner.POST_DRAW_SETTLE_MS
            if (settledAt > nowElapsed) continue
            if (nowElapsed - settledAt > RECENT_SETTLE_ENQUEUE_MAX_AGE_MS) {
                enqueuedEventIds += event.id
                continue
            }
            if (activeProtection != null &&
                activeProtection.roomId == room.id &&
                nowElapsed < activeProtection.protectedUntilElapsedMs
            ) {
                continue
            }
            candidates += settledAt to entry
        }

        candidates.sortWith(compareBy<Pair<Long, RoomWithEvent>> { it.first }.thenBy { it.second.event!!.id })
        for ((_, entry) in candidates) {
            val event = entry.event ?: continue
            enqueuedEventIds += event.id
            val roomId = entry.room.id
            if (manuallySkippedInPlaceRoomId == roomId) {
                manuallySkippedInPlaceRoomId = null
            }
            if (roomId != active?.roomId && roomId !in pendingQueue) {
                pendingQueue.addLast(roomId)
            }
        }
    }

    private fun findActivelySettlingTriggeredRoomId(
        rooms: List<RoomWithEvent>,
        nowElapsed: Long,
        nowWall: Long,
    ): Long? {
        for (entry in rooms) {
            if (!entry.room.enabled || entry.room.linkExpired) continue
            val ev = entry.event ?: continue
            if (ev.status != EventStatus.TRIGGERED) continue
            val remainingMs = ev.remainingMillisAt(nowElapsed, nowWall)
            if (remainingMs + GiftQueuePlanner.POST_DRAW_SETTLE_MS > 0L) {
                return entry.room.id
            }
        }
        return null
    }

    private fun popNextEligibleRoom(roomMap: Map<Long, RoomWithEvent>, nowElapsed: Long): RoomWithEvent? {
        val iter = pendingQueue.iterator()
        while (iter.hasNext()) {
            val id = iter.next()
            val entry = roomMap[id]
            if (entry == null || !entry.room.enabled || entry.room.linkExpired || !entry.room.loopPatrolEnabled) {
                iter.remove()
                continue
            }
            if ((participatedSkipUntilMs[id] ?: 0L) > nowElapsed) continue
            iter.remove()
            return entry
        }
        return null
    }

    private fun hasActiveFutureCountdown(
        entry: RoomWithEvent,
        nowElapsed: Long,
        nowWall: Long,
    ): Boolean {
        val ev = entry.event ?: return false
        if (ev.status != EventStatus.SCHEDULED && ev.status != EventStatus.RELAY_PENDING) return false
        return ev.remainingMillisAt(nowElapsed, nowWall) > 0L
    }

    private fun resetAllState() {
        paused = false
        phase = PatrolPhase.IDLE
        phaseBeforePause = PatrolPhase.IDLE
        pausedRemainingMs = 0L
        pendingQueue.clear()
        missRounds.clear()
        consecutiveNavFailures.clear()
        hibernatedRoomIds.clear()
        taskDoneCooldownUntilMs.clear()
        enqueuedEventIds.clear()
        participatedSkipUntilMs.clear()
        active = null
        waitingForTier1Gap = false
        a11yOuterBadgeObserved = false
        a11yProbeCompletedForCurrentActive = false
        manuallySkippedInPlaceRoomId = null
    }

    companion object {
        /** Waiting window per patrol round before timing out (Q5: 60s). */
        const val WAIT_WINDOW_MS = 60_000L
        private const val FALSE_SHEET_MIN_WATCH_MS = 15_000L
        private const val TASK_DONE_REBOOTSTRAP_COOLDOWN_MS = 120_000L

        /** 1st miss -> FIFO tail retry; 2nd consecutive miss -> hibernate for this cycle (Q5). */
        const val MAX_MISS_ROUNDS = 2

        /** Cross-room patrol requires > 60s until next Tier 1 trigger (Q4). */
        const val CROSS_ROOM_MIN_GAP_MS = 60_000L

        /** Opportunistic in-room watch allowed when user is already in room and gap > 8s (Q4). */
        const val IN_ROOM_MIN_GAP_MS = 8_000L

        /** Preempt active patrol 2s before next Tier 1 trigger fires (Q4). */
        const val TIER1_PREEMPT_BUFFER_MS = 2_000L

        /** Smooth delay after task completion detected before advancing to next room (Q3: ~1s). */
        const val TASK_DONE_ADVANCE_DELAY_MS = 1_000L

        /** Bounded grace window after new outer badge spotted for user to unlock & tap sheet. */
        const val BADGE_INTERACTION_GRACE_MS = 45_000L

        /** Brief grace window once super gift sheet is open so OCR finishes stabilizing cleanly. */
        const val SHEET_CAPTURE_GRACE_MS = 25_000L

        /** Bounded wait after countdown is locked for user to finish manual participation task. */
        const val WAITING_TASK_DONE_TIMEOUT_MS = 45_000L

        /** Post-jump settle window so stale frames from the previous room are ignored. */
        const val POST_JUMP_SETTLE_MS = 2_500L

        /** Only auto-enqueue draws settled recently (prevents historical rooms from ambushing). */
        const val RECENT_SETTLE_ENQUEUE_MAX_AGE_MS = 60_000L

        /** Fallback skip window for a bag already marked 「已参与」 when outer seconds couldn't be parsed. */
        private const val ALREADY_PARTICIPATED_DEFAULT_SUPPRESS_MS = 5 * 60_000L
    }
}
