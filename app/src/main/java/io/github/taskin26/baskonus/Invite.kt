package io.github.taskin26.baskonus

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri

object Invite {
    private val LINK = Regex("davet/([A-Za-z0-9-]{4,64})")

    /** baskonus://davet/KOD veya https://.../davet/KOD içinden kodu çıkarır. */
    fun codeFrom(text: String?): String? = text?.let { LINK.find(it)?.groupValues?.get(1) }

    /** Panodaki metin yalnızca bu uygulamanın sunucusuna ait bir davetse kodu döner. */
    fun codeFromClipboard(text: String?): String? =
        text?.takeIf { "${BuildConfig.SERVER_URL}/davet/" in it }?.let(::codeFrom)

    private fun message(code: String) =
        "Seninle Bas Konuş'ta telsiz gibi konuşmak istiyorum. " +
            "Uygulamayı buradan indir, kod yazman gerekmez:\n${BuildConfig.SERVER_URL}/davet/$code"

    /** WhatsApp'ı hazır mesajla açar. [phone] verilirse doğrudan o kişinin sohbetini açar. */
    fun share(context: Context, code: String, phone: String?) {
        if (phone != null) {
            val uri = "https://wa.me/${phone.removePrefix("+")}?text=${Uri.encode(message(code))}".toUri()
            if (context.tryStart(Intent(Intent.ACTION_VIEW, uri))) return
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message(code))
        if (!context.tryStart(Intent(send).setPackage("com.whatsapp"))) {
            context.tryStart(Intent.createChooser(send, "Davet et"))
        }
    }

    private fun Context.tryStart(intent: Intent) = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
