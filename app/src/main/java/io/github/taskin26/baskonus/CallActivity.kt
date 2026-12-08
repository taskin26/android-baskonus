package io.github.taskin26.baskonus

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import io.github.taskin26.baskonus.ui.CallUi
import kotlinx.coroutines.launch

/** Görüntülü arama ekranı. Kilit ekranının üstünde açılabilir ve yalnızca aramayı gösterir. */
class CallActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_PEER = "peer"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_ACCEPT = "accept"

        fun intent(context: Context, accept: Boolean = false): Intent = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_ACCEPT, accept)

        fun startIntent(context: Context, peerId: Int, name: String): Intent =
            intent(context).putExtra(EXTRA_PEER, peerId).putExtra(EXTRA_NAME, name)
    }

    private val call get() = repository.call
    private var afterPermissions: (() -> Unit)? = null
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Kamera reddedilirse görüşme yalnızca sesle sürer
        val action = afterPermissions
        afterPermissions = null
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action?.invoke()
        } else {
            repository.show("Görüşmek için mikrofon izni gerekiyor")
            call.hangUp()
            finishAndRemoveTask()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { CallUi(call, onAccept = ::accept, onHangUp = call::hangUp) }
        if (savedInstanceState == null) handle(intent)
        lifecycleScope.launch {
            call.state.collect { if (it == CallState.Idle && afterPermissions == null) finishAndRemoveTask() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        val peer = intent.getIntExtra(EXTRA_PEER, 0)
        if (peer != 0) {
            val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
            withPermissions { call.start(peer, name) }
        } else if (intent.getBooleanExtra(EXTRA_ACCEPT, false)) {
            accept()
        }
    }

    private fun accept() {
        val missing = missingPermissions()
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (missing.isNotEmpty() && keyguard.isKeyguardLocked) {
            // İzin penceresi kilidin altında kalır; önce kilit açılmalı
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = withPermissions(call::accept)
            })
        } else {
            withPermissions(call::accept)
        }
    }

    private fun withPermissions(action: () -> Unit) {
        val missing = missingPermissions()
        if (missing.isEmpty()) return action()
        afterPermissions = action
        permissionLauncher.launch(missing.toTypedArray())
    }

    private fun missingPermissions() = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    override fun onStart() {
        super.onStart()
        call.onScreenVisible(true)
    }

    override fun onResume() {
        super.onResume()
        // Ekran arka plana giderse ses sürsün diye servis mikrofon türünü almalı
        if (repository.token.value != null) PttService.start(this)
    }

    override fun onStop() {
        call.onScreenVisible(false)
        super.onStop()
    }
}
