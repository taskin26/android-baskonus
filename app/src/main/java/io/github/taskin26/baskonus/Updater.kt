package io.github.taskin26.baskonus

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Yeni sürümü uygulamanın içinde indirir ve Android'in güncelleme penceresini açar.
 * Android, farklı anahtarla imzalanmış bir dosyayı bu uygulamanın üzerine kurmaz.
 */
class Updater(private val context: Context, private val client: OkHttpClient) {

    suspend fun download(onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "updates").apply { mkdirs() }
        val file = File(folder, "bas-konus.apk")
        val request = Request.Builder().url("${BuildConfig.SERVER_URL}/bas-konus.apk").build()
        client.newCall(request).execute().use { response ->
            val body = response.body
            if (!response.isSuccessful || body == null) throw IOException("HTTP ${response.code}")
            val total = body.contentLength()
            file.outputStream().use { output ->
                val input = body.byteStream()
                val buffer = ByteArray(32 * 1024)
                var done = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    if (total > 0) onProgress((done * 100 / total).toInt())
                }
            }
        }
        file
    }

    fun install(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
