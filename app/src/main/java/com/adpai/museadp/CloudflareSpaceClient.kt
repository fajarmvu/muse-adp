package com.adpai.museadp

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom

@Immutable
data class SpaceConfig(
    val baseUrl: String = CloudflareSpaceClient.DEFAULT_SPACE_URL,
    val roomName: String = "",
    val token: String = "",
    val displayName: String = "Anda"
) {
    val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/')

    val normalizedRoom: String
        get() = roomName.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-')
            .ifEmpty { "main" }

    val isConfigured: Boolean
        get() = normalizedBaseUrl.startsWith("https://") && normalizedBaseUrl.length > 10
}

@Immutable
data class SpaceMessage(
    val id: Long,
    val sender: String,
    val role: String,
    val text: String,
    val mentions: List<String> = emptyList(),
    val createdAt: Long = 0L
)

internal class CloudflareSpaceClient(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secureRandom = SecureRandom()

    fun loadConfig(): SpaceConfig {
        var baseUrl = (prefs.getString(KEY_BASE_URL, "") ?: "").trim()
        var roomName = (prefs.getString(KEY_ROOM_NAME, "") ?: "").trim()
        var token = (prefs.getString(KEY_TOKEN, "") ?: "").trim()
        val displayName = (prefs.getString(KEY_DISPLAY_NAME, "Anda") ?: "Anda").trim().ifEmpty { "Anda" }

        var dirty = false
        if (baseUrl.isEmpty()) {
            baseUrl = DEFAULT_SPACE_URL
            dirty = true
        }
        val usingDefaultServer = baseUrl.equals(DEFAULT_SPACE_URL, ignoreCase = true)
        if (roomName.isEmpty() || (usingDefaultServer && roomName == "main" && token.isEmpty())) {
            roomName = generatePrivateRoomId()
            dirty = true
        }
        if (usingDefaultServer && token.isEmpty()) {
            token = generatePrivateToken()
            dirty = true
        }

        val config = SpaceConfig(
            baseUrl = baseUrl,
            roomName = roomName,
            token = token,
            displayName = displayName
        )
        return if (dirty) saveConfig(config) else config
    }

    fun saveConfig(config: SpaceConfig): SpaceConfig {
        val clean = config.copy(
            baseUrl = config.normalizedBaseUrl.ifEmpty { DEFAULT_SPACE_URL },
            roomName = config.normalizedRoom,
            token = config.token.trim(),
            displayName = config.displayName.trim().ifEmpty { "Anda" }
        )
        prefs.edit()
            .putString(KEY_BASE_URL, clean.baseUrl)
            .putString(KEY_ROOM_NAME, clean.roomName)
            .putString(KEY_TOKEN, clean.token)
            .putString(KEY_DISPLAY_NAME, clean.displayName)
            .apply()
        return clean
    }

    fun createFreshPrivateConfig(currentDisplayName: String): SpaceConfig {
        return saveConfig(
            SpaceConfig(
                baseUrl = DEFAULT_SPACE_URL,
                roomName = generatePrivateRoomId(),
                token = generatePrivateToken(),
                displayName = currentDisplayName.ifBlank { "Anda" }
            )
        )
    }

    private fun generatePrivateRoomId(): String = "ms-${randomAlnum(10)}"

    private fun generatePrivateToken(): String = randomAlnum(20)

    private fun randomAlnum(length: Int): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(alphabet[secureRandom.nextInt(alphabet.length)])
        }
        return sb.toString()
    }

    suspend fun testHealth(config: SpaceConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.isConfigured) { "Masukkan URL Cloudflare Worker (https://...)" }
            val encodedRoom = URLEncoder.encode(config.normalizedRoom, "UTF-8")
            val endpoint = "${config.normalizedBaseUrl}/api/health?room=$encodedRoom"
            val conn = openConnection(endpoint, "GET", config.token)
            try {
                val code = conn.responseCode
                val body = readBody(conn, code)
                if (code !in 200..299) {
                    val err = runCatching { JSONObject(body).optString("error") }.getOrNull()
                    error(err?.takeIf { it.isNotBlank() } ?: "Server merespons HTTP $code")
                }
                val json = JSONObject(body)
                if (!json.optBoolean("ok", false)) {
                    error(json.optString("error", "Health check gagal"))
                }
                "Terhubung ke Space (room #${config.normalizedRoom})"
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun fetchMessages(config: SpaceConfig, afterId: Long = 0L): Result<List<SpaceMessage>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(config.isConfigured) { "URL Space belum diatur" }
                val encodedRoom = URLEncoder.encode(config.normalizedRoom, "UTF-8")
                val endpoint = "${config.normalizedBaseUrl}/api/messages?room=$encodedRoom&after=$afterId&limit=100"
                val conn = openConnection(endpoint, "GET", config.token)
                try {
                    val code = conn.responseCode
                    val body = readBody(conn, code)
                    if (code !in 200..299) {
                        val err = runCatching { JSONObject(body).optString("error") }.getOrNull()
                        error(err?.takeIf { it.isNotBlank() } ?: "Gagal memuat pesan (HTTP $code)")
                    }
                    val json = JSONObject(body)
                    val arr = json.optJSONArray("messages") ?: JSONArray()
                    buildList(arr.length()) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            add(parseMessage(item))
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }

    suspend fun postMessage(
        config: SpaceConfig,
        sender: String,
        text: String,
        mentions: List<String>,
        role: String = "user"
    ): Result<SpaceMessage> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.isConfigured) { "URL Space belum diatur" }
            val endpoint = "${config.normalizedBaseUrl}/api/messages"
            val conn = openConnection(endpoint, "POST", config.token).apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            try {
                val payload = JSONObject().apply {
                    put("room", config.normalizedRoom)
                    put("sender", sender.ifBlank { "Anda" })
                    put("role", if (role == "agent") "agent" else "user")
                    put("text", text)
                    put("mentions", JSONArray(mentions))
                }
                conn.outputStream.use { out ->
                    out.write(payload.toString().toByteArray(Charsets.UTF_8))
                }
                val code = conn.responseCode
                val body = readBody(conn, code)
                if (code !in 200..299) {
                    val err = runCatching { JSONObject(body).optString("error") }.getOrNull()
                    error(err?.takeIf { it.isNotBlank() } ?: "Gagal mengirim pesan (HTTP $code)")
                }
                val msgObj = JSONObject(body).getJSONObject("message")
                parseMessage(msgObj)
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun deleteMessage(config: SpaceConfig, messageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.isConfigured) { "URL Space belum diatur" }
            val encodedRoom = URLEncoder.encode(config.normalizedRoom, "UTF-8")
            val endpoint = "${config.normalizedBaseUrl}/api/messages?room=$encodedRoom&id=$messageId"
            val conn = openConnection(endpoint, "DELETE", config.token)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val body = readBody(conn, code)
                    val err = runCatching { JSONObject(body).optString("error") }.getOrNull()
                    error(err?.takeIf { it.isNotBlank() } ?: "Gagal menghapus pesan (HTTP $code)")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun clearRoom(config: SpaceConfig): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.isConfigured) { "URL Space belum diatur" }
            val encodedRoom = URLEncoder.encode(config.normalizedRoom, "UTF-8")
            val endpoint = "${config.normalizedBaseUrl}/api/messages?room=$encodedRoom"
            val conn = openConnection(endpoint, "DELETE", config.token)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val body = readBody(conn, code)
                    val err = runCatching { JSONObject(body).optString("error") }.getOrNull()
                    error(err?.takeIf { it.isNotBlank() } ?: "Gagal membersihkan room (HTTP $code)")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun openConnection(endpoint: String, method: String, token: String): HttpURLConnection {
        return (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 9000
            readTimeout = 12000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "MuseADP-Android")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
    }

    private fun readBody(conn: HttpURLConnection, statusCode: Int): String {
        val stream = if (statusCode in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    }

    private fun parseMessage(obj: JSONObject): SpaceMessage {
        val mentionsArr = obj.optJSONArray("mentions")
        val mentions = buildList {
            if (mentionsArr != null) {
                for (i in 0 until mentionsArr.length()) {
                    val m = mentionsArr.optString(i, "").trim()
                    if (m.isNotEmpty()) add(m)
                }
            }
        }
        return SpaceMessage(
            id = obj.optLong("id", 0L),
            sender = obj.optString("sender", "Muse"),
            role = obj.optString("role", "agent"),
            text = obj.optString("text", ""),
            mentions = mentions,
            createdAt = obj.optLong("createdAt", 0L)
        )
    }

    companion object {
        // Worker Muse Space milik Bos sendiri (kode server: folder
        // cloudflare-space/ di repo ini). Sengaja ditulis polos/transparan,
        // tanpa obfuscation dan tanpa client key bersama.
        const val DEFAULT_SPACE_URL = "https://muse-space-adp.faj4rt4.workers.dev"
        private const val PREFS_NAME = "muse_cloudflare_space"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_ROOM_NAME = "room_name"
        private const val KEY_TOKEN = "token"
        private const val KEY_DISPLAY_NAME = "display_name"
    }
}
