package io.github.taskin26.baskonus

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Bazı markalar arka plandaki uygulamaları kendi kurallarıyla kapatır. Bu ayarların Android'de ortak
 * bir karşılığı yok; markanın sayfası açılır, bulunamazsa uygulamanın bilgi sayfası açılır.
 */
class VendorGuide private constructor(
    val title: String,
    val description: String,
    private vararg val pages: Pair<String, String>
) {
    fun open(context: Context) {
        for ((packageName, activity) in pages) {
            val intent = Intent().setComponent(ComponentName(packageName, activity))
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
        LockScreen.openAppDetails(context)
    }

    companion object {
        private val XIAOMI = VendorGuide(
            "Xiaomi: otomatik başlatma",
            "Listede Bas Konuş'u aç.",
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity"
        )
        private val SAMSUNG = VendorGuide(
            "Samsung: uyku modu",
            "Arka plan kullanım sınırları > Asla uyku moduna geçmeyen uygulamalar'a Bas Konuş'u ekle.",
            "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
            "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity"
        )
        private val HUAWEI = VendorGuide(
            "Huawei / Honor: uygulama başlatma",
            "Bas Konuş'u elle yönet yap, üç seçeneği de aç.",
            "com.huawei.systemmanager" to
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            "com.hihonor.systemmanager" to
                "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
        )
        private val OPPO = VendorGuide(
            "Oppo / Realme / OnePlus: otomatik başlatma",
            "Bas Konuş için otomatik başlatmayı ve arka plan etkinliğini aç.",
            "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.view.StartupAppListActivity"
        )
        private val VIVO = VendorGuide(
            "Vivo: otomatik başlatma",
            "Bas Konuş için otomatik başlatmayı, kilit ekranında göstermeyi ve arka planda açılmayı aç.",
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
        )
        private val TRANSSION = VendorGuide(
            "Tecno / Infinix: otomatik başlatma",
            "Bas Konuş için otomatik başlatmayı ve arka planda çalışmayı aç."
        )

        /** Ek ayar gerektirmeyen markalarda null döner. */
        fun forManufacturer(name: String): VendorGuide? = when (name.trim().lowercase(java.util.Locale.ROOT)) {
            "xiaomi", "redmi", "poco" -> XIAOMI
            "samsung" -> SAMSUNG
            "huawei", "honor" -> HUAWEI
            "oppo", "realme", "oneplus" -> OPPO
            "vivo", "iqoo" -> VIVO
            "tecno", "infinix", "itel", "tecno mobile limited", "infinix mobility limited" -> TRANSSION
            else -> null
        }
    }
}
