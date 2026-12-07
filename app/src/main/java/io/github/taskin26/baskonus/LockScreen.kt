package io.github.taskin26.baskonus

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

/** Ekran kilitliyken gelen konuşmada [IncomingActivity] ekranını açma ve gereken izinler. */
object LockScreen {
    // Xiaomi'nin kendi izinleri; Android'de karşılığı yok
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

    fun isReady(context: Context) = canDrawOverlays(context) && hasXiaomiPermissions(context)

    fun requestOverlay(context: Context) {
        val uri = "package:${context.packageName}".toUri()
        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri)) }
    }

    fun requestXiaomiPermissions(context: Context) {
        val editor = Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", context.packageName)
        runCatching { context.startActivity(editor) }.onFailure {
            val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            runCatching { context.startActivity(details) }
        }
    }

    /** Telefon kullanılıyorsa yapılan işi bölmez; yalnızca ekran kapalı veya kilitliyken açar. */
    fun openIfLocked(context: Context, key: ConversationKey) {
        if (!context.repository.openWhenLocked || !canDrawOverlays(context)) return
        val inUse = context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (inUse) return
        runCatching { context.startActivity(IncomingActivity.intent(context, key)) }
            .onFailure { Log.w("LockScreen", "Konuşma ekranı açılamadı", it) }
    }
}
