package io.github.taskin26.baskonus.ui

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.CallState
import io.github.taskin26.baskonus.ScreenSink
import io.github.taskin26.baskonus.VideoCall
import io.github.taskin26.baskonus.repository
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

private val AnswerGreen = Color(0xFF2E9E5B)
/** Parlak görüntünün üstünde yazı okunsun. */
private val TextShadow = Shadow(Color.Black, blurRadius = 8f)
private val ButtonGray = Color(0xCC37423E)

@Composable
fun CallUi(call: VideoCall, onAccept: () -> Unit, onHangUp: () -> Unit) {
    val state by call.state.collectAsStateWithLifecycle()
    val micOn by call.micOn.collectAsStateWithLifecycle()
    val cameraOn by call.cameraOn.collectAsStateWithLifecycle()
    val front by call.frontCamera.collectAsStateWithLifecycle()
    val active = state as? CallState.Active

    Box(Modifier.fillMaxSize().background(Color(0xFF0F1513))) {
        if (active?.connected == true) Video(call, call.remoteSink, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
            if (state !is CallState.Incoming && state != CallState.Idle && cameraOn) {
                Video(
                    call, call.localSink, Modifier.align(Alignment.TopEnd).size(108.dp, 160.dp),
                    mirror = front, overlay = true
                )
            }
            val (name, status) = when (val s = state) {
                is CallState.Incoming -> s.name to "Görüntülü arıyor"
                is CallState.Outgoing -> s.name to if (s.ringing) "Çalıyor..." else "Aranıyor..."
                is CallState.Active -> s.name to if (s.connected) "" else "Bağlanıyor..."
                CallState.Idle -> "" to "Görüşme bitti"
            }
            Column(
                Modifier.align(if (active?.connected == true) Alignment.TopStart else Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val style = if (active?.connected == true) MaterialTheme.typography.titleMedium
                else MaterialTheme.typography.headlineLarge
                val peerId = when (val s = state) {
                    is CallState.Incoming -> s.peerId
                    is CallState.Outgoing -> s.peerId
                    is CallState.Active -> s.peerId.takeUnless { s.connected }
                    CallState.Idle -> null
                }
                if (peerId != null) {
                    val repository = LocalContext.current.repository
                    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
                    val photo = snapshot?.contacts?.find { it.person.id == peerId }?.person?.photo ?: 0
                    Avatar(repository, peerId, photo, name, size = 120.dp)
                    Spacer(Modifier.height(16.dp))
                }
                Text(name, style = style.copy(shadow = TextShadow), color = Color.White, textAlign = TextAlign.Center)
                if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.titleMedium, color = Color.White)
            }
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (state) {
                    is CallState.Incoming -> {
                        CallButton("✕", "Reddet", TalkingRed, onHangUp)
                        CallButton("📹", "Aç", AnswerGreen, onAccept)
                    }
                    CallState.Idle -> Unit
                    else -> {
                        CallButton(if (micOn) "🎤" else "🔇", if (micOn) "Sustur" else "Sesi aç", ButtonGray, call::toggleMic)
                        CallButton(if (cameraOn) "📷" else "🚫", "Kamera", ButtonGray, call::toggleCamera)
                        CallButton("🔄", "Çevir", ButtonGray, call::switchCamera)
                        CallButton("✕", "Bitir", TalkingRed, onHangUp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CallButton(icon: String, label: String, color: Color, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick), // Yazısı da basılır
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(color),
            contentAlignment = Alignment.Center
        ) { Text(icon, fontSize = 26.sp, color = Color.White) }
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge.copy(shadow = TextShadow))
    }
}

@Composable
private fun Video(
    call: VideoCall,
    sink: ScreenSink,
    modifier: Modifier,
    mirror: Boolean = false,
    overlay: Boolean = false
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            SurfaceViewRenderer(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
                setZOrderMediaOverlay(overlay)
                init(call.egl.eglBaseContext, null)
                setScalingType(
                    if (overlay) RendererCommon.ScalingType.SCALE_ASPECT_FILL
                    else RendererCommon.ScalingType.SCALE_ASPECT_FIT
                )
                sink.target = this
            }
        },
        update = { it.setMirror(mirror) },
        onRelease = {
            if (sink.target === it) sink.target = null
            it.release()
        }
    )
}
