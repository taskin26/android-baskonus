package io.github.taskin26.baskonus

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.taskin26.baskonus.ui.LockedTalkUi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Kilit ekranının üstünde yalnızca konuşma ekranını gösterir. Ayrı tutulur ki kilitli telefonda
 * kişi listesi, kaçırılan sesler ve profil açılamasın.
 */
class IncomingActivity : ComponentActivity() {

    companion object {
        private const val CLOSE_AFTER_MS = 60_000L

        fun intent(context: Context, key: ConversationKey): Intent =
            Intent(context, IncomingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                .putExtra("kind", key.kind.name)
                .putExtra("id", key.id)
    }

    private var key by mutableStateOf<ConversationKey?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        readKey(intent)
        setContent { key?.let { LockedTalkUi(repository, it, ::finish) } }
        lifecycleScope.launch {
            // Konuşma bitip bir süre sessiz kalınca kilit ekranına dön
            combine(repository.talk, repository.emojiEvent) { talk, _ -> talk }.collectLatest {
                if (it is TalkState.Idle) {
                    delay(CLOSE_AFTER_MS)
                    finish()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readKey(intent)
    }

    private fun readKey(intent: Intent) {
        val kind = intent.getStringExtra("kind") ?: return finish()
        key = ConversationKey(Kind.valueOf(kind), intent.getIntExtra("id", 0))
    }

    override fun onResume() {
        super.onResume()
        // Servis telefon açılışında mikrofonsuz başladıysa artık mikrofonu da alabilir
        if (repository.token.value != null) PttService.start(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) repository.stopTalking()
    }

    override fun onStop() {
        repository.stopTalking()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val target = key
        if (target == null || !isVolumeKey(keyCode) || !repository.settings.volumeKeysTalk) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) repository.startTalking(target)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!isVolumeKey(keyCode) || !repository.settings.volumeKeysTalk) return super.onKeyUp(keyCode, event)
        repository.stopTalking()
        return true
    }

    private fun isVolumeKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
}
