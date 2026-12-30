package com.example.giftbag.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.giftbag.MainActivity
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.data.EventSource
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.data.RoomNameMatcher
import com.example.giftbag.data.SettingsStore
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.patrol.LoopPatrolCoordinator
import com.example.giftbag.scheduler.GiftScheduler
import com.example.giftbag.ocr.CandidateScorer
import com.example.giftbag.ocr.CountdownCandidate
import com.example.giftbag.ocr.CountdownStabilizer
import com.example.giftbag.ocr.DouyinVisualLocator
import com.example.giftbag.ocr.FramePreprocessor
import com.example.giftbag.ocr.MlKitChineseOcrEngine
import com.example.giftbag.ocr.OcrEngine
import com.example.giftbag.ocr.OcrTextBox
import com.example.giftbag.ocr.StabilizationResult
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

class ScreenCaptureService : Service() {
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var ocrExecutor: ExecutorService? = null

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var ocrEngine: OcrEngine? = null

    private val busy = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val fetchingLink = AtomicBoolean(false)
    private val latestFrameForLinkFetch = AtomicReference<Bitmap?>(null)

    private var roomId: Long = -1L
    private var roomName: String = ""
    private var detectedRoomName: String? = null
    private var quickMode: Boolean = false
    private var autoFetchLink: Boolean = false
    private var savedRoi: NormalizedRect? = null
    private var customGlobalRoi: NormalizedRect? = null
    private var customRoiFallenBack: Boolean = false
    private var customRoiMissStartedMs: Long = 0L
    private var activeRoi: NormalizedRect? = null
    private var useUnifiedCountdownRoi: Boolean = false
    private var startedElapsedMs: Long = 0L
    private var firstDiscoveryElapsedMs: Long = 0L
    private var lastFrameProcessedElapsedMs: Long = 0L
    private var settleUntilElapsedMs: Long = 0L

    private var lastLowConfCandidate: CountdownCandidate? = null
    private var lastCandidates: List<CountdownCandidate> = emptyList()
    private val stabilizer = CountdownStabilizer()
    private var captureWidth: Int = 720
    private var captureHeight: Int = 1600

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
        captureThread = HandlerThread("GiftCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)
        ocrExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GiftOcrThread").apply { priority = Thread.NORM_PRIORITY - 1 }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndFinish(cancelled = true)
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val isQuick = intent.getBooleanExtra(EXTRA_QUICK_MODE, false)
                val targetRoomId = intent.getLongExtra(EXTRA_ROOM_ID, -1L)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = intent.parcelable<Intent>(EXTRA_RESULT_DATA)
                val autoOpenDouyin = intent.getBooleanExtra(EXTRA_AUTO_OPEN_DOUYIN, false)
                val shouldAutoFetch = intent.getBooleanExtra(EXTRA_AUTO_FETCH_LINK, false)

                if (resultCode == 0 || data == null || (!isQuick && targetRoomId <= 0L)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (projection != null) {
                    return START_NOT_STICKY
                }

                var launchUrl: String? = null
                if (isQuick) {
                    roomId = -1L
                    roomName = "当前直播间"
                    savedRoi = null
                } else {
                    val repo = GiftBagRepository.getInstance(this)
                    val roomEntry = repo.getRoom(targetRoomId)
                    if (roomEntry == null) {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    roomId = targetRoomId
                    roomName = roomEntry.room.name
                    savedRoi = roomEntry.room.savedRoi
                    launchUrl = roomEntry.room.url
                }

                quickMode = isQuick
                autoFetchLink = isQuick && shouldAutoFetch
                customGlobalRoi = SettingsStore.customOcrRoi(this)
                customRoiFallenBack = false
                customRoiMissStartedMs = 0L
                detectedRoomName = null
                stopping.set(false)
                busy.set(false)
                fetchingLink.set(false)
                replaceLatestLinkFrame(null)
                activeRoi = null
                lastLowConfCandidate = null
                lastCandidates = emptyList()
                stabilizer.reset()

                val nowElapsed = SystemClock.elapsedRealtime()
                startedElapsedMs = nowElapsed
                firstDiscoveryElapsedMs = 0L
                lastFrameProcessedElapsedMs = 0L
                settleUntilElapsedMs = if (autoOpenDouyin) nowElapsed + SETTLE_DELAY_MS else nowElapsed + 350L

                val initialNotification = buildServiceNotification(
                    if (quickMode) "正在识别超级福袋倒计时…" else "正在识别「$roomName」的福袋倒计时…",
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, initialNotification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                } else {
                    startForeground(NOTIFICATION_ID, initialNotification)
                }

                MonitorSessionBus.update(
                    MonitorSessionState.Scanning(
                        roomId = roomId,
                        roomName = roomName,
                        statusMessage = if (autoOpenDouyin) "正在切换到抖音直播间…" else "正在扫描超级福袋倒计时…",
                        quickMode = quickMode,
                    ),
                )

                if (autoOpenDouyin && !launchUrl.isNullOrBlank()) {
                    DouyinLauncher.open(this, launchUrl)
                }

                val started = startCapture(resultCode, data)
                if (!started) {
                    emitError("无法启动屏幕捕获，请重新授权", null, emptyList())
                    stopAndFinish(cancelled = false)
                }
                return START_NOT_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    private fun startCapture(resultCode: Int, data: Intent): Boolean {
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return false
        val handler = captureHandler ?: return false
        return runCatching {
            val mediaProjection = manager.getMediaProjection(resultCode, data) ?: return false
            projection = mediaProjection

            val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            val bounds = windowManager.currentWindowMetrics.bounds
            val realW = bounds.width().coerceAtLeast(360)
            val realH = bounds.height().coerceAtLeast(640)
            val scale = (TARGET_SHORT_SIDE.toFloat() / minOf(realW, realH).toFloat()).coerceAtMost(1f)
            captureWidth = ((realW * scale).roundToInt() / 2) * 2
            captureHeight = ((realH * scale).roundToInt() / 2) * 2
            captureWidth = captureWidth.coerceAtLeast(360)
            captureHeight = captureHeight.coerceAtLeast(640)
            val densityDpi = resources.configuration.densityDpi

            mediaProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!stopping.get()) {
                        emitError("屏幕捕获已停止", null, lastCandidates)
                        stopAndFinish(cancelled = false)
                    }
                }
            }, handler)

            val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener({ source -> onImageAvailable(source) }, handler)
            imageReader = reader

            virtualDisplay = mediaProjection.createVirtualDisplay(
                "GiftBagReminderCapture",
                captureWidth,
                captureHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
            true
        }.getOrDefault(false)
    }

