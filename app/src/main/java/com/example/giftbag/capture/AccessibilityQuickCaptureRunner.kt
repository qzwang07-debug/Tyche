package com.example.giftbag.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.example.giftbag.automation.AccessibilityShotResult
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.data.EventSource
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.data.RoomNameMatcher
import com.example.giftbag.data.SettingsStore
import com.example.giftbag.ocr.CandidateScorer
import com.example.giftbag.ocr.CountdownCandidate
import com.example.giftbag.ocr.CountdownStabilizer
import com.example.giftbag.ocr.DouyinVisualLocator
import com.example.giftbag.ocr.FramePreprocessor
import com.example.giftbag.ocr.MlKitChineseOcrEngine
import com.example.giftbag.ocr.OcrEngine
import com.example.giftbag.ocr.OcrTextBox
import com.example.giftbag.ocr.StabilizationResult
import com.example.giftbag.patrol.LoopPatrolCoordinator
import com.example.giftbag.scheduler.GiftScheduler
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-popup quick capture runner backed by the official Android 11+
 * AccessibilityService.takeScreenshot API. Captures discrete frames at ~1.15s
 * intervals, performs the same two-stage ROI OCR + decreasing-tick verification,
 * skips Share when the room already exists, and closes the OCR engine immediately.
 */
object AccessibilityQuickCaptureRunner {
    private val running = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var workerExecutor: ExecutorService? = null

    fun isRunning(): Boolean = running.get()

