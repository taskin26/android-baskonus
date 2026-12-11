package io.github.taskin26.baskonus

import android.app.Application
import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

class App : Application() {
    val repository by lazy { Repository(this) }

    override fun onCreate() {
        super.onCreate()
        Push.init(this)
    }
}

val Context.repository: Repository get() = (applicationContext as App).repository

/** Google'ın bildirim servisi: telefonun sistemi uygulamayı öldürse de sunucu uyandırabilsin. */
object Push {
    val enabled get() = BuildConfig.FIREBASE_APPID.isNotEmpty()

    fun init(context: Context) {
        if (!enabled || FirebaseApp.getApps(context).isNotEmpty()) return
        runCatching {
            FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FIREBASE_APPID)
                    .setApiKey(BuildConfig.FIREBASE_APIKEY)
                    .setProjectId(BuildConfig.FIREBASE_PROJECTID)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDERID)
                    .build()
            )
        }.onFailure { Log.w("Push", "Firebase başlatılamadı", it) }
    }
}
