package com.example.pttpro

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import com.example.pttpro.service.PttForegroundService
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class MainActivity : AppCompatActivity() {

    private var pttService: PttForegroundService? = null
    private var stateJob: Job? = null

    private lateinit var etServerUrl: EditText
    private lateinit var etRoomId: EditText
    private lateinit var etUserId: EditText
    private lateinit var tvStatus: TextView
    private lateinit var sbVolume: SeekBar

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val prefs by lazy { getSharedPreferences("ptt", MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Sonuç yalnızca yeni sorulan izinleri içerir; bu yüzden gerçek duruma bakılır.
        if (isGranted(Manifest.permission.RECORD_AUDIO)) {
            connect()
        } else {
            tvStatus.text = "Mikrofon izni gerekli (Ayarlar > Uygulamalar > PTT Pro > İzinler)"
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val svc = (service as PttForegroundService.LocalBinder).getService()
            pttService = svc
            stateJob?.cancel()
            stateJob = lifecycleScope.launch {
                svc.uiState.collect { tvStatus.text = it.statusMessage }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            pttService = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etServerUrl = findViewById(R.id.etServerUrl)
        etRoomId = findViewById(R.id.etRoomId)
        etUserId = findViewById(R.id.etUserId)
        tvStatus = findViewById(R.id.tvStatus)
        sbVolume = findViewById(R.id.sbVolume)

        if (savedInstanceState == null) {
            etServerUrl.setText(prefs.getString("url", ""))
            etRoomId.setText(prefs.getString("room", "kanal-1"))
            etUserId.setText(prefs.getString("user", Build.MODEL))
        }

        findViewById<Button>(R.id.btnConnect).setOnClickListener { ensurePermissionsAndConnect() }
        findViewById<Button>(R.id.btnDisconnect).setOnClickListener { disconnect() }

        findViewById<Button>(R.id.btnPtt).setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Parmak kayınca ScrollView dokunuşu kapıp konuşmayı kesmesin
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    pttService?.startPushToTalk()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    pttService?.stopPushToTalk()
                }
            }
            true
        }

        // Ses tuşları bas-konuş olarak kullanıldığından ses düzeyi buradan ayarlanır
        sbVolume.max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        sbVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    override fun onStart() {
        super.onStart()
        bindToService()
    }

    /** BIND_AUTO_CREATE yok: yalnızca servis zaten çalışıyorsa veya başlatılınca bağlanır. */
    private fun bindToService() {
        bindService(Intent(this, PttForegroundService::class.java), serviceConnection, 0)
    }

    private fun unbindFromService() {
        pttService?.stopPushToTalk()
        stateJob?.cancel()
        pttService = null
        unbindService(serviceConnection)
    }

    override fun onResume() {
        super.onResume()
        sbVolume.progress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    }

    override fun onStop() {
        unbindFromService()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Odak giderse tuşun bırakıldığını göremeyebiliriz; mikrofon açık kalmasın
        if (!hasFocus) pttService?.stopPushToTalk()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isPttKey(keyCode)) {
            if (event.repeatCount == 0) pttService?.startPushToTalk()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isPttKey(keyCode)) {
            pttService?.stopPushToTalk()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun isPttKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun ensurePermissionsAndConnect() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filterNot(::isGranted)
        if (missing.isEmpty()) connect() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun connect() {
        val url = normalizeUrl(etServerUrl.text.toString())
        val room = etRoomId.text.toString().trim()
        val user = etUserId.text.toString().trim()
        if (url == null) {
            tvStatus.text = "Geçerli bir wss:// sunucu adresi girin"
            return
        }
        if (room.isEmpty() || user.isEmpty()) {
            tvStatus.text = "Kanal ve kullanıcı adı boş olamaz"
            return
        }
        etServerUrl.setText(url)
        prefs.edit {
            putString("url", url)
            putString("room", room)
            putString("user", user)
        }
        ContextCompat.startForegroundService(
            this,
            Intent(this, PttForegroundService::class.java)
                .putExtra(PttForegroundService.EXTRA_URL, url)
                .putExtra(PttForegroundService.EXTRA_ROOM, room)
                .putExtra(PttForegroundService.EXTRA_USER, user)
        )
        // Servis daha önce durdurulduysa eski bağ ölüdür; yenisine bağlan
        unbindFromService()
        bindToService()
    }

    private fun disconnect() {
        if (pttService == null) return
        startService(
            Intent(this, PttForegroundService::class.java)
                .setAction(PttForegroundService.ACTION_STOP)
        )
    }

    /** "sunucu.com", "https://sunucu.com" ve "wss://sunucu.com" kabul edilir; şifresiz ws:// edilmez. */
    private fun normalizeUrl(input: String): String? {
        val text = input.trim()
        val host = when {
            text.startsWith("wss://", ignoreCase = true) -> text.substring(6)
            text.startsWith("https://", ignoreCase = true) -> text.substring(8)
            "://" in text -> return null
            else -> text
        }
        return if ("https://$host".toHttpUrlOrNull() != null) "wss://$host" else null
    }
}
