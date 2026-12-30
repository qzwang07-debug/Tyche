package com.example.giftbag.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object SettingsStore {
    private const val PREFS = "gift_bag_settings"
    private const val KEY_LEAD_SECONDS = "lead_seconds"
    private const val KEY_NOTIFICATION_ENABLED = "notification_enabled"
    private const val KEY_FORCE_JUMP = "force_jump"
    private const val KEY_LOOP_PATROL_ENABLED = "loop_patrol_enabled"
    private const val KEY_ALL_PAUSED = "all_paused"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_POWER_SAVING_MODE = "power_saving_mode_enabled"
    private const val KEY_FLOATING_TRIGGER = "floating_trigger_enabled"
    private const val KEY_AUTO_FETCH_LINK = "auto_fetch_link_enabled"
    private const val KEY_EXPIRED_JUMP_TO_PROFILE = "expired_jump_to_profile_enabled"
    private const val KEY_DAILY_AUTO_EXPIRE_ENABLED = "daily_auto_expire_enabled"
    private const val KEY_DAILY_AUTO_EXPIRE_MINUTES = "daily_auto_expire_minutes"
    private const val KEY_HAS_SEEN_ONBOARDING_GUIDE = "has_seen_onboarding_guide"
    private const val KEY_CUSTOM_ROI_ENABLED = "custom_roi_enabled"
    private const val KEY_CUSTOM_ROI_LEFT = "custom_roi_left"
    private const val KEY_CUSTOM_ROI_TOP = "custom_roi_top"
    private const val KEY_CUSTOM_ROI_RIGHT = "custom_roi_right"
    private const val KEY_CUSTOM_ROI_BOTTOM = "custom_roi_bottom"
    private const val KEY_FLOATING_GESTURES_ENABLED = "floating_gestures_enabled"
    private const val KEY_FLOATING_SWIPE_DOWN = "floating_swipe_down"
    private const val KEY_FLOATING_SWIPE_UP = "floating_swipe_up"
    private const val KEY_FLOATING_SWIPE_INWARD = "floating_swipe_inward"
    private const val KEY_FLOATING_AUTO_HIDE = "floating_auto_hide_option"

    @Volatile
    private var flowInstance: MutableStateFlow<AppSettings>? = null

    fun flow(context: Context): StateFlow<AppSettings> = ensureFlow(context).asStateFlow()

    private fun ensureFlow(context: Context): MutableStateFlow<AppSettings> {
        return flowInstance ?: synchronized(this) {
            flowInstance ?: MutableStateFlow(readFromPrefs(context.applicationContext)).also {
                flowInstance = it
            }
        }
    }

    fun load(context: Context): AppSettings {
        val current = readFromPrefs(context.applicationContext)
        ensureFlow(context).value = current
        return current
    }

    fun update(context: Context, transform: (AppSettings) -> AppSettings): AppSettings {
        val appContext = context.applicationContext
        val updated = transform(readFromPrefs(appContext)).let {
            it.copy(
                defaultLeadSeconds = LeadTimePolicy.normalize(it.defaultLeadSeconds),
                dailyAutoExpireMinutesOfDay = DailyAutoExpireDefaults.normalizeMinutes(it.dailyAutoExpireMinutesOfDay),
                customOcrRoi = it.customOcrRoi?.takeIf { r -> r.isValid() }?.clamped(),
            )
        }
        val editor = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_LEAD_SECONDS, updated.defaultLeadSeconds)
            .putBoolean(KEY_NOTIFICATION_ENABLED, updated.notificationEnabled)
            .putBoolean(KEY_FORCE_JUMP, updated.forceJumpEnabled)
            .putBoolean(KEY_LOOP_PATROL_ENABLED, updated.loopPatrolEnabled)
            .putBoolean(KEY_ALL_PAUSED, updated.allPaused)
            .putString(KEY_THEME_MODE, updated.themeMode.name)
            .putBoolean(KEY_POWER_SAVING_MODE, updated.powerSavingModeEnabled)
            .putBoolean(KEY_FLOATING_TRIGGER, updated.floatingTriggerEnabled)
            .putBoolean(KEY_AUTO_FETCH_LINK, updated.autoFetchLinkEnabled)
            .putBoolean(KEY_EXPIRED_JUMP_TO_PROFILE, updated.expiredJumpToProfileEnabled)
            .putBoolean(KEY_DAILY_AUTO_EXPIRE_ENABLED, updated.dailyAutoExpireEnabled)
            .putInt(KEY_DAILY_AUTO_EXPIRE_MINUTES, updated.dailyAutoExpireMinutesOfDay)
            .putBoolean(KEY_HAS_SEEN_ONBOARDING_GUIDE, updated.hasSeenOnboardingGuide)
            .putBoolean(KEY_FLOATING_GESTURES_ENABLED, updated.floatingOrbConfig.gesturesEnabled)
            .putString(KEY_FLOATING_SWIPE_DOWN, updated.floatingOrbConfig.swipeDownAction.name)
            .putString(KEY_FLOATING_SWIPE_UP, updated.floatingOrbConfig.swipeUpAction.name)
            .putString(KEY_FLOATING_SWIPE_INWARD, updated.floatingOrbConfig.swipeInwardAction.name)
            .putString(KEY_FLOATING_AUTO_HIDE, updated.floatingOrbConfig.autoHideOption.name)

        val roi = updated.customOcrRoi
        if (roi != null) {
            editor.putBoolean(KEY_CUSTOM_ROI_ENABLED, true)
                .putFloat(KEY_CUSTOM_ROI_LEFT, roi.left)
                .putFloat(KEY_CUSTOM_ROI_TOP, roi.top)
                .putFloat(KEY_CUSTOM_ROI_RIGHT, roi.right)
                .putFloat(KEY_CUSTOM_ROI_BOTTOM, roi.bottom)
        } else {
            editor.putBoolean(KEY_CUSTOM_ROI_ENABLED, false)
                .remove(KEY_CUSTOM_ROI_LEFT)
                .remove(KEY_CUSTOM_ROI_TOP)
                .remove(KEY_CUSTOM_ROI_RIGHT)
                .remove(KEY_CUSTOM_ROI_BOTTOM)
        }
        editor.apply()
        ensureFlow(appContext).value = updated
        return updated
    }

    fun defaultLeadSeconds(context: Context): Int = readFromPrefs(context).defaultLeadSeconds
    fun notificationEnabled(context: Context): Boolean = readFromPrefs(context).notificationEnabled
    fun forceJumpEnabled(context: Context): Boolean = readFromPrefs(context).forceJumpEnabled
    fun loopPatrolEnabled(context: Context): Boolean = readFromPrefs(context).loopPatrolEnabled
    fun allPaused(context: Context): Boolean = readFromPrefs(context).allPaused
    fun themeMode(context: Context): AppThemeMode = readFromPrefs(context).themeMode
    fun powerSavingModeEnabled(context: Context): Boolean = readFromPrefs(context).powerSavingModeEnabled
    fun customOcrRoi(context: Context): NormalizedRect? = readFromPrefs(context).customOcrRoi
    fun floatingOrbConfig(context: Context): FloatingOrbConfig = readFromPrefs(context).floatingOrbConfig

    private fun readFromPrefs(context: Context): AppSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val themeName = prefs.getString(KEY_THEME_MODE, AppThemeMode.SYSTEM.name)
        val themeMode = runCatching {
            AppThemeMode.valueOf(themeName ?: AppThemeMode.SYSTEM.name)
        }.getOrDefault(AppThemeMode.SYSTEM)
        val customRoi = if (prefs.getBoolean(KEY_CUSTOM_ROI_ENABLED, false)) {
            NormalizedRect(
                left = prefs.getFloat(KEY_CUSTOM_ROI_LEFT, OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI.left),
                top = prefs.getFloat(KEY_CUSTOM_ROI_TOP, OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI.top),
                right = prefs.getFloat(KEY_CUSTOM_ROI_RIGHT, OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI.right),
                bottom = prefs.getFloat(KEY_CUSTOM_ROI_BOTTOM, OcrRoiDefaults.SUPER_GIFT_DEFAULT_ROI.bottom),
            ).takeIf { it.isValid() }?.clamped()
        } else {
            null
        }
        val floatingOrbConfig = FloatingOrbConfig(
            gesturesEnabled = prefs.getBoolean(KEY_FLOATING_GESTURES_ENABLED, true),
            swipeDownAction = parseShortcutAction(
                prefs.getString(KEY_FLOATING_SWIPE_DOWN, FloatingShortcutAction.CAPTURE.name),
                FloatingShortcutAction.CAPTURE,
            ),
            swipeUpAction = parseShortcutAction(
                prefs.getString(KEY_FLOATING_SWIPE_UP, FloatingShortcutAction.JUMP_FASTEST.name),
                FloatingShortcutAction.JUMP_FASTEST,
            ),
            swipeInwardAction = parseShortcutAction(
                prefs.getString(KEY_FLOATING_SWIPE_INWARD, FloatingShortcutAction.NONE.name),
                FloatingShortcutAction.NONE,
            ),
            autoHideOption = parseAutoHideOption(
                prefs.getString(KEY_FLOATING_AUTO_HIDE, FloatingOrbAutoHideOption.SEC_5.name),
            ),
        )
        return AppSettings(
            defaultLeadSeconds = LeadTimePolicy.normalize(
                prefs.getInt(KEY_LEAD_SECONDS, LeadTimePolicy.DEFAULT_SECONDS),
            ),
            notificationEnabled = prefs.getBoolean(KEY_NOTIFICATION_ENABLED, true),
            forceJumpEnabled = prefs.getBoolean(KEY_FORCE_JUMP, false),
            loopPatrolEnabled = prefs.getBoolean(KEY_LOOP_PATROL_ENABLED, false),
            allPaused = prefs.getBoolean(KEY_ALL_PAUSED, false),
            themeMode = themeMode,
            powerSavingModeEnabled = prefs.getBoolean(KEY_POWER_SAVING_MODE, false),
            floatingTriggerEnabled = prefs.getBoolean(KEY_FLOATING_TRIGGER, false),
            autoFetchLinkEnabled = prefs.getBoolean(KEY_AUTO_FETCH_LINK, false),
            expiredJumpToProfileEnabled = prefs.getBoolean(KEY_EXPIRED_JUMP_TO_PROFILE, false),
            dailyAutoExpireEnabled = prefs.getBoolean(KEY_DAILY_AUTO_EXPIRE_ENABLED, false),
            dailyAutoExpireMinutesOfDay = DailyAutoExpireDefaults.normalizeMinutes(
                prefs.getInt(KEY_DAILY_AUTO_EXPIRE_MINUTES, DailyAutoExpireDefaults.DEFAULT_MINUTES_OF_DAY),
            ),
            hasSeenOnboardingGuide = prefs.getBoolean(KEY_HAS_SEEN_ONBOARDING_GUIDE, false),
            customOcrRoi = customRoi,
            floatingOrbConfig = floatingOrbConfig,
        )
    }

    private fun parseShortcutAction(raw: String?, fallback: FloatingShortcutAction): FloatingShortcutAction =
        runCatching { FloatingShortcutAction.valueOf(raw ?: fallback.name) }.getOrDefault(fallback)

    private fun parseAutoHideOption(raw: String?): FloatingOrbAutoHideOption =
        runCatching {
            FloatingOrbAutoHideOption.valueOf(raw ?: FloatingOrbAutoHideOption.SEC_5.name)
        }.getOrDefault(FloatingOrbAutoHideOption.SEC_5)
}
