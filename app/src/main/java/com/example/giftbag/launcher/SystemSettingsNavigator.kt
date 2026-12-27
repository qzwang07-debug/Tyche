package com.example.giftbag.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import com.example.giftbag.scheduler.GiftAlarmReceiver

object SystemSettingsNavigator {
    fun openNotificationSettings(context: Context) {
        GiftAlarmReceiver.ensureChannel(context)
        val mgr = context.getSystemService(android.app.NotificationManager::class.java)
        val appEnabled = mgr?.areNotificationsEnabled() == true
        val intent = if (appEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                putExtra(Settings.EXTRA_CHANNEL_ID, GiftAlarmReceiver.CHANNEL_ID)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        launchWithFallback(context, intent)
    }

    fun openExactAlarmSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            appDetailsIntent(context)
        }
        launchWithFallback(context, intent)
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val candidates = listOf(
            // Xiaomi / HyperOS / MIUI per-app battery strategy
            Intent().apply {
                component = ComponentName(
                    "com.miui.powerkeeper",
                    "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                )
                putExtra("package_name", context.packageName)
                putExtra("package_label", "Tyche")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Standard Android battery optimization list (all OEMs)
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Huawei / HarmonyOS
            Intent().apply {
                component = ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.power.ui.HwPowerManagerActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Honor
            Intent().apply {
                component = ComponentName(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.power.ui.HwPowerManagerActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // OPPO / ColorOS / OnePlus / Realme
            Intent().apply {
                component = ComponentName(
                    "com.oplus.battery",
                    "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // vivo / OriginOS / iQOO
            Intent().apply {
                component = ComponentName(
                    "com.vivo.abe",
                    "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Samsung
            Intent().apply {
                component = ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.battery.ui.BatteryActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            appDetailsIntent(context),
        )
        launchFirstAvailable(context, candidates)
    }

    fun openAutostart(context: Context) {
        val candidates = listOf(
            // Xiaomi / HyperOS / MIUI
            Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Honor
            Intent().apply {
                component = ComponentName(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Huawei / HarmonyOS / EMUI
            Intent().apply {
                component = ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // OPPO / ColorOS / OnePlus / Realme
            Intent().apply {
                component = ComponentName(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // vivo / OriginOS / iQOO
            Intent().apply {
                component = ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Meizu
            Intent().apply {
                component = ComponentName(
                    "com.meizu.safe",
                    "com.meizu.safe.permission.SmartBGActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Samsung
            Intent().apply {
                component = ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.battery.ui.BatteryActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Generic Android App Details fallback
            appDetailsIntent(context),
        )
        launchFirstAvailable(context, candidates)
    }

    fun openBackgroundPopup(context: Context) {
        val pkg = context.packageName
        // Direct OEM background-popup / associated-launch permission pages
        val directCandidates = listOf(
            // Xiaomi / HyperOS / MIUI "其他权限" direct page
            Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.settings.OtherPermissionsActivity",
                )
                putExtra("extra_pkgname", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // vivo / OriginOS / iQOO per-app background popup & chain-launch permissions
            Intent().apply {
                component = ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity",
                )
                putExtra("packagename", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName(
                    "com.iqoo.secure",
                    "com.iqoo.secure.safeguard.SoftPermissionDetailActivity",
                )
                putExtra("packagename", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // OPPO / ColorOS / OnePlus / Realme
            Intent().apply {
                component = ComponentName(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.PermissionAppAllPermissionActivity",
                )
                putExtra("packageName", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.PermissionAppAllPermissionActivity",
                )
                putExtra("packageName", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.sysfloatwindow.FloatWindowListActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Honor
            Intent().apply {
                component = ComponentName(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Huawei / HarmonyOS
            Intent().apply {
                component = ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // Meizu
            Intent("com.meizu.safe.security.SHOW_APPSEC").apply {
                putExtra("packageName", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        for (intent in directCandidates) {
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return
        }

        // Guided fallbacks (Xiaomi older PermissionsEditor + generic App Details)
        val guidedFallbacks = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity",
                )
                putExtra("extra_pkgname", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                putExtra("extra_pkgname", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            appDetailsIntent(context),
        )
        for (intent in guidedFallbacks) {
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) {
                Toast.makeText(
                    context,
                    "请在权限管理中开启「后台弹出界面」与「关联/链式启动」",
                    Toast.LENGTH_LONG,
                ).show()
                return
            }
        }
    }

    fun openXiaomiAutostart(context: Context) = openAutostart(context)
    fun openXiaomiBackgroundPopup(context: Context) = openBackgroundPopup(context)

    fun openAppDetails(context: Context) {
        launchWithFallback(context, appDetailsIntent(context))
    }

    fun openOverlayPermissionSettings(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launchWithFallback(context, intent)
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launchWithFallback(context, intent)
    }

    private fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun launchWithFallback(context: Context, primary: Intent) {
        val ok = runCatching {
            context.startActivity(primary)
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { context.startActivity(appDetailsIntent(context)) }
        }
    }

    private fun launchFirstAvailable(context: Context, candidates: List<Intent>) {
        for (intent in candidates) {
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return
        }
    }
}
