package io.github.taskin26.baskonus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.min

/** Profil resimleri: sunucudan bir kez indirilir, telefonda saklanır. */
class Photos(
    context: Context,
    private val scope: CoroutineScope,
    /** Base64 JPEG; resim yoksa null. Ağ hatasında hata fırlatır. */
    private val download: suspend (userId: Int) -> String?
) {
    private companion object {
        const val TAG = "Photos"
        const val SIZE = 320
        const val MAX_BYTES = 70 * 1024
    }

    private val dir = File(context.filesDir, "photos").apply { mkdirs() }
    private val _loaded = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val loaded = _loaded.asStateFlow()
    private val requested = HashSet<String>()

    /** Hazırsa resmi verir, değilse yüklemeye başlar; yüklenince [loaded] değişir. */
    fun get(userId: Int, version: Int): Bitmap? {
        if (version <= 0) return null
        val key = "$userId-$version"
        _loaded.value[key]?.let { return it }
        synchronized(requested) { if (!requested.add(key)) return null }
        scope.launch(Dispatchers.IO) {
            try {
                val file = File(dir, "$key.jpg")
                val bytes = if (file.exists()) {
                    file.readBytes()
                } else {
                    val data = download(userId)?.let { Base64.decode(it, Base64.DEFAULT) } ?: return@launch
                    dir.listFiles { f -> f.name.startsWith("$userId-") }?.forEach { it.delete() }
                    file.writeBytes(data)
                    data
                }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@launch
                _loaded.update { it + (key to bitmap) }
            } catch (e: Exception) {
                Log.w(TAG, "Resim alınamadı", e)
                synchronized(requested) { requested.remove(key) } // Sonra yeniden denensin
            }
        }
        return null
    }

    /** Seçilen fotoğrafı kare kırpıp küçültür; sunucuya gidecek Base64 JPEG'i verir. */
    fun encode(context: Context, uri: Uri): String? = runCatching {
        val source = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val scale = SIZE * 2.0 / min(info.size.width, info.size.height)
                if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIZE) sample *= 2
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } ?: return null
        val side = min(source.width, source.height)
        val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
        val small = Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
        var quality = 85
        var bytes: ByteArray
        do {
            bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
            quality -= 15
        } while (bytes.size > MAX_BYTES && quality > 20)
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    }.onFailure { Log.w(TAG, "Fotoğraf okunamadı", it) }.getOrNull()
}
