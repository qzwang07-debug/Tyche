package com.example.giftbag.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.data.SettingsStore

/**
 * Translucent separate-affinity trampoline:
 *  - When `preferAccessibility` is true and GiftAccessibilityService is connected, starts
 *    zero-popup capture via official `AccessibilityService.takeScreenshot` (no dialog!).
 *  - Otherwise launches MediaProjection consent pre-configured for the default display
 *    (`MediaProjectionConfig.createConfigForDefaultDisplay()` on Android 14+).
 */
class CaptureTrampolineActivity : ComponentActivity() {
    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val autoFetch = SettingsStore.load(this).autoFetchLinkEnabled &&
                GiftAccessibilityService.isEnabled(this)
            ContextCompat.startForegroundService(
                this,
                ScreenCaptureService.startQuickCaptureIntent(
                    context = this,
                    resultCode = result.resultCode,
                    data = data,
                    autoFetchLink = autoFetch,
                ),
            )
        }
        finishWithoutAnim()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferA11y = intent?.getBooleanExtra(EXTRA_PREFER_ACCESSIBILITY, false) == true
        val accessibility = GiftAccessibilityService.instance
        if (preferA11y && accessibility != null) {
            val appContext = applicationContext
            AccessibilityQuickCaptureRunner.start(
                context = appContext,
                accessibility = accessibility,
                initialDelayMs = 600L,
                onFallbackToMediaProjection = {
                    runCatching {
                        appContext.startActivity(startIntent(appContext, preferAccessibility = false))
                    }
                },
            )
            finishWithoutAnim()
            return
        }

        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            finishWithoutAnim()
            return
        }
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        captureLauncher.launch(captureIntent)
    }

    private fun finishWithoutAnim() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_PREFER_ACCESSIBILITY = "prefer_accessibility"

        fun startIntent(context: Context, preferAccessibility: Boolean = true): Intent =
            Intent(context, CaptureTrampolineActivity::class.java).apply {
                putExtra(EXTRA_PREFER_ACCESSIBILITY, preferAccessibility)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
    }
}
