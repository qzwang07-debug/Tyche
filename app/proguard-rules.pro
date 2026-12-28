# Keep Android entry points declared in AndroidManifest.xml (AAPT2 generates manifest rules too)
-keep class com.example.giftbag.MainActivity { *; }
-keep class com.example.giftbag.capture.CaptureTrampolineActivity { *; }
-keep class com.example.giftbag.capture.ClipboardBridgeActivity { *; }
-keep class com.example.giftbag.capture.ScreenCaptureService { *; }
-keep class com.example.giftbag.capture.FloatingTriggerService { *; }
-keep class com.example.giftbag.capture.QuickCaptureTileService { *; }
-keep class com.example.giftbag.automation.GiftAccessibilityService { *; }
-keep class com.example.giftbag.scheduler.GiftAlarmReceiver { *; }
-keep class com.example.giftbag.scheduler.GiftNotificationActionReceiver { *; }
-keep class com.example.giftbag.scheduler.BootReceiver { *; }

# Keep enum valueOf/values used for SharedPreferences & SQLite serialization
-keepclassmembers enum com.example.giftbag.data.* {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep ML Kit Chinese text recognition & Google Play Services native/reflection hooks
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.libraries.vision.**

# Miuix & JetBrains Compose runtime stability
-dontwarn top.yukonga.miuix.**
-dontwarn org.jetbrains.compose.**

# Strip verbose debug/verbose logs in Release builds for lower I/O & CPU overhead
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
