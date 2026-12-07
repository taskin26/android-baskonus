package io.github.taskin26.baskonus

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.taskin26.baskonus.ui.AppUi
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** Konuşma ekranı açıksa ses tuşları bas-konuş olur; diğer ekranlarda sesi ayarlar. */
    private var openConversation: ConversationKey? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* İzin penceresi kapanınca ekran yeniden RESUMED olur ve goOnline çalışır */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        setContent {
            AppUi(
                repository = repository,
                onConversationChanged = { openConversation = it },
                onTalk = ::startTalking
            )
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                repository.token.collect { if (it != null) goOnline() }
            }
        }
    }

    private var permissionsAsked = false

    private fun goOnline() {
        val missing = missingPermissions()
        if (missing.isEmpty() || permissionsAsked) {
            PttService.start(this)
        } else {
            permissionsAsked = true
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun missingPermissions() = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private fun startTalking(key: ConversationKey) {
        if (Manifest.permission.RECORD_AUDIO in missingPermissions()) {
            repository.show("Konuşmak için mikrofon izni ver: Ayarlar > Uygulamalar > Bas Konuş > İzinler")
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        } else {
            repository.startTalking(key)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Odak giderse tuşun bırakıldığını göremeyebiliriz; mikrofon açık kalmasın
        if (!hasFocus) repository.stopTalking()
    }

    override fun onStop() {
        repository.stopTalking()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val key = openConversation
        if (key == null || !isVolumeKey(keyCode)) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) startTalking(key)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (openConversation == null || !isVolumeKey(keyCode)) return super.onKeyUp(keyCode, event)
        repository.stopTalking()
        return true
    }

    private fun isVolumeKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
}
