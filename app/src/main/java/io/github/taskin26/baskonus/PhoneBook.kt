package io.github.taskin26.baskonus

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.util.Log

/**
 * Telefon rehberindeki adlar. Rehber yalnızca telefonda okunur, sunucuya gönderilmez;
 * kişi listesindeki numaralarla eşleştirilip ekranda rehberdeki ad gösterilir.
 */
object PhoneBook {
    private const val TAG = "PhoneBook"

    fun isAllowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Numara (+905321234567 biçiminde) → rehberdeki ad. İzin yoksa boş. */
    fun load(context: Context): Map<String, String> {
        if (!isAllowed(context)) return emptyMap()
        val names = HashMap<String, String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                ),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val phone = normalize(cursor.getString(0) ?: continue) ?: continue
                    val name = cursor.getString(1)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    names.putIfAbsent(phone, name)
                }
            }
        }.onFailure { Log.w(TAG, "Rehber okunamadı", it) }
        return names
    }

    /** Sunucudaki normalizePhone ile aynı kural. */
    fun normalize(input: String): String? {
        val text = input.trim()
        var digits = text.filter { it in '0'..'9' }
        if (!text.startsWith("+")) {
            digits = when {
                digits.startsWith("00") -> digits.drop(2)
                digits.length == 11 && digits.startsWith("0") -> "90" + digits.drop(1)
                digits.length == 10 && digits.startsWith("5") -> "90$digits"
                else -> digits
            }
        }
        return if (Regex("^[1-9]\\d{7,14}$").matches(digits)) "+$digits" else null
    }
}
