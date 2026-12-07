package io.github.taskin26.baskonus

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri

/** Davet ve şifre yenileme bağlantıları. */
object Invite {
    private val RESET_LINK = Regex("sifre/([A-Za-z0-9-]{4,64})")

    fun resetCodeFrom(text: String?): String? = text?.let { RESET_LINK.find(it)?.groupValues?.get(1) }

    private fun resetMessage(code: String) =
        "Bas Konuş şifreni yenilemek için 30 dakika içinde bu bağlantıyı aç, kimseyle paylaşma:\n" +
            "${BuildConfig.SERVER_URL}/sifre/$code"

    /** Yenileme bağlantısını bu telefonun SMS uygulamasında veya WhatsApp'ta hazır mesaj olarak açar. */
    fun sendReset(context: Context, code: String, phone: String, sms: Boolean) {
        val intent = if (sms) {
            Intent(Intent.ACTION_SENDTO, "smsto:$phone".toUri()).putExtra("sms_body", resetMessage(code))
        } else {
            Intent(Intent.ACTION_VIEW, whatsAppUri(phone, resetMessage(code)))
        }
        context.tryStart(intent)
    }

    private fun whatsAppUri(phone: String, text: String) =
        "https://wa.me/${phone.removePrefix("+")}?text=${Uri.encode(text)}".toUri()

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
            if (context.tryStart(Intent(Intent.ACTION_VIEW, whatsAppUri(phone, message(code))))) return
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
