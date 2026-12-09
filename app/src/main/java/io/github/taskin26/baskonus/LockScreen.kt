package io.github.taskin26.baskonus

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri

/** Konuşma gelince [IncomingActivity] ekranını öne getirme ve arka planda çalışma izinleri. */
object LockScreen {
    // Xiaomi'nin kendi izinleri; Android'de karşılığı yok
    private const val SCREEN_ON_MS = 8000L
    private const val XIAOMI_OP_SHOW_WHEN_LOCKED = 10020
    private const val XIAOMI_OP_BACKGROUND_START = 10021

    val isXiaomi = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)

    fun canDrawOverlays(context: Context) = Settings.canDrawOverlays(context)

    /** Xiaomi izinleri verilmiş mi? Okunamıyorsa verilmemiş sayılır. */
    fun hasXiaomiPermissions(context: Context): Boolean = !isXiaomi || runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val check = AppOpsManager::class.java.getMethod(
            "checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java
        )
        listOf(XIAOMI_OP_SHOW_WHEN_LOCKED, XIAOMI_OP_BACKGROUND_START).all {
            check.invoke(ops, it, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
        }
    }.getOrDefault(false)

    /** Ekran kapalıyken dinleyip cevap verebilmek için her şey hazır mı? */
    fun isReady(context: Context) = isBatteryUnrestricted(context) &&
        (context.repository.settings.bringToFront == BringToFront.NEVER ||
            canDrawOverlays(context) && hasXiaomiPermissions(context))

    fun requestOverlay(context: Context) {
        val uri = "package:${context.packageName}".toUri()
        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri)) }
    }

    fun requestXiaomiPermissions(context: Context) {
        val editor = Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", context.packageName)
        runCatching { context.startActivity(editor) }.onFailure { openAppDetails(context) }
    }

    fun isBatteryUnrestricted(context: Context) =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    @SuppressLint("BatteryLife") // Telsiz gibi sürekli dinleyen uygulama; kullanıcı kendisi onaylar
    fun requestBattery(context: Context) {
        val uri = "package:${context.packageName}".toUri()
        runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri)) }
            .onFailure { openAppDetails(context) }
    }

    fun openAppDetails(context: Context) {
        val uri = "package:${context.packageName}".toUri()
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) }
    }

    /** Bazı telefonlar ekranı yalnızca pencere açıldığı için yakmaz; ayrıca uyandırılır. */
    @Suppress("DEPRECATION")
    private fun wakeScreen(context: Context) {
        context.getSystemService(PowerManager::class.java)
            .newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "baskonus:incoming"
            )
            .acquire(SCREEN_ON_MS)
    }

    /** Gelen aramayı öne getirir. İzin yoksa bildirim üzerinden açılır. */
    fun openCall(context: Context) {
        if (!canDrawOverlays(context)) return
        if (!context.getSystemService(PowerManager::class.java).isInteractive) wakeScreen(context)
        runCatching { context.startActivity(CallActivity.intent(context)) }
            .onFailure { Log.w("LockScreen", "Arama ekranı açılamadı", it) }
    }

    /** Gelen SOS'u ayar ne olursa olsun öne getirir; izin yoksa bildirimden açılır. */
    fun openSos(context: Context) {
        if (!context.getSystemService(PowerManager::class.java).isInteractive) wakeScreen(context)
        if (!canDrawOverlays(context)) return
        runCatching { context.startActivity(SosActivity.intent(context)) }
            .onFailure { Log.w("LockScreen", "SOS ekranı açılamadı", it) }
    }

    /** Ayara göre konuşma ekranını öne getirir. */
    fun bringToFront(context: Context, key: ConversationKey, onlyWhenLocked: Boolean = false) {
        val settings = context.repository.settings
        if (settings.bringToFront == BringToFront.NEVER || !canDrawOverlays(context)) return
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val inUse = screenOn && !locked
        if (!screenOn && !settings.turnScreenOn) return
        if (inUse && (onlyWhenLocked || settings.bringToFront != BringToFront.ALWAYS || context.repository.mainVisible)) return
        if (!screenOn) wakeScreen(context)
        runCatching { context.startActivity(IncomingActivity.intent(context, key)) }
            .onFailure { Log.w("LockScreen", "Konuşma ekranı açılamadı", it) }
    }
}
