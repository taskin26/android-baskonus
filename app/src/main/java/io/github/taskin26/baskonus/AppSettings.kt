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

    /** Gece sessiz saatleri; dakika cinsinden, örneğin 23:00 = 1380. */
    var quietEnabled by flag("quietEnabled", false)
    var quietStart: Int
        get() = prefs.getInt("quietStart", 23 * 60)
        set(value) = prefs.edit { putInt("quietStart", value) }
    var quietEnd: Int
        get() = prefs.getInt("quietEnd", 7 * 60)
        set(value) = prefs.edit { putInt("quietEnd", value) }

    var headsetTalk by flag("headsetTalk", false)

    /** Sunucuya en son bildirilen Google bildirim jetonu (oturumla birlikte). */
    var pushTokenSent: String?
        get() = prefs.getString("pushTokenSent", null)
        set(value) = prefs.edit { putString("pushTokenSent", value) }

    /** Kulaklık düğmesi bu sohbete konuşur. */
    var lastTalk: ConversationKey?
        get() = prefs.getString("lastTalk", null)?.split(':')?.takeIf { it.size == 2 }?.let { (kind, id) ->
            Kind.entries.find { it.name == kind }?.let { k -> id.toIntOrNull()?.let { ConversationKey(k, it) } }
        }
        set(value) = prefs.edit { putString("lastTalk", value?.let { "${it.kind.name}:${it.id}" }) }

    /** SOS kimlere gitsin; boşsa bütün kişilerime. */
    var sosIds: List<Int>
        get() = prefs.getString("sosIds", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
        set(value) = prefs.edit { putString("sosIds", value.joinToString(",")) }

    /** Doğum günü bildirimi bugün gösterildi mi ("2026-12-09"). Kutlananlar: "2026-12-09:3,5". */
    var birthdayNotified: String?
        get() = prefs.getString("birthdayNotified", null)
        set(value) = prefs.edit { putString("birthdayNotified", value) }
    var birthdayCelebrated: String?
        get() = prefs.getString("birthdayCelebrated", null)
        set(value) = prefs.edit { putString("birthdayCelebrated", value) }

    /** Meşgul durumunu sessiz mod yüzünden uygulama mı açtı? */
    var busyBySilentMode by flag("busyBySilentMode", false)

    private fun flag(key: String, default: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getBoolean(key, default)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) =
            prefs.edit { putBoolean(key, value) }
    }
}
