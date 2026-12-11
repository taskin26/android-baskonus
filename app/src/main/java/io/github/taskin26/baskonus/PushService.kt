package io.github.taskin26.baskonus

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Sunucu, kapalı görünen telefonu Google üzerinden uyandırınca buraya gelir. */
class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] != "wake") return
        // Yüksek öncelikli bildirim, arka planda servis başlatmaya izin verir
        if (PttService.running) repository.reconnectNow() else StartReceiver.start(this, force = false)
    }

    override fun onNewToken(token: String) {
        repository.sendPushToken(token)
    }
}
