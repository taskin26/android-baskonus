package io.github.taskin26.baskonus

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

enum class Presence { ONLINE, BUSY, OFFLINE }
enum class Relation { ACCEPTED, INCOMING, OUTGOING }
enum class Kind(val wire: String) { USER("user"), GROUP("group") }

data class ConversationKey(val kind: Kind, val id: Int)
data class Me(
    val id: Int,
    val name: String,
    val phone: String,
    val busy: Boolean,
    val email: String?,
    val emoji: String?,
    /** Profil resminin sürümü; 0 ise resim yok. */
    val photo: Int = 0,
    /** "04-23" */
    val birthday: String? = null
)
/** [lastSeen]: çevrimdışıysa en son ne zaman bağlıydı. [device]: yalnızca yöneticiye gelir. */
data class Person(
    val id: Int,
    val name: String,
    val presence: Presence,
    val lastSeen: Long? = null,
    val device: String? = null,
    /** Profil resminin sürümü; 0 ise resim yok. */
    val photo: Int = 0,
    /** "04-23" */
    val birthday: String? = null
)
/**
 * [person].name ekranda gösterilen addır: benim verdiğim ad, yoksa rehberdeki ad, yoksa kişinin kendi adı.
 * [realName] kişinin kayıt olurken yazdığı ad, [nickname] benim elle verdiğim ad.
 */
data class Contact(
    val person: Person,
    val phone: String,
    val relation: Relation,
    val realName: String = person.name,
    val nickname: String? = null,
    val emoji: String? = null
) {
    /** Kişinin kendi adından farklı bir ad gösteriliyor mu? */
    val renamed get() = person.name != (emoji?.let { "$it $realName" } ?: realName)
}
data class Group(val id: Int, val name: String, val members: List<Person>, val topTalker: TopTalker?)

/** Haftanın gevezesi. */
data class TopTalker(val userId: Int, val ms: Int)
data class VoiceMessage(
    val id: Int,
    val from: ConversationKey,
    val senderId: Int,
    val senderName: String,
    val groupName: String?,
    val durationMs: Int,
    val createdAt: Long,
    val heard: Boolean,
    /** Doluysa ses yerine emoji gönderilmiştir. */
    val emoji: String?,
    /** Konum iletisi. */
    val lat: Double? = null,
    val lon: Double? = null
) {
    val title get() = if (groupName != null) "$senderName • $groupName" else senderName
}

data class ResetRequest(val id: Int, val name: String, val phone: String)

data class Snapshot(
    val me: Me,
    val contacts: List<Contact>,
    val groups: List<Group>,
    val messages: List<VoiceMessage>,
    /** Yalnızca yöneticide dolu: şifresini unutanlar. */
    val resetRequests: List<ResetRequest>
)

class ApiException(val code: Int, message: String) : IOException(message)

class Api(private val client: OkHttpClient, private val baseUrl: String) {

    suspend fun call(method: String, token: String?, vararg params: Pair<String, Any?>): JSONObject =
        try {
            JSONObject(String(callRaw(method, token, *params)))
        } catch (_: JSONException) {
            throw ApiException(502, "Sunucudan beklenmeyen cevap geldi, tekrar dene")
        }

    /** Yayındaki son sürüm bu uygulamadan yeniyse adını, değilse null döner. */
    suspend fun newerVersion(): String? = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url("$baseUrl/surum").build()).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull()
            json?.optString("versionName")?.takeIf { json.optInt("versionCode") > BuildConfig.VERSION_CODE }
        }
    }

    suspend fun callRaw(method: String, token: String?, vararg params: Pair<String, Any?>): ByteArray =
        withContext(Dispatchers.IO) {
            val json = JSONObject()
            for ((key, value) in params) json.put(key, if (value is List<*>) JSONArray(value) else value)
            val request = Request.Builder()
                .url("$baseUrl/api/$method")
                .post(json.toString().toRequestBody("application/json".toMediaType()))
                .apply { if (token != null) header("Authorization", "Bearer $token") }
                .build()
            client.newCall(request).execute().use { response ->
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (!response.isSuccessful) {
                    val message = runCatching { JSONObject(String(bytes)).getString("error") }
                        .getOrDefault("Sunucuya ulaşılamıyor, biraz sonra tekrar dene")
                    throw ApiException(response.code, message)
                }
                bytes
            }
        }
}

private fun <T> JSONArray.map(transform: (JSONObject) -> T): List<T> =
    (0 until length()).map { transform(getJSONObject(it)) }

private fun JSONObject.textOrNull(key: String) = if (isNull(key)) null else getString(key)

