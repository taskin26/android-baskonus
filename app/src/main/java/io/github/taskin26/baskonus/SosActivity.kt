package io.github.taskin26.baskonus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import io.github.taskin26.baskonus.ui.SosAlertUi
import kotlinx.coroutines.launch

/** Gelen SOS'u kilit ekranının üstünde gösterir; "Gördüm" denince kapanır. */
class SosActivity : ComponentActivity() {
    companion object {
        fun intent(context: Context): Intent = Intent(context, SosActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { SosAlertUi(repository) }
        lifecycleScope.launch {
            repository.sosAlerts.collect { if (it.isEmpty()) finish() }
        }
    }
}
