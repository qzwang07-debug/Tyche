package com.example.giftbag.patrol

import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.ocr.DouyinVisualLocator
import com.example.giftbag.ocr.FramePreprocessor
import com.example.giftbag.ocr.OcrTextBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PatrolVisualDetectionTest {

    @Test
    fun detectsSuperGiftTaskCompletedLabelsAndRejectsIncompleteStates() {
        assertTrue(DouyinVisualLocator.matchesTaskCompletedLabel("任务已完成"))
        assertTrue(DouyinVisualLocator.matchesTaskCompletedLabel("任务已完成 等待开奖"))
        assertTrue(DouyinVisualLocator.matchesTaskCompletedLabel("请勿离开直播间"))
        assertTrue(DouyinVisualLocator.matchesTaskCompletedLabel("等待开奖"))
        assertTrue(DouyinVisualLocator.matchesTaskCompletedLabel("已成功参与"))

        assertFalse(DouyinVisualLocator.matchesTaskCompletedLabel("任务未完成"))
        assertFalse(DouyinVisualLocator.matchesTaskCompletedLabel("去完成任务"))
        assertFalse(DouyinVisualLocator.matchesTaskCompletedLabel("一键发表评论"))
        assertFalse(DouyinVisualLocator.matchesTaskCompletedLabel("加入直播粉丝团"))
        assertFalse(DouyinVisualLocator.matchesTaskCompletedLabel(""))
        assertFalse(DouyinVisualLocator.matchesTaskCompletedLabel(null))

        val completedSheetBoxes = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.05f, 0.50f, 0.30f, 0.54f)),
            OcrTextBox("任务已完成", NormalizedRect(0.18f, 0.82f, 0.45f, 0.86f)),
            OcrTextBox("等待开奖", NormalizedRect(0.46f, 0.82f, 0.72f, 0.86f)),
        )
        assertTrue(DouyinVisualLocator.isSuperGiftTaskCompleted(completedSheetBoxes))

        // Uncompleted sheet should NOT trigger
        val incompleteSheetBoxes = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.05f, 0.50f, 0.30f, 0.54f)),
            OcrTextBox("一键发表评论", NormalizedRect(0.20f, 0.84f, 0.80f, 0.90f)),
        )
        assertFalse(DouyinVisualLocator.isSuperGiftTaskCompleted(incompleteSheetBoxes))

        // Text above the bottom sheet (y < 0.46) should NOT trigger
        val strayHeaderBoxes = listOf(
            OcrTextBox("等待开奖", NormalizedRect(0.10f, 0.20f, 0.30f, 0.24f)),
        )
        assertFalse(DouyinVisualLocator.isSuperGiftTaskCompleted(strayHeaderBoxes))
    }

    @Test
    fun detectsFreshOuterGiftBadgeAndRejectsDyingTailAndNoise() {
        // Fresh outer gift bag (04:32) with "福袋" label
        val freshWithWord = listOf(
            OcrTextBox("福袋", NormalizedRect(0.05f, 0.14f, 0.14f, 0.17f)),
            OcrTextBox("04:32", NormalizedRect(0.04f, 0.17f, 0.15f, 0.20f)),
        )
        assertTrue(DouyinVisualLocator.detectOuterGiftBadgeOcr(freshWithWord))

        // Fresh outer countdown with positive gift-bag badge color hint
        val freshWithColor = listOf(
            OcrTextBox("08:15", NormalizedRect(0.04f, 0.17f, 0.15f, 0.20f)),
        )
        assertTrue(DouyinVisualLocator.detectOuterGiftBadgeOcr(freshWithColor) { 0.45f })
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(freshWithColor) { 0.0f })

        // Dying 00:08 tail from previous draw MUST be rejected!
        val dyingTail = listOf(
            OcrTextBox("福袋", NormalizedRect(0.05f, 0.14f, 0.14f, 0.17f)),
            OcrTextBox("00:08", NormalizedRect(0.04f, 0.17f, 0.15f, 0.20f)),
        )
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(dyingTail) { 0.8f })

        // Settling "开奖中" / "未中奖" MUST be rejected!
        val settling = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.05f, 0.14f, 0.18f, 0.17f)),
            OcrTextBox("开奖中", NormalizedRect(0.05f, 0.18f, 0.18f, 0.21f)),
        )
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(settling))

        // Streamer title containing "福袋" in top header (y=0.075 < 0.112) MUST be rejected!
        val streamerTitle = listOf(
            OcrTextBox("天天发超级福袋", NormalizedRect(0.14f, 0.06f, 0.42f, 0.09f)),
        )
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(streamerTitle))
    }

    @Test
    fun excludesPatrolCapsuleRegionToPreventSelfOcrTrigger() {
        val capsuleRect = NormalizedRect(0.06f, 0.04f, 0.94f, 0.12f)
        val boxes = listOf(
            OcrTextBox("48s", NormalizedRect(0.62f, 0.05f, 0.72f, 0.09f)),       // inside capsule -> excluded
            OcrTextBox("05:12", NormalizedRect(0.04f, 0.16f, 0.16f, 0.20f)),     // outer badge -> kept
        )
        val filtered = DouyinVisualLocator.filterOutExcludedRect(boxes, capsuleRect)
        assertEquals(1, filtered.size)
        assertEquals("05:12", filtered[0].text)
    }

    @Test
    fun detectsCompletedWhitePillPinkDigitsAndRejectsPurpleAndSolidPink() {
        val w = 40
        val h = 20

        // 1) Positive: dark purple backdrop + bright white rounded pill containing hot-pink digit strokes
        val completedPixels = IntArray(w * h) { 0xFF3A1E5A.toInt() }
        for (y in 4..15) {
            for (x in 8..31) {
                completedPixels[y * w + x] = 0xFFFDFDFD.toInt() // bright neutral white pill
            }
        }
        // Draw vertical & horizontal hot-pink digit strokes inside white pill
        for (y in 6..13) {
            completedPixels[y * w + 14] = 0xFFFF2B6E.toInt()
            completedPixels[y * w + 15] = 0xFFFF2B6E.toInt()
            completedPixels[y * w + 24] = 0xFFFF2B6E.toInt()
            completedPixels[y * w + 25] = 0xFFFF2B6E.toInt()
        }
        assertTrue(FramePreprocessor.detectWhitePillPinkDigits(completedPixels, w, h))

        // 2) Negative: uncompleted dark-purple background with crisp white digits (zero pink!)
        val uncompletedPixels = IntArray(w * h) { 0xFF3A1E5A.toInt() }
        for (y in 6..13) {
            uncompletedPixels[y * w + 14] = 0xFFFFFFFF.toInt()
            uncompletedPixels[y * w + 24] = 0xFFFFFFFF.toInt()
        }
        assertFalse(FramePreprocessor.detectWhitePillPinkDigits(uncompletedPixels, w, h))

        // 3) Negative: solid hot-pink CTA button with thin white text (pink >> white, NOT pink inside white pill)
        val solidPinkBtn = IntArray(w * h) { 0xFFFF2B6E.toInt() }
        for (x in 15..25) {
            solidPinkBtn[10 * w + x] = 0xFFFFFFFF.toInt()
        }
        assertFalse(FramePreprocessor.detectWhitePillPinkDigits(solidPinkBtn, w, h))
    }

    @Test
    fun rejectsSuperGiftSheetHeaderTextOutsideBottomSheetOrInChat() {
        // Valid super gift sheet header in bottom half (y in 0.46..0.78)
        assertTrue(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("超级福袋", 0.52f))
        assertTrue(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("09:03 后开奖", 0.60f))

        // Top-left outer gift badge (y=0.17) and streamer title (y=0.07) MUST NEVER match sheet open!
        assertFalse(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("超级福袋", 0.17f))
        assertFalse(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("04:30 超级福袋", 0.17f))
        assertFalse(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("天天发超级福袋", 0.07f))

        // Viewer chat comments containing "超级福袋" MUST NOT match sheet open!
        assertFalse(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("路人甲：怎么领超级福袋啊", 0.72f))
        assertFalse(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("超级福袋", 0.85f))
    }

    @Test
    fun rejectsStudioDateClockAndDyingSuperGiftTailAndHandlesCandidateShadowing() {
        // Real captured studio poster "11月23日 20:00" (colorHint=0.146) MUST NOT false-trigger!
        val studioClock = listOf(
            OcrTextBox("11月23日 20:00", NormalizedRect(0.11f, 0.25f, 0.46f, 0.275f)),
        )
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(studioClock) { 0.20f })
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(studioClock) { 0.60f })

        // Dying tail "超级福袋" + "00:08" MUST be rejected (even with "超级福袋" text!)
        val dyingSuperTail = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.04f, 0.14f, 0.18f, 0.17f)),
            OcrTextBox("00:08", NormalizedRect(0.04f, 0.17f, 0.15f, 0.20f)),
        )
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(dyingSuperTail) { 0.80f })

        // Shadowing test: higher-scoring background clock "20:00" (low colorHint=0.14) alongside real
        // outer badge "O9:03" (slightly lower OCR score, high colorHint=0.57) MUST still detect the real badge!
        val bgRect = NormalizedRect(0.32f, 0.25f, 0.46f, 0.275f)
        val badgeRect = NormalizedRect(0.04f, 0.174f, 0.11f, 0.191f)
        val shadowed = listOf(
            OcrTextBox("20:00", bgRect),
            OcrTextBox("O9:03", badgeRect),
        )
        assertTrue(
            DouyinVisualLocator.detectOuterGiftBadgeOcr(shadowed) { rect ->
                if (rect.overlaps(badgeRect)) 0.57f else 0.14f
            },
        )
    }

    @Test
    fun distinguishesIncompleteCtaFromCompletedTaskListWithFansClubLabel() {
        // Real completed Douyin super gift sheet STILL displays "加入直播粉丝团" & "发送评论" alongside "已达成"
        val realCompletedSheet = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.38f, 0.51f, 0.62f, 0.54f)),
            OcrTextBox("任务已完成 等待开奖", NormalizedRect(0.06f, 0.78f, 0.46f, 0.81f)),
            OcrTextBox("加入直播粉丝团", NormalizedRect(0.06f, 0.82f, 0.28f, 0.84f)),
            OcrTextBox("已达成", NormalizedRect(0.84f, 0.82f, 0.94f, 0.84f)),
            OcrTextBox("请勿离开直播间，否则会失去抽奖资格哦", NormalizedRect(0.20f, 0.89f, 0.80f, 0.92f)),
        )
        assertTrue(DouyinVisualLocator.isSuperGiftTaskCompleted(realCompletedSheet))
        assertFalse(DouyinVisualLocator.isSuperGiftTaskIncomplete(realCompletedSheet))

        // Uncompleted sheet with "一键发表评论" CTA MUST be detected as incomplete (prevents premature white-pill switch!)
        val uncompletedSheet = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.38f, 0.51f, 0.62f, 0.54f)),
            OcrTextBox("福袋任务", NormalizedRect(0.06f, 0.78f, 0.25f, 0.81f)),
            OcrTextBox("一键发表评论", NormalizedRect(0.20f, 0.86f, 0.80f, 0.92f)),
        )
        assertFalse(DouyinVisualLocator.isSuperGiftTaskCompleted(uncompletedSheet))
        assertTrue(DouyinVisualLocator.isSuperGiftTaskIncomplete(uncompletedSheet))
    }

    @Test
    fun locatesOneKeyCommentButtonOnlyWhenSheetIncomplete() {
        val buttonBox = OcrTextBox("一键发表评论", NormalizedRect(0.24f, 0.88f, 0.76f, 0.93f))
        val uncompleted = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.38f, 0.51f, 0.62f, 0.54f)),
            buttonBox,
        )
        assertTrue(DouyinVisualLocator.matchesOneKeyCommentButtonLabel("一键发表评论"))
        assertFalse(DouyinVisualLocator.matchesOneKeyCommentButtonLabel("发送评论：买就送盖世游戏"))
        assertEquals(buttonBox.bounds, DouyinVisualLocator.findOneKeyCommentButtonRect(uncompleted))

        // Completed sheet must NEVER expose the button for auto-click
        val completed = uncompleted + OcrTextBox("任务已完成 等待开奖", NormalizedRect(0.06f, 0.78f, 0.46f, 0.81f))
        assertEquals(null, DouyinVisualLocator.findOneKeyCommentButtonRect(completed))

        // Button above sheet area must be ignored
        val wrongZone = listOf(OcrTextBox("一键发表评论", NormalizedRect(0.24f, 0.30f, 0.76f, 0.34f)))
        assertEquals(null, DouyinVisualLocator.findOneKeyCommentButtonRect(wrongZone))
    }

    @Test
    fun computesOuterBadgeIconTapPointAboveCountdownInsideIcon() {
        val boxes = listOf(
            OcrTextBox("08:15", NormalizedRect(0.04f, 0.175f, 0.13f, 0.195f)),
        )
        val point = DouyinVisualLocator.findOuterBadgeIconTapPoint(boxes) { 0.45f }
        checkNotNull(point)
        assertTrue(point.first >= 0.04f && point.first <= 0.13f)
        // Tap lands on icon body / countdown chip inside the badge zone
        assertTrue(point.second in 0.15f..0.19f)

        // Dying tail or non-badge noise must return null (no blind tap)
        val dying = listOf(OcrTextBox("00:08", NormalizedRect(0.04f, 0.175f, 0.13f, 0.195f)))
        assertEquals(null, DouyinVisualLocator.findOuterBadgeIconTapPoint(dying) { 0.45f })
    }

    @Test
    fun picksPinkPurpleBagOnRightOverOrangeCouponTimerOnLeftWhenIconShifts() {
        val leftOrangeTimer = OcrTextBox("15:40", NormalizedRect(0.02f, 0.17f, 0.10f, 0.19f))
        val rightPinkBagTimer = OcrTextBox("16:09", NormalizedRect(0.16f, 0.17f, 0.25f, 0.19f))
        val boxes = listOf(leftOrangeTimer, rightPinkBagTimer)

        val point = DouyinVisualLocator.findOuterBadgeIconTapPoint(
            boxes = boxes,
            badgeColorHintProvider = { 0.45f },
            pinkHintProvider = { rect -> if (rect.centerX > 0.12f) 0.85f else 0.05f },
        )
        checkNotNull(point)
        // Must follow the bag's real X (~0.205), NOT the left fixed slot (0.085)
        assertTrue("expected right bag X ~0.205, got ${point.first}", kotlin.math.abs(point.first - 0.205f) < 0.03f)
    }

    @Test
    fun pinkPurpleHueRejectsOrangeCouponAndWhiteBackground() {
        assertTrue(FramePreprocessor.isPinkPurpleRgb(190, 60, 210))   // purple-magenta bag body
        assertTrue(FramePreprocessor.isPinkPurpleRgb(240, 70, 170))    // pink bow
        assertFalse(FramePreprocessor.isPinkPurpleRgb(245, 130, 30))   // orange coupon badge
        assertFalse(FramePreprocessor.isPinkPurpleRgb(250, 190, 40))   // yellow promo badge
        assertFalse(FramePreprocessor.isPinkPurpleRgb(245, 245, 245))  // white icon border
    }

    @Test
    fun recognizesDaiCanYuOuterBadgeWithoutCountdownAndComputesIconBodyTapPoint() {
        val pendingPill = OcrTextBox("待参与", NormalizedRect(0.03f, 0.177f, 0.11f, 0.19f))
        val boxes = listOf(pendingPill)
        assertTrue(DouyinVisualLocator.matchesPendingParticipationLabel("待参与"))
        assertFalse(DouyinVisualLocator.matchesPendingParticipationLabel("开奖中"))
        assertTrue(DouyinVisualLocator.detectOuterGiftBadgeOcr(boxes) { 0.5f })

        val point = DouyinVisualLocator.findOuterBadgeIconTapPoint(boxes, badgeColorHintProvider = { 0.5f })
        checkNotNull(point)
        assertTrue(point.first in 0.03f..0.11f)
        // Tap above the 待参与 pill lands on the bag graphic body
        assertTrue(point.second < 0.177f && point.second >= 0.12f)

        // Out-of-zone 待参与 (e.g. product card lower on screen) must be ignored
        val productText = listOf(OcrTextBox("待参与", NormalizedRect(0.30f, 0.50f, 0.40f, 0.52f)))
        assertFalse(DouyinVisualLocator.detectOuterGiftBadgeOcr(productText) { 0.5f })
    }

    @Test
    fun drawResultDialogIsNotMistakenForSuperGiftSheet() {
        val dialogBoxes = listOf(
            OcrTextBox("未中奖，好运在路上", NormalizedRect(0.12f, 0.24f, 0.88f, 0.29f)),
            OcrTextBox("祝你一句祝福", NormalizedRect(0.38f, 0.33f, 0.62f, 0.35f)),
            OcrTextBox("我知道了", NormalizedRect(0.27f, 0.57f, 0.73f, 0.61f)),
            OcrTextBox("可前往「通知消息-超级福袋助手」查看全部名单", NormalizedRect(0.20f, 0.62f, 0.80f, 0.645f)),
        )
        assertTrue(DouyinVisualLocator.isDrawResultDialogBoxes(dialogBoxes))
        assertFalse(DouyinVisualLocator.isSuperGiftSheetVisible(dialogBoxes))
        assertFalse(
            GiftAccessibilityService.matchesSuperGiftSheetHeaderText(
                "可前往「通知消息-超级福袋助手」查看全部名单",
                0.63f,
            ),
        )
        assertFalse(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("超级福袋助手", 0.63f))

        val realSheetBoxes = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.39f, 0.51f, 0.61f, 0.54f)),
            OcrTextBox("福袋奖品（免费购）", NormalizedRect(0.06f, 0.59f, 0.42f, 0.62f)),
            OcrTextBox("10:50", NormalizedRect(0.72f, 0.59f, 0.84f, 0.62f)),
            OcrTextBox("后开奖", NormalizedRect(0.85f, 0.59f, 0.96f, 0.62f)),
            OcrTextBox("一键发表评论", NormalizedRect(0.25f, 0.78f, 0.75f, 0.82f)),
        )
        assertFalse(DouyinVisualLocator.isDrawResultDialogBoxes(realSheetBoxes))
        assertTrue(DouyinVisualLocator.isSuperGiftSheetVisible(realSheetBoxes))
        assertTrue(GiftAccessibilityService.matchesSuperGiftSheetHeaderText("超级福袋", 0.52f))
    }

    @Test
    fun oneKeyButtonOverridesWeakDisclaimerForCompletionAndTapTarget() {
        val buttonBox = OcrTextBox("一键发表评论", NormalizedRect(0.20f, 0.86f, 0.80f, 0.92f))
        val uncompletedWithDisclaimer = listOf(
            OcrTextBox("超级福袋", NormalizedRect(0.38f, 0.51f, 0.62f, 0.54f)),
            buttonBox,
            OcrTextBox("请勿离开直播间，否则会失去抽奖资格哦", NormalizedRect(0.20f, 0.94f, 0.80f, 0.97f)),
        )
        assertFalse(DouyinVisualLocator.isSuperGiftTaskCompleted(uncompletedWithDisclaimer))
        assertTrue(DouyinVisualLocator.isSuperGiftTaskIncomplete(uncompletedWithDisclaimer))
        assertTrue(DouyinVisualLocator.findOneKeyCommentButtonRect(uncompletedWithDisclaimer) != null)

        // Strong completion header still wins even if disclaimer present (and no CTA button)
        val completedBoxes = listOf(
            OcrTextBox("任务已完成 等待开奖", NormalizedRect(0.20f, 0.80f, 0.80f, 0.84f)),
            OcrTextBox("请勿离开直播间，否则会失去抽奖资格哦", NormalizedRect(0.20f, 0.89f, 0.80f, 0.92f)),
        )
        assertTrue(DouyinVisualLocator.isSuperGiftTaskCompleted(completedBoxes))
        assertFalse(DouyinVisualLocator.isSuperGiftTaskIncomplete(completedBoxes))
    }

    @Test
    fun locatesDrawResultAckButtonFromExampleModalAndProtectsWinningClaims() {
        // Real screenshot layout: left-cropped headline from TOP_BADGE_STRIP ("未中奖，好运")
        // + center pill ("我知道了") even when tiny low-contrast footer is missed by OCR.
        val partialBoxes = listOf(
            OcrTextBox("未中奖，好运", NormalizedRect(0.13f, 0.245f, 0.61f, 0.288f)),
            OcrTextBox("我知道了", NormalizedRect(0.41f, 0.565f, 0.59f, 0.592f)),
        )
        assertTrue(DouyinVisualLocator.hasDrawResultDialogHeaderHint(partialBoxes))
        assertTrue(DouyinVisualLocator.isDrawResultDialogBoxes(partialBoxes))
        val ackRect = DouyinVisualLocator.findDrawResultDialogAckRect(partialBoxes)
        checkNotNull(ackRect)
        assertEquals(0.50f, ackRect.centerX, 0.02f)
        assertEquals(0.578f, ackRect.centerY, 0.02f)

        // Winner-count strip ("本轮 奥*亚 等1人抽中") + "我知道了" ALSO confirms draw-result modal
        val winnerStripBoxes = listOf(
            OcrTextBox("本轮 奥*亚 等1人抽中", NormalizedRect(0.32f, 0.475f, 0.68f, 0.500f)),
            OcrTextBox("我知道了", NormalizedRect(0.41f, 0.565f, 0.59f, 0.592f)),
        )
        assertTrue(DouyinVisualLocator.isDrawResultDialogBoxes(winnerStripBoxes))
        assertEquals(winnerStripBoxes[1].bounds, DouyinVisualLocator.findDrawResultDialogAckRect(winnerStripBoxes))

        // Footer-only confirmation ("超级福袋助手" / "查看全部名单") still anchors directly onto the white pill
        val footerOnlyBoxes = listOf(
            OcrTextBox("可前往「通知消息-超级福袋助手」查看全部名单", NormalizedRect(0.22f, 0.618f, 0.78f, 0.640f)),
        )
        assertTrue(DouyinVisualLocator.isDrawResultDialogBoxes(footerOnlyBoxes))
        val anchoredAck = DouyinVisualLocator.findDrawResultDialogAckRect(footerOnlyBoxes)
        checkNotNull(anchoredAck)
        assertTrue("Expected anchored X near 0.50, got ${anchoredAck.centerX}", anchoredAck.centerX in 0.42f..0.58f)
        assertTrue("Expected anchored Y inside white pill, got ${anchoredAck.centerY}", anchoredAck.centerY in 0.55f..0.60f)

        // Physical prize winning claim dialog ("立即领取" / "去领取") MUST NOT be auto-dismissed or clicked!
        val winningClaimBoxes = listOf(
            OcrTextBox("恭喜中奖", NormalizedRect(0.25f, 0.25f, 0.75f, 0.30f)),
            OcrTextBox("立即领取", NormalizedRect(0.27f, 0.55f, 0.73f, 0.60f)),
            OcrTextBox("可前往「通知消息-超级福袋助手」查看全部名单", NormalizedRect(0.22f, 0.62f, 0.78f, 0.645f)),
        )
        assertTrue(DouyinVisualLocator.isWinningClaimDialogBoxes(winningClaimBoxes))
        assertFalse(DouyinVisualLocator.isDrawResultDialogBoxes(winningClaimBoxes))
        assertEquals(null, DouyinVisualLocator.findDrawResultDialogAckRect(winningClaimBoxes))

        // Unrelated dialog with ONLY "我知道了" (no lottery draw context) must NOT false-trigger
        val unrelatedDialog = listOf(
            OcrTextBox("网络连接不稳定", NormalizedRect(0.25f, 0.42f, 0.75f, 0.46f)),
            OcrTextBox("我知道了", NormalizedRect(0.41f, 0.56f, 0.59f, 0.59f)),
        )
        assertFalse(DouyinVisualLocator.isDrawResultDialogBoxes(unrelatedDialog))
        assertEquals(null, DouyinVisualLocator.findDrawResultDialogAckRect(unrelatedDialog))
    }
}
