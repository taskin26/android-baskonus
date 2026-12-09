package io.github.taskin26.baskonus

import android.content.Context
import androidx.core.content.edit

/** Konuşma gelince konuşma ekranı ne zaman öne gelsin? */
enum class BringToFront(val label: String) {
    NEVER("Hiçbir zaman"),
    WHEN_LOCKED("Ekran kilitliyken"),
    ALWAYS("Her zaman")
}

/** Bu telefona ait tercihler; çıkış yapınca silinmez. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var bringToFront: BringToFront
        get() = BringToFront.entries.find { it.name == prefs.getString("bringToFront", null) }
            ?: BringToFront.WHEN_LOCKED
        set(value) = prefs.edit { putString("bringToFront", value.name) }

    var radioMode: RadioMode
        get() = RadioMode.entries.find { it.name == prefs.getString("radioMode", null) } ?: RadioMode.OFF
        set(value) = prefs.edit { putString("radioMode", value.name) }

    var turnScreenOn by flag("turnScreenOn", true)
    var pokesOpenScreen by flag("pokesOpenScreen", true)
    var startOnBoot by flag("startOnBoot", true)
    var volumeKeysTalk by flag("volumeKeysTalk", true)
    var busyWhenSilent by flag("busyWhenSilent", false)
    var availableWhenTalking by flag("availableWhenTalking", true)
    var setupTipDismissed by flag("setupTipDismissed", false)
    var phoneBookTipDismissed by flag("phoneBookTipDismissed", false)
    /** Bildirimdeki Kapat'a basıldı; uygulama açılana kadar kendiliğinden bağlanılmaz. */
    var stoppedByUser by flag("stoppedByUser", false)

    /** Meşgul durumunu sessiz mod yüzünden uygulama mı açtı? */
    var busyBySilentMode by flag("busyBySilentMode", false)

    private fun flag(key: String, default: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getBoolean(key, default)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) =
            prefs.edit { putBoolean(key, value) }
    }
}