    private fun onImageAvailable(reader: ImageReader) {
        if (stopping.get()) {
            runCatching { reader.acquireLatestImage()?.close() }
            return
        }

        // During auto-link-fetch phase, keep only the newest frame for OCR copy-link fallback
        if (fetchingLink.get()) {
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
            val bitmap = runCatching {
                FramePreprocessor.imageToBitmap(image, captureWidth, captureHeight)
            }.getOrNull()
            image.close()
            if (bitmap != null) {
                replaceLatestLinkFrame(bitmap)
            }
            return
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - startedElapsedMs > TIMEOUT_MS) {
            runCatching { reader.acquireLatestImage()?.close() }
            handleTimeout()
            return
        }
        if (nowElapsed < settleUntilElapsedMs || nowElapsed - lastFrameProcessedElapsedMs < FRAME_INTERVAL_MS || busy.get()) {
            runCatching { reader.acquireLatestImage()?.close() }
            return
        }

        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        val bitmap = runCatching {
            FramePreprocessor.imageToBitmap(image, captureWidth, captureHeight)
        }.getOrNull()
        image.close()

        if (bitmap == null) return
        if (!busy.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        lastFrameProcessedElapsedMs = nowElapsed

        val executor = ocrExecutor
        if (executor == null || executor.isShutdown) {
            bitmap.recycle()
            busy.set(false)
            return
        }

        executor.execute {
            try {
                if (!stopping.get() && !fetchingLink.get()) {
                    processFrame(bitmap, nowElapsed)
                }
            } catch (_: Throwable) {
                if (!stopping.get() && !fetchingLink.get()) {
                    updateScanningStatus("识别出错，正在重试…", null, emptyList())
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
                busy.set(false)
            }
        }
    }

    private fun getOrCreateOcrEngine(): OcrEngine {
        return ocrEngine ?: MlKitChineseOcrEngine.shared().also { ocrEngine = it }
    }

    private fun processFrame(frame: Bitmap, nowElapsed: Long) {
        val engine = getOrCreateOcrEngine()
        val currentRoi = activeRoi
        if (currentRoi == null) {
            runDiscoveryPass(engine, frame, nowElapsed)
        } else {
            runRoiVerificationPass(engine, frame, currentRoi, nowElapsed)
        }
    }

    private fun runDiscoveryPass(engine: OcrEngine, frame: Bitmap, nowElapsed: Long) {
        val allBoxes = mutableListOf<OcrTextBox>()

        // Pass 1: In quick mode, read room name from top header once
        if (quickMode && detectedRoomName == null) {
            val (headerBmp, headerRect) = FramePreprocessor.cropTopHeaderStrip(frame)
            try {
                val headerBoxes = engine.recognize(headerBmp, headerRect)
                DouyinVisualLocator.extractRoomName(headerBoxes)?.let { found ->
                    detectedRoomName = found
                    roomName = found
                }
            } finally {
                headerBmp.recycle()
            }
        }

        // Pass 1b: Honor user-saved global custom OCR ROI first (fall back to full screen after 5s miss)
        val userRoi = customGlobalRoi
        if (userRoi != null && !customRoiFallenBack) {
            val (customBmp, customRect) = FramePreprocessor.cropRoiForOcr(frame, userRoi)
            val customBoxes = try {
                engine.recognize(customBmp, customRect)
            } finally {
                customBmp.recycle()
            }
            val customAnalysis = CandidateScorer.analyze(
                boxes = customBoxes,
                savedRoi = userRoi,
            )
            val customBest = customAnalysis.best
            if (customBest != null && customBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                customRoiMissStartedMs = 0L
                lastCandidates = customAnalysis.candidates
                firstDiscoveryElapsedMs = 0L
                activeRoi = userRoi
                stabilizer.reset()
                val initialResult = stabilizer.record(customBest, nowElapsed)
                val history = (initialResult as? StabilizationResult.Collecting)?.historySeconds ?: listOf(customBest.seconds)
                val preview = if (quickMode) null else FramePreprocessor.createPreviewThumbnail(frame)
                MonitorSessionBus.update(
                    MonitorSessionState.Scanning(
                        roomId = roomId,
                        roomName = roomName,
                        statusMessage = "已命中自定义区域 ${customBest.rawText}，正在校验递减…",
                        previewBitmap = preview,
                        candidates = customAnalysis.candidates,
                        activeRoi = userRoi,
                        historySeconds = history,
                        usingRoiMode = true,
                        quickMode = quickMode,
                    ),
                )
                return
            }
            if (customRoiMissStartedMs == 0L) {
                customRoiMissStartedMs = nowElapsed
            }
            if (nowElapsed - customRoiMissStartedMs < CUSTOM_ROI_FALLBACK_MS) {
                val preview = if (quickMode) null else FramePreprocessor.createPreviewThumbnail(frame)
                updateScanningStatus("正在扫描自定义 OCR 区域…", preview, customAnalysis.candidates)
                return
            }
            customRoiFallenBack = true
            updateScanningStatus("自定义区域 5 秒未命中，已回退全屏扫描…", null, emptyList())
        }

        // Pass 2: Upscaled bottom 「超级福袋」 sheet strip (accurate countdown lives here!)
        val (sheetBmp, sheetRect) = FramePreprocessor.cropSuperGiftSheetStrip(frame)
        val sheetBoxes = try {
            engine.recognize(sheetBmp, sheetRect)
        } finally {
            sheetBmp.recycle()
        }
        allBoxes += sheetBoxes

        val sheetAnalysis = CandidateScorer.analyze(
            boxes = sheetBoxes,
            savedRoi = savedRoi,
        )
        val sheetBest = sheetAnalysis.best
        if (sheetBest != null && sheetBest.isSuperGiftSheet && sheetBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
            // Fast path: lock directly onto the accurate 「超级福袋」 sheet countdown
            lastCandidates = sheetAnalysis.candidates
            firstDiscoveryElapsedMs = 0L
            activeRoi = sheetBest.bounds
            useUnifiedCountdownRoi = false
            stabilizer.reset()
            val initialResult = stabilizer.record(sheetBest, nowElapsed)
            val history = (initialResult as? StabilizationResult.Collecting)?.historySeconds ?: listOf(sheetBest.seconds)
            val preview = if (quickMode) null else FramePreprocessor.createPreviewThumbnail(frame)
            MonitorSessionBus.update(
                MonitorSessionState.Scanning(
                    roomId = roomId,
                    roomName = roomName,
                    statusMessage = "已锁定超级福袋 ${sheetBest.rawText}，正在校验递减…",
                    previewBitmap = preview,
                    candidates = sheetAnalysis.candidates,
                    activeRoi = sheetBest.bounds,
                    historySeconds = history,
                    usingRoiMode = true,
                    quickMode = quickMode,
                ),
            )
            return
        }

        // Pass 2b: Unified polarity pass for completed-task super gift sheet (white pills with pink digits)
        val hasSheetCue = DouyinVisualLocator.isSuperGiftSheetVisible(sheetBoxes) ||
            sheetBoxes.any { it.text.contains("参与") || it.text.contains("开奖") || it.text.contains("奖品") }
        if (hasSheetCue) {
            val anchor = sheetBoxes.firstOrNull { box ->
                box.bounds.centerY in 0.50f..0.72f &&
                    (box.text.contains("后开奖") || box.text.contains("成功参与") || box.text.contains("福袋奖品"))
            }
            val rowRect = if (anchor != null) {
                val top = (anchor.bounds.centerY - 0.042f).coerceIn(0.48f, 0.68f)
                val bottom = (anchor.bounds.centerY + 0.042f).coerceIn(top + 0.07f, 0.74f)
                NormalizedRect(0.40f, top, 0.98f, bottom).clamped()
            } else {
                FramePreprocessor.SUPER_GIFT_COUNTDOWN_ROW_STRIP
            }
            val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(frame, rowRect)
            val uBoxes = try {
                engine.recognize(uBmp, uRect)
            } finally {
                uBmp.recycle()
            }
            allBoxes += uBoxes
            val uAnalysis = CandidateScorer.analyze(boxes = allBoxes, savedRoi = savedRoi)
            val uBest = uAnalysis.best
            if (uBest != null && uBest.isSuperGiftSheet && uBest.score >= CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
                val trackingRoi = NormalizedRect(
                    left = (uBest.bounds.left - 0.03f).coerceAtLeast(0.38f),
                    top = (uBest.bounds.top - 0.012f).coerceAtLeast(0.48f),
                    right = maxOf(uBest.bounds.right + 0.06f, 0.94f).coerceAtMost(0.99f),
                    bottom = (uBest.bounds.bottom + 0.012f).coerceAtMost(0.76f),
                ).clamped()
                lastCandidates = uAnalysis.candidates
                firstDiscoveryElapsedMs = 0L
                activeRoi = trackingRoi
                useUnifiedCountdownRoi = true
                stabilizer.reset()
                val initialResult = stabilizer.record(uBest, nowElapsed)
                val history = (initialResult as? StabilizationResult.Collecting)?.historySeconds ?: listOf(uBest.seconds)
                val preview = if (quickMode) null else FramePreprocessor.createPreviewThumbnail(frame)
                MonitorSessionBus.update(
                    MonitorSessionState.Scanning(
                        roomId = roomId,
                        roomName = roomName,
                        statusMessage = "已锁定超级福袋 ${uBest.rawText}，正在校验递减…",
                        previewBitmap = preview,
                        candidates = uAnalysis.candidates,
                        activeRoi = trackingRoi,
                        historySeconds = history,
                        usingRoiMode = true,
                        quickMode = quickMode,
                    ),
                )
                return
            }
        }

        // Pass 3: Fallback full-screen + top-left badge strip (outer live screen)
        allBoxes += engine.recognize(frame, OcrEngine.FULL_FRAME)
        val (stripBmp, stripRect) = FramePreprocessor.cropTopBadgeStrip(frame)
        try {
            allBoxes += engine.recognize(stripBmp, stripRect)
        } finally {
            stripBmp.recycle()
        }

        if (stopping.get()) return

        val colorHints = mutableMapOf<NormalizedRect, Float>()
        for (box in allBoxes) {
            if (box.bounds.centerY in 0.058f..0.40f) {
                colorHints[box.bounds] = FramePreprocessor.computeBadgeColorHint(frame, box.bounds)
            }
        }

        val analysis = CandidateScorer.analyze(
            boxes = allBoxes,
            savedRoi = savedRoi,
            badgeColorHints = colorHints,
        )
        lastCandidates = analysis.candidates
        val preview = if (quickMode) null else FramePreprocessor.createPreviewThumbnail(frame)

        // Multiple competing countdowns -> stop immediately and let user pick (in-app mode)
        if (!quickMode && analysis.hasConflict && analysis.candidates.size >= 2) {
            MonitorSessionBus.update(
                MonitorSessionState.PendingConfirmation(
                    roomId = roomId,
                    roomName = roomName,
                    previewBitmap = preview,
                    candidates = analysis.candidates,
                    selectedCandidate = analysis.best,
                    observedElapsedMs = nowElapsed,
                    observedWallMs = System.currentTimeMillis(),
                    hasConflict = true,
                    lowConfidenceWarning = false,
                    statusMessage = "检测到多个倒计时，请点选正确的福袋区域",
                ),
            )
            postResultNotification("检测到多个倒计时", "请回到 Tyche 点选「$roomName」的正确倒计时")
            stopAndFinish(cancelled = false)
            return
        }

        val best = analysis.best
        if (best == null) {
            firstDiscoveryElapsedMs = 0L
            updateScanningStatus("未发现倒计时，请确保已打开超级福袋弹窗…", preview, emptyList())
            return
        }

        if (best.score < CountdownStabilizer.MIN_CONFIDENCE_DEFAULT) {
            if (firstDiscoveryElapsedMs == 0L) firstDiscoveryElapsedMs = nowElapsed
            lastLowConfCandidate = best
            if (!quickMode && nowElapsed - firstDiscoveryElapsedMs >= LOW_CONF_SETTLE_MS) {
                MonitorSessionBus.update(
                    MonitorSessionState.PendingConfirmation(
                        roomId = roomId,
                        roomName = roomName,
                        previewBitmap = preview,
                        candidates = analysis.candidates,
                        selectedCandidate = best,
                        observedElapsedMs = nowElapsed,
                        observedWallMs = System.currentTimeMillis(),
                        hasConflict = false,
                        lowConfidenceWarning = true,
                        statusMessage = "识别置信度较低，请核对或手动输入倒计时",
                    ),
                )
                postResultNotification("请确认倒计时", "「$roomName」置信度偏低，点击返回核对")
                stopAndFinish(cancelled = false)
                return
            }
            updateScanningStatus("发现低置信度候选 ${best.rawText}，继续核验…", preview, analysis.candidates)
            return
        }

        firstDiscoveryElapsedMs = 0L
        activeRoi = best.bounds
        stabilizer.reset()
        val initialResult = stabilizer.record(best, nowElapsed)
        val history = (initialResult as? StabilizationResult.Collecting)?.historySeconds ?: listOf(best.seconds)
        MonitorSessionBus.update(
            MonitorSessionState.Scanning(
                roomId = roomId,
                roomName = roomName,
                statusMessage = "已锁定 ${best.rawText}，等待递减校验…",
                previewBitmap = preview,
                candidates = analysis.candidates,
                activeRoi = best.bounds,
                historySeconds = history,
                usingRoiMode = true,
                quickMode = quickMode,
            ),
        )
    }

    private fun runRoiVerificationPass(
        engine: OcrEngine,
        frame: Bitmap,
        roi: NormalizedRect,
        nowElapsed: Long,
    ) {
        val (cropBmp, cropRect) = if (useUnifiedCountdownRoi) {
            FramePreprocessor.cropSuperGiftCountdownUnified(frame, roi, expandForTracking = true)
        } else {
            FramePreprocessor.cropRoiForOcr(frame, roi)
        }
        val roiBoxes = try {
            engine.recognize(cropBmp, cropRect)
        } finally {
            cropBmp.recycle()
        }
        if (stopping.get()) return

        val colorHints = mutableMapOf<NormalizedRect, Float>()
        for (box in roiBoxes) {
            if (box.bounds.centerY < 0.45f) {
                colorHints[box.bounds] = FramePreprocessor.computeBadgeColorHint(frame, box.bounds)
            }
        }

        var analysis = CandidateScorer.analyze(
            boxes = roiBoxes,
            savedRoi = roi,
            badgeColorHints = colorHints,
        )
        if (!useUnifiedCountdownRoi && analysis.best == null && roi.centerY in 0.48f..0.76f) {
            val (uBmp, uRect) = FramePreprocessor.cropSuperGiftCountdownUnified(frame, roi, expandForTracking = true)
            val uBoxes = try {
                engine.recognize(uBmp, uRect)
            } finally {
                uBmp.recycle()
            }
            if (stopping.get()) return
            val uAnalysis = CandidateScorer.analyze(boxes = uBoxes, savedRoi = roi)
            if (uAnalysis.best != null) {
                analysis = uAnalysis
                useUnifiedCountdownRoi = true
            }
        }
        val best = analysis.best
        when (val result = stabilizer.record(best, nowElapsed)) {
            is StabilizationResult.Confirmed -> {
                val confirmedCandidate = CountdownCandidate(
                    seconds = result.seconds,
                    rawText = result.rawText,
                    bounds = result.bounds,
                    baseConfidence = best?.baseConfidence ?: result.confidence,
                    score = result.confidence,
                    nearGiftKeyword = best?.nearGiftKeyword ?: false,
                    isSuperGiftSheet = best?.isSuperGiftSheet ?: (result.bounds.centerY in 0.48f..0.76f),
                )

                if (quickMode) {
                    val prizeName = if (confirmedCandidate.isSuperGiftSheet) {
                        runCatching {
                            val (pBmp, pRect) = FramePreprocessor.cropSuperGiftPrizeStrip(frame, confirmedCandidate.bounds)
                            try {
                                DouyinVisualLocator.extractGiftPrizeName(engine.recognize(pBmp, pRect))
                            } finally {
                                pBmp.recycle()
                            }
                        }.getOrNull()
                    } else {
                        null
                    }
                    handleQuickModeConfirmed(engine, confirmedCandidate, result.observedElapsedMs, prizeName)
                    return
                }

                val preview = FramePreprocessor.createPreviewThumbnail(frame)
                val mergedCandidates = buildList {
                    add(confirmedCandidate)
                    lastCandidates.filter {
                        it.seconds != confirmedCandidate.seconds &&
                            it.bounds.distanceTo(confirmedCandidate.bounds) > 0.06f
                    }.take(4).forEach { add(it) }
                }
                MonitorSessionBus.update(
                    MonitorSessionState.PendingConfirmation(
                        roomId = roomId,
                        roomName = roomName,
                        previewBitmap = preview,
                        candidates = mergedCandidates,
                        selectedCandidate = confirmedCandidate,
                        observedElapsedMs = result.observedElapsedMs,
                        observedWallMs = System.currentTimeMillis(),
                        hasConflict = false,
                        lowConfidenceWarning = false,
                        historySeconds = result.historySeconds,
                        statusMessage = "已稳定识别倒计时 ${formatSeconds(result.seconds)}，请确认加入队列",
                    ),
                )
                postResultNotification(
                    "已识别倒计时 ${formatSeconds(result.seconds)}",
                    "点击返回确认将「$roomName」加入队列",
                )
                stopAndFinish(cancelled = false)
            }

            is StabilizationResult.LostRoi -> {
                activeRoi = null
                useUnifiedCountdownRoi = false
                val preview = if (quickMode) null else FramePreprocessor.createPreviewThumbnail(frame)
                updateScanningStatus("区域丢失，正在重新全屏扫描…", preview, lastCandidates)
            }

            is StabilizationResult.Unstable -> {
                updateScanningStatus(result.reason, keepCurrentPreview(), lastCandidates)
            }

            is StabilizationResult.Collecting -> {
                val chain = result.historySeconds.joinToString(" → ") { formatSeconds(it) }
                MonitorSessionBus.update(
                    MonitorSessionState.Scanning(
                        roomId = roomId,
                        roomName = roomName,
                        statusMessage = "正在校验递减：$chain",
                        previewBitmap = keepCurrentPreview(),
                        candidates = if (analysis.candidates.isNotEmpty()) analysis.candidates else lastCandidates,
                        activeRoi = result.lastCandidate.bounds,
                        historySeconds = result.historySeconds,
                        usingRoiMode = true,
                        quickMode = quickMode,
                    ),
                )
            }
        }
    }

    private fun handleQuickModeConfirmed(
        engine: OcrEngine,
        candidate: CountdownCandidate,
        observedElapsedMs: Long,
        detectedPrizeName: String? = null,
    ) {
        val observedWallMs = System.currentTimeMillis()
        val labelName = detectedRoomName ?: "当前直播间"

        // Smart skip-share: only reuse existing URL if the live session link is still fresh.
        // Stale or ended-broadcast links fall through to re-fetch a fresh share link and update in-place.
        val repo = GiftBagRepository.getInstance(this)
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
            LoopPatrolCoordinator.notifyRoomManuallyCaptured(applicationContext, matchedRoom.id)
            GiftScheduler.scheduleNext(this)
            MonitorSessionBus.update(
                MonitorSessionState.QuickSaved(
                    roomName = matchedRoom.name,
                    remainingSeconds = candidate.seconds,
                    savedAtElapsedMs = observedElapsedMs,
                ),
            )
            val toastMsg = "已更新：${matchedRoom.name} · ${formatSeconds(candidate.seconds)}"
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(applicationContext, toastMsg, Toast.LENGTH_SHORT).show()
            }
            stopAndFinish(cancelled = false)
            return
        }

        val accessibility = GiftAccessibilityService.instance

        if (autoFetchLink && accessibility != null) {
            fetchingLink.set(true)
            runAutoFetchShareLink(
                engine = engine,
                accessibility = accessibility,
                labelName = labelName,
                detectedPrizeName = detectedPrizeName,
                candidate = candidate,
                observedElapsedMs = observedElapsedMs,
                observedWallMs = observedWallMs,
            )
            return
        }

        // Manual fallback (no Accessibility or auto-fetch disabled): release capture immediately
        MonitorSessionBus.update(
            MonitorSessionState.WaitingManualLink(
                roomName = labelName,
                confirmedSeconds = candidate.seconds,
                observedElapsedMs = observedElapsedMs,
                observedWallMs = observedWallMs,
                confidence = candidate.score,
                roi = candidate.bounds,
                rawText = candidate.rawText,
                statusMessage = "已锁定 ${formatSeconds(candidate.seconds)}，请点分享→复制链接后点悬浮条入队",
                prizeName = detectedPrizeName,
            ),
        )
        postResultNotification(
            "已捕获倒计时 ${formatSeconds(candidate.seconds)}",
            "请点「分享 → 复制链接」，再点悬浮条或回到应用一键入队",
        )
        stopAndFinish(cancelled = false)
    }

