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
enum class Kind { USER, GROUP }

data class ConversationKey(val kind: Kind, val id: Int)
data class Me(val id: Int, val name: String, val phone: String, val busy: Boolean, val email: String?)
data class Person(val id: Int, val name: String, val presence: Presence)
data class Contact(val person: Person, val phone: String, val relation: Relation)
data class Group(val id: Int, val name: String, val members: List<Person>)
data class VoiceMessage(
    val id: Int,
    val from: ConversationKey,
    val title: String,
    val durationMs: Int,
    val createdAt: Long,
    val heard: Boolean
)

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

private fun JSONObject.toPerson() = Person(
    id = getInt("id"),
    name = getString("name"),
    presence = when (optString("presence")) {
        "online" -> Presence.ONLINE
        "busy" -> Presence.BUSY
        else -> Presence.OFFLINE
    }
)

fun parseSnapshot(json: JSONObject) = Snapshot(
    me = json.getJSONObject("me").let {
        Me(
            id = it.getInt("id"),
            name = it.getString("name"),
            phone = it.getString("phone"),
            busy = it.getString("status") == "busy",
            email = if (it.isNull("email")) null else it.getString("email")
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
            }
        )
    },
    groups = json.getJSONArray("groups").map { group ->
        Group(group.getInt("id"), group.getString("name"), group.getJSONArray("members").map { it.toPerson() })
    },
    messages = json.getJSONArray("messages").map {
        val sender = it.getString("senderName")
        val isGroup = !it.isNull("groupId")
        VoiceMessage(
            id = it.getInt("id"),
            from = if (isGroup) ConversationKey(Kind.GROUP, it.getInt("groupId"))
            else ConversationKey(Kind.USER, it.getInt("senderId")),
            title = if (isGroup) "$sender • ${it.getString("groupName")}" else sender,
            durationMs = it.getInt("durationMs"),
            createdAt = it.getLong("createdAt"),
            heard = it.getBoolean("heard")
        )
    },
    resetRequests = json.optJSONArray("resetRequests")?.map {
        ResetRequest(it.getInt("id"), it.getString("name"), it.getString("phone"))
    }.orEmpty()
)