    fun start(
        context: Context,
        accessibility: GiftAccessibilityService,
        initialDelayMs: Long = 0L,
        onFallbackToMediaProjection: () -> Unit,
    ): Boolean {
        if (!running.compareAndSet(false, true)) return false
        cancelled.set(false)

        val appContext = context.applicationContext
        val exec = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GiftA11yOcrThread").apply { priority = Thread.NORM_PRIORITY - 1 }
        }
        val shotExec = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GiftA11yShotThread")
        }
        workerExecutor = exec

        exec.execute {
            val engine: OcrEngine = MlKitChineseOcrEngine.shared()
            try {
                runLoop(
                    appContext = appContext,
                    accessibility = accessibility,
                    engine = engine,
                    shotExecutor = shotExec,
                    initialDelayMs = initialDelayMs,
                    onFallbackToMediaProjection = onFallbackToMediaProjection,
                )
            } catch (_: Throwable) {
                if (!cancelled.get()) {
                    MonitorSessionBus.update(
                        MonitorSessionState.Error(
                            roomId = -1L,
                            roomName = "当前直播间",
                            message = "免弹窗识别异常，请重试",
                        ),
                    )
                }
            } finally {
                shotExec.shutdown()
                exec.shutdown()
                if (workerExecutor === exec) workerExecutor = null
                running.set(false)
            }
        }
        return true
    }

    fun stop() {
        cancelled.set(true)
        if (running.get()) {
            MonitorSessionBus.clearSession()
        }
    }

    private fun runLoop(
        appContext: Context,
        accessibility: GiftAccessibilityService,
        engine: OcrEngine,
        shotExecutor: ExecutorService,
        initialDelayMs: Long,
        onFallbackToMediaProjection: () -> Unit,
    ) {
        if (initialDelayMs > 0L) {
            Thread.sleep(initialDelayMs)
            if (cancelled.get()) return
        }

        val settings = SettingsStore.load(appContext)
        val customGlobalRoi = settings.customOcrRoi
        val autoFetchLink = settings.autoFetchLinkEnabled
        val stabilizer = CountdownStabilizer(minTwoSampleElapsedSec = 0.95)

        var detectedRoomName: String? = accessibility.readLiveRoomHeaderName()
        var headerOcrAttempted = detectedRoomName != null
        var activeRoi: NormalizedRect? = null
        var useUnifiedCountdownRoi = false
        var customRoiFallenBack = false
        var customRoiMissStartedMs = 0L
        var consecutiveFailures = 0

        val startedElapsed = SystemClock.elapsedRealtime()
        var lastShotElapsed = 0L

        MonitorSessionBus.update(
            MonitorSessionState.Scanning(
                roomId = -1L,
                roomName = "当前直播间",
                statusMessage = "正在免弹窗识别倒计时…",
                quickMode = true,
            ),
        )

        while (!cancelled.get()) {
            val loopStart = SystemClock.elapsedRealtime()
            if (loopStart - startedElapsed > TIMEOUT_MS) {
                MonitorSessionBus.update(
                    MonitorSessionState.Error(
                        roomId = -1L,
                        roomName = detectedRoomName ?: "当前直播间",
                        message = "识别超时，请打开超级福袋弹窗后重试",
                    ),
                )
                return
            }

            if (lastShotElapsed > 0L) {
                val waitMs = SHOT_INTERVAL_MS - (loopStart - lastShotElapsed)
                if (waitMs > 0L) {
                    Thread.sleep(waitMs)
                    if (cancelled.get()) return
                }
            }

            lastShotElapsed = SystemClock.elapsedRealtime()
            val shot = FloatingTriggerService.withAfkTransparentCapture {
                accessibility.captureScreenBlocking(shotExecutor)
            }
            if (cancelled.get()) {
                if (shot is AccessibilityShotResult.Success && !shot.bitmap.isRecycled) {
                    shot.bitmap.recycle()
                }
                return
            }

            when (shot) {
                AccessibilityShotResult.RateLimited -> {
                    Thread.sleep(200L)
                    continue
                }
                AccessibilityShotResult.NoAccess -> {
                    mainHandler.post {
                        Toast.makeText(
                            appContext,
                            "请在无障碍设置中重新开启一次「Tyche」以启用免弹窗识别",
                            Toast.LENGTH_LONG,
                        ).show()
                        onFallbackToMediaProjection()
                    }
                    MonitorSessionBus.clearSession()
                    return
                }
                is AccessibilityShotResult.Failed -> {
                    consecutiveFailures += 1
                    if (consecutiveFailures >= 3) {
                        MonitorSessionBus.update(
                            MonitorSessionState.Error(
                                roomId = -1L,
                                roomName = detectedRoomName ?: "当前直播间",
                                message = "截图失败 (错误码 ${shot.errorCode})，请重试",
                            ),
                        )
                        return
                    }
                    Thread.sleep(600L)
                    continue
                }
                is AccessibilityShotResult.Success -> {
                    consecutiveFailures = 0
                    val frame = shot.bitmap
                    val nowElapsed = SystemClock.elapsedRealtime()
                    try {
                        if (detectedRoomName == null) {
                            detectedRoomName = accessibility.readLiveRoomHeaderName()
                        }
                        if (detectedRoomName == null && !headerOcrAttempted) {
                            headerOcrAttempted = true
                            val (headerBmp, headerRect) = FramePreprocessor.cropTopHeaderStrip(frame)
                            try {
                                detectedRoomName = DouyinVisualLocator.extractRoomName(
                                    engine.recognize(headerBmp, headerRect),
                                )
                            } finally {
                                headerBmp.recycle()
                            }
                        }

                        val roomLabel = detectedRoomName ?: "当前直播间"
                        if (activeRoi == null) {
                            val found = runDiscovery(
                                frame = frame,
                                engine = engine,
                                customGlobalRoi = customGlobalRoi,
                                customRoiFallenBack = customRoiFallenBack,
                            )
                            if (found.usedCustomMiss) {
                                if (customRoiMissStartedMs == 0L) customRoiMissStartedMs = nowElapsed
                                if (nowElapsed - customRoiMissStartedMs >= CUSTOM_ROI_FALLBACK_MS) {
                                    customRoiFallenBack = true
                                    MonitorSessionBus.update(
                                        MonitorSessionState.Scanning(
                                            roomId = -1L,
                                            roomName = roomLabel,
                                            statusMessage = "自定义区域 5 秒未命中，已回退全屏扫描…",
                                            quickMode = true,
                                        ),
                                    )
                                } else {
                                    MonitorSessionBus.update(
                                        MonitorSessionState.Scanning(
                                            roomId = -1L,
                                            roomName = roomLabel,
                                            statusMessage = "正在扫描自定义 OCR 区域…",
                                            quickMode = true,
                                        ),
                                    )
                                }
                                continue
                            }

                            val best = found.candidate
                            if (best != null && best.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                                activeRoi = found.lockedRoi ?: best.bounds
                                useUnifiedCountdownRoi = found.useUnifiedRoi
                                stabilizer.reset()
                                val firstRes = stabilizer.record(best, nowElapsed)
                                val hist = (firstRes as? StabilizationResult.Collecting)?.historySeconds
                                    ?: listOf(best.seconds)
                                MonitorSessionBus.update(
                                    MonitorSessionState.Scanning(
                                        roomId = -1L,
                                        roomName = roomLabel,
                                        statusMessage = "已锁定 ${best.rawText}，校验递减中…",
                                        activeRoi = activeRoi,
                                        historySeconds = hist,
                                        usingRoiMode = true,
                                        quickMode = true,
                                    ),
                                )
                            } else {
                                MonitorSessionBus.update(
                                    MonitorSessionState.Scanning(
                                        roomId = -1L,
                                        roomName = roomLabel,
                                        statusMessage = "未发现倒计时，请打开超级福袋弹窗…",
                                        quickMode = true,
                                    ),
                                )
                            }
                        } else {
                            var analysis = if (useUnifiedCountdownRoi) {
                                val (cropBmp, cropRect) = FramePreprocessor.cropSuperGiftCountdownUnified(
                                    frame = frame,
                                    roi = activeRoi,
                                    expandForTracking = true,
                                )
                                val roiBoxes = try {
                                    engine.recognize(cropBmp, cropRect)
                                } finally {
                                    cropBmp.recycle()
                                }
                                CandidateScorer.analyze(boxes = roiBoxes, savedRoi = activeRoi)
                            } else {
                                val (cropBmp, cropRect) = FramePreprocessor.cropRoiForOcr(frame, activeRoi)
                                val roiBoxes = try {
                                    engine.recognize(cropBmp, cropRect)
                                } finally {
                                    cropBmp.recycle()
                                }
                                CandidateScorer.analyze(boxes = roiBoxes, savedRoi = activeRoi)
                            }
                            if (!useUnifiedCountdownRoi && analysis.best == null && activeRoi.centerY in 0.48f..0.76f) {
                                val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(
                                    frame = frame,
                                    roi = activeRoi,
                                    expandForTracking = true,
                                )
                                val uBoxes = try {
                                    engine.recognize(uBmp, uRect)
                                } finally {
                                    uBmp.recycle()
                                }
                                val uAnalysis = CandidateScorer.analyze(boxes = uBoxes, savedRoi = activeRoi)
                                if (uAnalysis.best != null) {
                                    analysis = uAnalysis
                                    useUnifiedCountdownRoi = true
                                }
                            }
                            when (val result = stabilizer.record(analysis.best, nowElapsed)) {
                                is StabilizationResult.Confirmed -> {
                                    val confirmed = CountdownCandidate(
                                        seconds = result.seconds,
                                        rawText = result.rawText,
                                        bounds = result.bounds,
                                        baseConfidence = analysis.best?.baseConfidence ?: result.confidence,
                                        score = result.confidence,
                                        nearGiftKeyword = analysis.best?.nearGiftKeyword ?: false,
                                        isSuperGiftSheet = analysis.best?.isSuperGiftSheet
                                            ?: (result.bounds.centerY in 0.48f..0.76f),
                                    )
                                    val confirmedWall = System.currentTimeMillis()
                                    val repoForCheck = GiftBagRepository.getInstance(appContext)
                                    repoForCheck.applyDailyAutoExpireIfNeeded(
                                        nowWall = confirmedWall,
                                        nowElapsed = result.observedElapsedMs,
                                    )
                                    val alreadyMatched = RoomNameMatcher.findReusableLiveRoom(
                                        detectedHeaderName = detectedRoomName,
                                        rooms = repoForCheck.getRoomsSnapshot(),
                                        nowWall = confirmedWall,
                                        nowElapsed = result.observedElapsedMs,
                                    )
                                    if (alreadyMatched == null) {
                                        // Retry header OCR once on the confirmed frame in case frame 1 had motion blur/glare
                                        val (retryHeaderBmp, retryHeaderRect) = FramePreprocessor.cropTopHeaderStrip(frame)
                                        val retriedName = try {
                                            DouyinVisualLocator.extractRoomName(
                                                engine.recognize(retryHeaderBmp, retryHeaderRect),
                                            )
                                        } finally {
                                            retryHeaderBmp.recycle()
                                        }
                                        if (!retriedName.isNullOrBlank()) {
                                            detectedRoomName = retriedName
                                        }
                                    }
                                    val detectedPrizeName = if (confirmed.isSuperGiftSheet) {
                                        extractPrizeNameSafe(frame, confirmed.bounds, engine)
                                    } else {
                                        null
                                    }
                                    handleConfirmed(
                                        appContext = appContext,
                                        accessibility = accessibility,
                                        engine = engine,
                                        shotExecutor = shotExecutor,
                                        detectedRoomName = detectedRoomName,
                                        detectedPrizeName = detectedPrizeName,
                                        candidate = confirmed,
                                        observedElapsedMs = result.observedElapsedMs,
                                        autoFetchLink = autoFetchLink,
                                    )
                                    return
                                }
                                is StabilizationResult.LostRoi -> {
                                    activeRoi = null
                                    useUnifiedCountdownRoi = false
                                    MonitorSessionBus.update(
                                        MonitorSessionState.Scanning(
                                            roomId = -1L,
                                            roomName = roomLabel,
                                            statusMessage = "区域丢失，正在重新扫描…",
                                            quickMode = true,
                                        ),
                                    )
                                }
                                is StabilizationResult.Unstable -> {
                                    MonitorSessionBus.update(
                                        MonitorSessionState.Scanning(
                                            roomId = -1L,
                                            roomName = roomLabel,
                                            statusMessage = result.reason,
                                            activeRoi = activeRoi,
                                            usingRoiMode = true,
                                            quickMode = true,
                                        ),
                                    )
                                }
                                is StabilizationResult.Collecting -> {
                                    val chain = result.historySeconds.joinToString(" → ") { formatSeconds(it) }
                                    MonitorSessionBus.update(
                                        MonitorSessionState.Scanning(
                                            roomId = -1L,
                                            roomName = roomLabel,
                                            statusMessage = "校验递减：$chain",
                                            activeRoi = activeRoi,
                                            historySeconds = result.historySeconds,
                                            usingRoiMode = true,
                                            quickMode = true,
                                        ),
                                    )
                                }
                            }
                        }
                    } finally {
                        if (!frame.isRecycled) frame.recycle()
                    }
                }
            }
        }
    }

    private data class DiscoveryResult(
        val candidate: CountdownCandidate?,
        val lockedRoi: NormalizedRect?,
        val usedCustomMiss: Boolean = false,
        val useUnifiedRoi: Boolean = false,
    )

    private fun expandSuperSheetTrackingRoi(bounds: NormalizedRect): NormalizedRect {
        return NormalizedRect(
            left = (bounds.left - 0.03f).coerceAtLeast(0.38f),
            top = (bounds.top - 0.012f).coerceAtLeast(0.48f),
            right = maxOf(bounds.right + 0.06f, 0.94f).coerceAtMost(0.99f),
            bottom = (bounds.bottom + 0.012f).coerceAtMost(0.76f),
        ).clamped()
    }

    private fun resolveCountdownRowRect(sheetBoxes: List<OcrTextBox>): NormalizedRect {
        val anchor = sheetBoxes.firstOrNull { box ->
            box.bounds.centerY in 0.50f..0.72f &&
                (box.text.contains("后开奖") || box.text.contains("成功参与") || box.text.contains("福袋奖品"))
        } ?: return FramePreprocessor.SUPER_GIFT_COUNTDOWN_ROW_STRIP
        val top = (anchor.bounds.centerY - 0.042f).coerceIn(0.48f, 0.68f)
        val bottom = (anchor.bounds.centerY + 0.042f).coerceIn(top + 0.07f, 0.74f)
        return NormalizedRect(0.40f, top, 0.98f, bottom).clamped()
    }

    private fun runDiscovery(
        frame: Bitmap,
        engine: OcrEngine,
        customGlobalRoi: NormalizedRect?,
        customRoiFallenBack: Boolean,
    ): DiscoveryResult {
        if (customGlobalRoi != null && !customRoiFallenBack) {
            val (customBmp, customRect) = FramePreprocessor.cropRoiForOcr(frame, customGlobalRoi)
            val boxes = try {
                engine.recognize(customBmp, customRect)
            } finally {
                customBmp.recycle()
            }
            val analysis = CandidateScorer.analyze(boxes = boxes, savedRoi = customGlobalRoi)
            val best = analysis.best
            if (best != null && best.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                return DiscoveryResult(best, customGlobalRoi, usedCustomMiss = false)
            }
            if (customGlobalRoi.centerY in 0.48f..0.76f) {
                val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(
                    frame = frame,
                    roi = customGlobalRoi,
                    expandForTracking = true,
                )
                val uBoxes = try {
                    engine.recognize(uBmp, uRect)
                } finally {
                    uBmp.recycle()
                }
                val uBest = CandidateScorer.analyze(boxes = uBoxes, savedRoi = customGlobalRoi).best
                if (uBest != null && uBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                    return DiscoveryResult(uBest, customGlobalRoi, usedCustomMiss = false, useUnifiedRoi = true)
                }
            }
            return DiscoveryResult(null, null, usedCustomMiss = true)
        }

        // Fast path: upscaled bottom 「超级福袋」 sheet
        val (sheetBmp, sheetRect) = FramePreprocessor.cropSuperGiftSheetStrip(frame)
        val sheetBoxes = try {
            engine.recognize(sheetBmp, sheetRect)
        } finally {
            sheetBmp.recycle()
        }
        val sheetAnalysis = CandidateScorer.analyze(boxes = sheetBoxes)
        val sheetBest = sheetAnalysis.best
        if (sheetBest != null && sheetBest.isSuperGiftSheet && sheetBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
            return DiscoveryResult(sheetBest, sheetBest.bounds)
        }

        // Fast path 1b: Unified polarity pass for completed-task super gift sheet
        // ("任务已完成 等待开奖" renders bright white rounded pills with pink digits that standard OCR often drops)
        val hasSheetCue = DouyinVisualLocator.isSuperGiftSheetVisible(sheetBoxes) ||
            sheetBoxes.any { it.text.contains("参与") || it.text.contains("开奖") || it.text.contains("奖品") }
        var triedUnifiedPass = false
        val allBoxes = mutableListOf<OcrTextBox>()
        allBoxes += sheetBoxes
        if (hasSheetCue) {
            triedUnifiedPass = true
            val rowRect = resolveCountdownRowRect(sheetBoxes)
            val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(frame, rowRect)
            val uBoxes = try {
                engine.recognize(uBmp, uRect)
            } finally {
                uBmp.recycle()
            }
            allBoxes += uBoxes
            val uBest = CandidateScorer.analyze(boxes = allBoxes).best
            if (uBest != null && uBest.isSuperGiftSheet && uBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                return DiscoveryResult(
                    candidate = uBest,
                    lockedRoi = expandSuperSheetTrackingRoi(uBest.bounds),
                    useUnifiedRoi = true,
                )
            }
        }

        // Fallback 1: top-left outer badge strip (fast, targeted)
        val (stripBmp, stripRect) = FramePreprocessor.cropTopBadgeStrip(frame)
        try {
            allBoxes += engine.recognize(stripBmp, stripRect)
        } finally {
            stripBmp.recycle()
        }
        val stripAnalysis = CandidateScorer.analyze(boxes = allBoxes)
        if (stripAnalysis.best != null && stripAnalysis.best.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
            return DiscoveryResult(stripAnalysis.best, stripAnalysis.best.bounds)
        }

        // Fallback 2: downscaled full frame (540p short side, fast ML Kit pass)
        val fullBmp = FramePreprocessor.downscaleForFullScan(frame)
        try {
            allBoxes += engine.recognize(fullBmp, OcrEngine.FULL_FRAME)
        } finally {
            if (fullBmp !== frame && !fullBmp.isRecycled) fullBmp.recycle()
        }
        val analysis = CandidateScorer.analyze(boxes = allBoxes)
        val best = analysis.best
        if (best != null && best.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
            return DiscoveryResult(best, best.bounds)
        }

        // Fallback 3: final unified countdown strip check even if dark purple header text wasn't read
        if (!triedUnifiedPass) {
            val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(frame)
            val uBoxes = try {
                engine.recognize(uBmp, uRect)
            } finally {
                uBmp.recycle()
            }
            allBoxes += uBoxes
            val uBest = CandidateScorer.analyze(boxes = allBoxes).best
            if (uBest != null && uBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                return DiscoveryResult(
                    candidate = uBest,
                    lockedRoi = if (uBest.isSuperGiftSheet) expandSuperSheetTrackingRoi(uBest.bounds) else uBest.bounds,
                    useUnifiedRoi = uBest.isSuperGiftSheet,
                )
            }
        }
        return DiscoveryResult(best, best?.bounds)
    }

    private fun extractPrizeNameSafe(
        frame: Bitmap,
        countdownBounds: NormalizedRect,
        engine: OcrEngine,
    ): String? = runCatching {
        val (prizeBmp, prizeRect) = FramePreprocessor.cropSuperGiftPrizeStrip(frame, countdownBounds)
        try {
            DouyinVisualLocator.extractGiftPrizeName(engine.recognize(prizeBmp, prizeRect))
        } finally {
            prizeBmp.recycle()
        }
    }.getOrNull()

    private fun handleConfirmed(
        appContext: Context,
        accessibility: GiftAccessibilityService,
        engine: OcrEngine,
        shotExecutor: ExecutorService,
        detectedRoomName: String?,
        detectedPrizeName: String?,
        candidate: CountdownCandidate,
        observedElapsedMs: Long,
        autoFetchLink: Boolean,
    ) {
        val observedWallMs = System.currentTimeMillis()
        val labelName = detectedRoomName ?: "当前直播间"

        // Same-session smart skip-share: only reuse existing URL when still fresh (not ended/stale).
        // If the previous live broadcast ended or the link is old, fall through to fetch a fresh share link
        // so GiftBagDatabase.upsertRoom overwrites the stale URL in-place!
        val repo = GiftBagRepository.getInstance(appContext)
        repo.applyDailyAutoExpireIfNeeded(
            nowWall = observedWallMs,
            nowElapsed = observedElapsedMs,
        )
        val matchedRoom = RoomNameMatcher.findReusableLiveRoom(
            detectedHeaderName = detectedRoomName,
            rooms = repo.getRoomsSnapshot(),
            nowWall = observedWallMs,
            nowElapsed = observedElapsedMs,
        )
        Log.i(
            "TycheCapture",
            "confirmed sec=${candidate.seconds} header=${detectedRoomName ?: "<null>"} matched=${matchedRoom?.name ?: "<none>"} prize=${detectedPrizeName ?: "<null>"}",
        )
        if (matchedRoom != null) {
            repo.recordEvent(
                roomId = matchedRoom.id,
                remainingSeconds = candidate.seconds,
                confidence = candidate.score,
                source = EventSource.OCR,
                rawText = candidate.rawText,
                roi = candidate.bounds,
                observedAt = observedWallMs,
                observedElapsedRealtime = observedElapsedMs,
                status = EventStatus.SCHEDULED,
                prizeName = detectedPrizeName,
            )
            LoopPatrolCoordinator.notifyRoomManuallyCaptured(appContext, matchedRoom.id)
            GiftScheduler.scheduleNext(appContext)
            MonitorSessionBus.update(
                MonitorSessionState.QuickSaved(
                    roomName = matchedRoom.name,
                    remainingSeconds = candidate.seconds,
                    savedAtElapsedMs = observedElapsedMs,
                ),
            )
            val msg = "已更新：${matchedRoom.name} · ${formatSeconds(candidate.seconds)}"
            mainHandler.post { Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show() }
            return
        }

        if (!autoFetchLink) {
            MonitorSessionBus.update(
                MonitorSessionState.WaitingManualLink(
                    roomName = labelName,
                    confirmedSeconds = candidate.seconds,
                    observedElapsedMs = observedElapsedMs,
                    observedWallMs = observedWallMs,
                    confidence = candidate.score,
                    roi = candidate.bounds,
                    rawText = candidate.rawText,
                    statusMessage = "已锁定 ${formatSeconds(candidate.seconds)}，请点分享→分享链接后点悬浮条入队",
                    prizeName = detectedPrizeName,
                ),
            )
            return
        }

        // Auto-fetch share link for new live room
        fun updateFetchStatus(msg: String) {
            MonitorSessionBus.update(
                MonitorSessionState.AutoFetchingLink(
                    roomId = -1L,
                    roomName = labelName,
                    confirmedSeconds = candidate.seconds,
                    observedElapsedMs = observedElapsedMs,
                    observedWallMs = observedWallMs,
                    confidence = candidate.score,
                    roi = candidate.bounds,
                    rawText = candidate.rawText,
                    statusMessage = msg,
                    prizeName = detectedPrizeName,
                ),
            )
        }

        updateFetchStatus("已锁定 ${formatSeconds(candidate.seconds)}，正在关闭弹窗…")
        accessibility.dismissSuperGiftSheet()
        Thread.sleep(320L)
        if (cancelled.get()) return

        // Fast 0ms node check before resorting to Back
        if (accessibility.isSuperGiftSheetOpenByNode()) {
            accessibility.pressBack()
            Thread.sleep(360L)
            if (cancelled.get()) return
        }

        fun pollShareSheetOpen(steps: Int = 5): Boolean {
            for (waitStep in 0..steps) {
                Thread.sleep(120L)
                if (cancelled.get()) return false
                if (accessibility.isShareSheetOpen()) return true
            }
            return false
        }

        updateFetchStatus("正在打开分享面板…")
        accessibility.tapShareButton()
        var shareOpened = pollShareSheetOpen(steps = 5)
        if (cancelled.get()) return

        // If a floating product recommendation card ("小黄车商品推荐") blocked the Share button,
        // close only the floating card's × button and retry opening Share cleanly.
        if (!shareOpened && accessibility.dismissFloatingProductCardIfPresent()) {
            updateFetchStatus("正在关闭遮挡商品卡并重开分享…")
            Thread.sleep(260L)
            if (cancelled.get()) return
            accessibility.tapShareButton()
            shareOpened = pollShareSheetOpen(steps = 5)
            if (cancelled.get()) return
        }

        if (!shareOpened) {
            accessibility.tapNormalizedPoint(0.925f, 0.945f)
            shareOpened = pollShareSheetOpen(steps = 4)
            if (cancelled.get()) return
        }

        var copied = false
        var shareTapWallMs = 0L
        if (shareOpened) {
            // Allow share sheet slide-up animation to settle before clicking 「分享链接」
            Thread.sleep(SHARE_SHEET_SETTLE_MS)
            if (cancelled.get()) return

            for (attempt in 0..1) {
                if (cancelled.get()) return
                if (!accessibility.isShareSheetOpen()) break
                if (attempt == 1) {
                    updateFetchStatus("正在滑动查找「分享链接」…")
                    if (!accessibility.swipeShareSheetLeft()) break
                    Thread.sleep(550L)
                    if (!accessibility.isShareSheetOpen()) break
                } else {
                    updateFetchStatus("正在查找「分享链接」…")
                }

                val tapTime = System.currentTimeMillis()
                if (accessibility.tapShareLinkByNode()) {
                    shareTapWallMs = tapTime
                    copied = true
                    break
                }

                val shareShot = FloatingTriggerService.withAfkTransparentCapture {
                    accessibility.captureScreenBlocking(shotExecutor)
                }
                if (shareShot is AccessibilityShotResult.Success) {
                    val box = try {
                        val (shareBmp, shareRect) = FramePreprocessor.cropShareSheetStrip(shareShot.bitmap)
                        try {
                            DouyinVisualLocator.findCopyLinkBox(engine.recognize(shareBmp, shareRect))
                        } finally {
                            shareBmp.recycle()
                        }
                    } finally {
                        if (!shareShot.bitmap.isRecycled) shareShot.bitmap.recycle()
                    }
                    if (box != null && accessibility.isShareSheetOpen()) {
                        val tapY = (box.top - 0.035f).coerceAtLeast(0.65f)
                        val ocrTapTime = System.currentTimeMillis()
                        if (accessibility.tapNormalizedPoint(box.centerX, tapY)) {
                            shareTapWallMs = ocrTapTime
                            copied = true
                            break
                        }
                    }
                }
            }
        }

        if (copied) {
            updateFetchStatus("等待抖音生成短链并写入剪贴板…")
            var secondaryChecked = false
            var retriedTap = false
            val waitStart = SystemClock.elapsedRealtime()
            while (!cancelled.get()) {
                val waited = SystemClock.elapsedRealtime() - waitStart
                if (accessibility.isShareCopyConfirmed()) {
                    // Douyin confirmed 「链接已复制成功」 — wait briefly for ClipboardService commit
                    Thread.sleep(POST_COPY_CONFIRM_SETTLE_MS)
                    break
                }
                if (!secondaryChecked && waited >= 550L) {
                    secondaryChecked = true
                    if (accessibility.tapSecondaryCopyIfPresent()) {
                        shareTapWallMs = System.currentTimeMillis()
                    }
                }
                if (!retriedTap && waited >= 1050L && accessibility.isShareSheetOpen()) {
                    retriedTap = true
                    val retryTime = System.currentTimeMillis()
                    if (accessibility.tapShareLinkByNode()) {
                        shareTapWallMs = retryTime
                    }
                }
                if (waited >= SHARE_COPY_WAIT_MAX_MS) {
                    break
                }
                Thread.sleep(SHARE_COPY_POLL_MS)
            }
            if (cancelled.get()) return
            MonitorSessionBus.update(
                MonitorSessionState.WaitingManualLink(
                    roomName = labelName,
                    confirmedSeconds = candidate.seconds,
                    observedElapsedMs = observedElapsedMs,
                    observedWallMs = observedWallMs,
                    confidence = candidate.score,
                    roi = candidate.bounds,
                    rawText = candidate.rawText,
                    statusMessage = "正在读取剪贴板链接并入队…",
                    prizeName = detectedPrizeName,
                ),
            )
            mainHandler.post {
                runCatching {
                    appContext.startActivity(
                        ClipboardBridgeActivity.startIntent(
                            context = appContext,
                            fromAutoFetch = true,
                            minClipTimestamp = shareTapWallMs,
                        ),
                    )
                }
            }
            return
        }

        val err = "未自动找到「分享链接」，请手动点分享→分享链接后点悬浮条入队"
        MonitorSessionBus.update(
            MonitorSessionState.WaitingManualLink(
                roomName = labelName,
                confirmedSeconds = candidate.seconds,
                observedElapsedMs = observedElapsedMs,
                observedWallMs = observedWallMs,
                confidence = candidate.score,
                roi = candidate.bounds,
                rawText = candidate.rawText,
                statusMessage = err,
                autoFetchError = err,
                prizeName = detectedPrizeName,
            ),
        )
    }

    private fun formatSeconds(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        return "%02d:%02d".format(safe / 60, safe % 60)
    }

    private const val SHOT_INTERVAL_MS = 1050L
    private const val CUSTOM_ROI_FALLBACK_MS = 5000L
    private const val SHARE_SHEET_SETTLE_MS = 180L
    private const val SHARE_COPY_POLL_MS = 120L
    private const val SHARE_COPY_WAIT_MAX_MS = 2200L
    private const val POST_COPY_CONFIRM_SETTLE_MS = 200L
    private const val TIMEOUT_MS = 35_000L
}