    private fun runAutoFetchShareLink(
        engine: OcrEngine,
        accessibility: GiftAccessibilityService,
        labelName: String,
        detectedPrizeName: String?,
        candidate: CountdownCandidate,
        observedElapsedMs: Long,
        observedWallMs: Long,
    ) {
        fun updateFetchStatus(msg: String) {
            MonitorSessionBus.update(
                MonitorSessionState.AutoFetchingLink(
                    roomId = roomId,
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

        try {
            updateFetchStatus("已锁定 ${formatSeconds(candidate.seconds)}，正在关闭弹窗…")
            accessibility.dismissSuperGiftSheet()
            Thread.sleep(550L)
            if (stopping.get()) return

            // Verify sheet closed; if still open, send Back once
            val checkFrame = latestFrameForLinkFetch.getAndSet(null)
            if (checkFrame != null && !checkFrame.isRecycled) {
                val stillOpen = try {
                    val (stripBmp, stripRect) = FramePreprocessor.cropSuperGiftSheetStrip(checkFrame)
                    try {
                        DouyinVisualLocator.isSuperGiftSheetVisible(engine.recognize(stripBmp, stripRect))
                    } finally {
                        stripBmp.recycle()
                    }
                } finally {
                    checkFrame.recycle()
                }
                if (stillOpen) {
                    accessibility.pressBack()
                    Thread.sleep(500L)
                    if (stopping.get()) return
                }
            }

            fun pollShareSheetOpen(steps: Int = 5): Boolean {
                for (step in 0..steps) {
                    Thread.sleep(120L)
                    if (stopping.get()) return false
                    if (accessibility.isShareSheetOpen()) return true
                }
                return false
            }

            updateFetchStatus("正在打开分享面板…")
            accessibility.tapShareButton()
            var shareOpened = pollShareSheetOpen(steps = 5)
            if (stopping.get()) return

            if (!shareOpened && accessibility.dismissFloatingProductCardIfPresent()) {
                updateFetchStatus("正在关闭遮挡商品卡并重开分享…")
                Thread.sleep(260L)
                if (stopping.get()) return
                accessibility.tapShareButton()
                shareOpened = pollShareSheetOpen(steps = 5)
                if (stopping.get()) return
            }

            if (!shareOpened) {
                accessibility.tapNormalizedPoint(0.925f, 0.945f)
                shareOpened = pollShareSheetOpen(steps = 4)
                if (stopping.get()) return
            }

            var copied = false
            var shareTapWallMs = 0L
            if (shareOpened) {
                Thread.sleep(180L)
                if (stopping.get()) return

                for (attempt in 0..1) {
                    if (stopping.get()) return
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

                    val shareFrame = latestFrameForLinkFetch.getAndSet(null)
                    if (shareFrame != null && !shareFrame.isRecycled) {
                        val shareLinkBox = try {
                            val (shareBmp, shareRect) = FramePreprocessor.cropShareSheetStrip(shareFrame)
                            try {
                                DouyinVisualLocator.findCopyLinkBox(engine.recognize(shareBmp, shareRect))
                            } finally {
                                shareBmp.recycle()
                            }
                        } finally {
                            shareFrame.recycle()
                        }
                        if (shareLinkBox != null && accessibility.isShareSheetOpen()) {
                            val tapY = (shareLinkBox.top - 0.035f).coerceAtLeast(0.65f)
                            val ocrTapTime = System.currentTimeMillis()
                            if (accessibility.tapNormalizedPoint(shareLinkBox.centerX, tapY)) {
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
                // Keep Douyin foreground until 「链接已复制成功」 appears (or max settle window)
                var secondaryChecked = false
                var retriedTap = false
                val waitStart = SystemClock.elapsedRealtime()
                while (!stopping.get()) {
                    val waited = SystemClock.elapsedRealtime() - waitStart
                    if (accessibility.isShareCopyConfirmed()) {
                        Thread.sleep(200L)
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
                    if (waited >= 2200L) {
                        break
                    }
                    Thread.sleep(120L)
                }
                if (stopping.get()) return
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
                stopAndFinish(cancelled = false)
                runCatching {
                    startActivity(
                        ClipboardBridgeActivity.startIntent(
                            context = this,
                            fromAutoFetch = true,
                            minClipTimestamp = shareTapWallMs,
                        ),
                    )
                }
                return
            }

            fallbackToManualLink(
                labelName = labelName,
                detectedPrizeName = detectedPrizeName,
                candidate = candidate,
                observedElapsedMs = observedElapsedMs,
                observedWallMs = observedWallMs,
                error = "未自动找到「分享链接」，请手动点分享→分享链接后点悬浮条入队",
            )
        } catch (_: Throwable) {
            fallbackToManualLink(
                labelName = labelName,
                detectedPrizeName = detectedPrizeName,
                candidate = candidate,
                observedElapsedMs = observedElapsedMs,
                observedWallMs = observedWallMs,
                error = "自动取链中断，请手动点分享→分享链接后点悬浮条入队",
            )
        }
    }

    private fun fallbackToManualLink(
        labelName: String,
        detectedPrizeName: String?,
        candidate: CountdownCandidate,
        observedElapsedMs: Long,
        observedWallMs: Long,
        error: String,
    ) {
        MonitorSessionBus.update(
            MonitorSessionState.WaitingManualLink(
                roomName = labelName,
                confirmedSeconds = candidate.seconds,
                observedElapsedMs = observedElapsedMs,
                observedWallMs = observedWallMs,
                confidence = candidate.score,
                roi = candidate.bounds,
                rawText = candidate.rawText,
                statusMessage = error,
                autoFetchError = error,
                prizeName = detectedPrizeName,
            ),
        )
        postResultNotification(
            "已捕获倒计时 ${formatSeconds(candidate.seconds)}",
            error,
        )
        stopAndFinish(cancelled = false)
    }

    private fun handleTimeout() {
        val fallback = lastLowConfCandidate ?: lastCandidates.firstOrNull()
        val currentPreview = keepCurrentPreview()
        if (!quickMode && fallback != null) {
            MonitorSessionBus.update(
                MonitorSessionState.PendingConfirmation(
                    roomId = roomId,
                    roomName = roomName,
                    previewBitmap = currentPreview,
                    candidates = lastCandidates,
                    selectedCandidate = fallback,
                    observedElapsedMs = SystemClock.elapsedRealtime(),
                    observedWallMs = System.currentTimeMillis(),
                    hasConflict = lastCandidates.size >= 2,
                    lowConfidenceWarning = true,
                    statusMessage = "识别超时，未能完成递减校验，请手动核对或输入倒计时",
                ),
            )
            postResultNotification("识别已结束", "「$roomName」需要你手动确认倒计时")
        } else {
            emitError("识别超时，未找到稳定倒计时，请打开超级福袋弹窗后重试", currentPreview, lastCandidates)
            postResultNotification("识别超时", "未找到稳定福袋倒计时，请重试或手动输入")
        }
        stopAndFinish(cancelled = false)
    }

    private fun replaceLatestLinkFrame(newBitmap: Bitmap?) {
        val prev = latestFrameForLinkFetch.getAndSet(newBitmap)
        if (prev != null && prev !== newBitmap && !prev.isRecycled) {
            prev.recycle()
        }
    }

    private fun keepCurrentPreview(): Bitmap? = when (val state = MonitorSessionBus.state.value) {
        is MonitorSessionState.Scanning -> state.previewBitmap
        is MonitorSessionState.PendingConfirmation -> state.previewBitmap
        is MonitorSessionState.Error -> state.previewBitmap
        else -> null
    }

    private fun updateScanningStatus(
        message: String,
        preview: Bitmap?,
        candidates: List<CountdownCandidate>,
    ) {
        MonitorSessionBus.update(
            MonitorSessionState.Scanning(
                roomId = roomId,
                roomName = roomName,
                statusMessage = message,
                previewBitmap = preview ?: keepCurrentPreview(),
                candidates = candidates,
                activeRoi = activeRoi,
                historySeconds = stabilizer.historySeconds(),
                usingRoiMode = activeRoi != null,
                quickMode = quickMode,
            ),
        )
    }

    private fun emitError(message: String, preview: Bitmap?, candidates: List<CountdownCandidate>) {
        MonitorSessionBus.update(
            MonitorSessionState.Error(
                roomId = roomId,
                roomName = roomName,
                message = message,
                previewBitmap = preview,
                candidates = candidates,
            ),
        )
    }

    private fun stopAndFinish(cancelled: Boolean) {
        if (!stopping.compareAndSet(false, true)) return
        fetchingLink.set(false)
        replaceLatestLinkFrame(null)
        if (cancelled) {
            MonitorSessionBus.clearSession()
        }
        releaseCaptureResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseCaptureResources() {
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { projection?.stop() }
        projection = null

        val engine = ocrEngine
        ocrEngine = null
        if (engine != null) {
            val exec = ocrExecutor
            if (exec != null && !exec.isShutdown) {
                exec.execute { runCatching { engine.close() } }
            } else {
                runCatching { engine.close() }
            }
        }
    }

    override fun onDestroy() {
        stopping.set(true)
        fetchingLink.set(false)
        replaceLatestLinkFrame(null)
        releaseCaptureResources()
        ocrExecutor?.shutdown()
        ocrExecutor = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "屏幕识别服务", NotificationManager.IMPORTANCE_LOW).apply {
                description = "监控福袋倒计时期间显示"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "识别结果提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "倒计时识别完成后提醒返回确认"
            },
        )
    }

    private fun buildServiceNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MonitorSessionBus.EXTRA_OPEN_MONITOR, true)
            putExtra(MonitorSessionBus.EXTRA_MONITOR_ROOM_ID, roomId)
        }
        val openPending = PendingIntent.getActivity(
            this,
            901,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            902,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Tyche · 监控中")
            .setContentText(text)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .addAction(0, "停止", stopPending)
            .build()
    }

    private fun postResultNotification(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 33 && !manager.areNotificationsEnabled()) return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            if (!quickMode) {
                putExtra(MonitorSessionBus.EXTRA_OPEN_MONITOR, true)
                putExtra(MonitorSessionBus.EXTRA_MONITOR_ROOM_ID, roomId)
            }
        }
        val pending = PendingIntent.getActivity(
            this,
            903,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        manager.notify(RESULT_NOTIFICATION_ID, notification)
    }

    private fun formatSeconds(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        return "%02d:%02d".format(safe / 60, safe % 60)
    }

    companion object {
        const val ACTION_START = "com.example.giftbag.START_CAPTURE"
        const val ACTION_STOP = "com.example.giftbag.STOP_CAPTURE"
        const val EXTRA_ROOM_ID = "room_id"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_AUTO_OPEN_DOUYIN = "auto_open_douyin"
        const val EXTRA_QUICK_MODE = "quick_mode"
        const val EXTRA_AUTO_FETCH_LINK = "auto_fetch_link"

        private const val CHANNEL_SERVICE = "gift_capture"
        private const val CHANNEL_RESULT = "gift_capture_result"
        private const val NOTIFICATION_ID = 8012
        private const val RESULT_NOTIFICATION_ID = 8013

        private const val TARGET_SHORT_SIDE = 720
        private const val FRAME_INTERVAL_MS = 500L
        private const val SETTLE_DELAY_MS = 1200L
        private const val LOW_CONF_SETTLE_MS = 6000L
        private const val CUSTOM_ROI_FALLBACK_MS = 5000L
        private const val TIMEOUT_MS = 45_000L

        fun startIntent(
            context: Context,
            roomId: Long,
            resultCode: Int,
            data: Intent,
            autoOpenDouyin: Boolean = false,
        ): Intent = Intent(context, ScreenCaptureService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_ROOM_ID, roomId)
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, data)
            putExtra(EXTRA_AUTO_OPEN_DOUYIN, autoOpenDouyin)
            putExtra(EXTRA_QUICK_MODE, false)
        }

        fun startQuickCaptureIntent(
            context: Context,
            resultCode: Int,
            data: Intent,
            autoFetchLink: Boolean,
        ): Intent = Intent(context, ScreenCaptureService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, data)
            putExtra(EXTRA_AUTO_OPEN_DOUYIN, false)
            putExtra(EXTRA_QUICK_MODE, true)
            putExtra(EXTRA_AUTO_FETCH_LINK, autoFetchLink)
        }

        fun stopIntent(context: Context): Intent = Intent(context, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
    }
}

private inline fun <reified T : android.os.Parcelable> Intent.parcelable(key: String): T? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(key, T::class.java)
    else @Suppress("DEPRECATION") getParcelableExtra(key)