private fun JSONObject.toPerson() = Person(
    id = getInt("id"),
    name = getString("name"),
    presence = when (optString("presence")) {
        "online" -> Presence.ONLINE
        "busy" -> Presence.BUSY
        else -> Presence.OFFLINE
    },
    lastSeen = optLong("lastSeen").takeIf { it > 0 },
    device = textOrNull("device"),
    photo = optInt("photo"),
    birthday = textOrNull("birthday")
)

/**
 * Ekranda kişilerin benim verdiğim ya da rehberimdeki adla görünmesi için adları değiştirir.
 * [book]: numara → rehberdeki ad.
 */
fun Snapshot.withLocalNames(book: Map<String, String>): Snapshot {
    val contacts = contacts.map { c ->
        val label = c.nickname ?: book[c.phone] ?: return@map c
        c.copy(person = c.person.copy(name = c.emoji?.let { "$it $label" } ?: label))
    }
    val names = contacts.associate { it.person.id to it.person.name }
    return copy(
        contacts = contacts,
        groups = groups.map { g -> g.copy(members = g.members.map { it.copy(name = names[it.id] ?: it.name) }) },
        messages = messages.map { it.copy(senderName = names[it.senderId] ?: it.senderName) }
    )
}

fun parseSnapshot(json: JSONObject) = Snapshot(
    me = json.getJSONObject("me").let {
        Me(
            id = it.getInt("id"),
            name = it.getString("name"),
            phone = it.getString("phone"),
            busy = it.getString("status") == "busy",
            email = it.textOrNull("email"),
            emoji = it.textOrNull("emoji"),
            photo = it.optInt("photo"),
            birthday = it.textOrNull("birthday")
        )
    },
    contacts = json.getJSONArray("contacts").map {
        Contact(
            person = it.toPerson(),
            phone = it.getString("phone"),
            relation = when (it.getString("relation")) {
                "accepted" -> Relation.ACCEPTED
                "incoming" -> Relation.INCOMING
                else -> Relation.OUTGOING
            },
            realName = it.optString("realName").ifEmpty { it.getString("name") },
            nickname = it.textOrNull("nickname"),
            emoji = it.textOrNull("emoji")
        )
    },
    groups = json.getJSONArray("groups").map { group ->
        Group(
            id = group.getInt("id"),
            name = group.getString("name"),
            members = group.getJSONArray("members").map { it.toPerson() },
            topTalker = group.optJSONObject("topTalker")?.let { TopTalker(it.getInt("id"), it.getInt("ms")) }
        )
    },
    messages = json.getJSONArray("messages").map {
        val isGroup = !it.isNull("groupId")
        VoiceMessage(
            id = it.getInt("id"),
            from = if (isGroup) ConversationKey(Kind.GROUP, it.getInt("groupId"))
            else ConversationKey(Kind.USER, it.getInt("senderId")),
            senderId = it.getInt("senderId"),
            senderName = it.getString("senderName"),
            groupName = if (isGroup) it.getString("groupName") else null,
            durationMs = it.getInt("durationMs"),
            createdAt = it.getLong("createdAt"),
            heard = it.getBoolean("heard"),
            emoji = it.textOrNull("emoji"),
            lat = it.doubleOrNull("lat"),
            lon = it.doubleOrNull("lon")
        )
    },
    resetRequests = json.optJSONArray("resetRequests")?.map {
        ResetRequest(it.getInt("id"), it.getString("name"), it.getString("phone"))
    }.orEmpty()
)

/** Bugün doğum günü olan kişiler ve grup arkadaşları (ben hariç). */
fun Snapshot.birthdaysToday(): List<Person> {
    val today = java.text.SimpleDateFormat("MM-dd", java.util.Locale.ROOT).format(java.util.Date())
    return (contacts.filter { it.relation == Relation.ACCEPTED }.map { it.person } + groups.flatMap { it.members })
        .filter { it.id != me.id && it.birthday == today }
        .distinctBy { it.id }
}

private fun JSONObject.doubleOrNull(key: String) = if (has(key) && !isNull(key)) getDouble(key) else null

/** Son 24 saatin konuşmaları; eskiden yeniye. */
fun parseHistory(json: JSONObject, key: ConversationKey): List<VoiceMessage> =
    json.getJSONArray("items").map {
        VoiceMessage(
            id = it.getInt("id"),
            from = key,
            senderId = it.getInt("senderId"),
            senderName = it.getString("senderName"),
            groupName = null,
            durationMs = it.getInt("durationMs"),
            createdAt = it.getLong("createdAt"),
            heard = true,
            emoji = null,
            lat = it.doubleOrNull("lat"),
            lon = it.doubleOrNull("lon")
        )
    }
