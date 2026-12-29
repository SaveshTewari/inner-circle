package com.example.firebase

import com.example.networking.RetryPolicy
import com.example.security.MasterKeyProvider
import com.example.security.SecretBlobStore
import com.example.security.WrappedBlobFormat
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val ROOT = "projects/$PROJECT/databases/(default)/documents"
internal val uidPattern = Regex("[A-Za-z0-9_-]{1,128}")

internal fun json(vararg fields: Pair<String, Any>) = JSONObject().apply {
    for ((key, value) in fields) put(key, value)
}

internal class Reply(val status: Int, val body: String)
internal fun interface FirebaseHttp {
    suspend fun request(path: String, token: String?, body: String?): Reply
}

// The build-specific resolver supplies a fixed origin. Never follow redirects or proxies.
internal object RestHttp : FirebaseHttp {
    override suspend fun request(path: String, token: String?, body: String?) = withContext(Dispatchers.IO) {
        val connection = endpoint(path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.apply {
                connectTimeout = 5000
                readTimeout = 15000
                instanceFollowRedirects = false
                useCaches = false
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    requestMethod = "POST"
                    val type = if (path == REFRESH) "application/x-www-form-urlencoded"
                        else "application/json"
                    setRequestProperty("Content-Type", type)
                    doOutput = true
                    val bytes = body.encodeToByteArray()
                    setFixedLengthStreamingMode(bytes.size)
                    outputStream.use { it.write(bytes) }
                }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val data = StringBuilder()
            stream?.bufferedReader()?.use {
                val buffer = CharArray(8192)
                while (true) {
                    val n = it.read(buffer)
                    if (n < 0) break
                    if (data.length + n > 1_200_000) throw IOException("Response limit")
                    data.append(buffer, 0, n)
                }
            }
            Reply(status, data.toString())
        } finally {
            connection.disconnect()
        }
    }
}

internal class QuotaPause(val until: Long?) : Exception()
internal class Denied : Exception()

// One per installation. Refresh token, UID, durable cooldown and route pins share one atomic blob.
// Keep ID tokens in memory only. Missing/corrupt established state must never trigger new signup.
internal class FirebaseSession(
    private val master: MasterKeyProvider,
    private val files: SecretBlobStore,
    private val http: FirebaseHttp = RestHttp,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val alias = "inner_circle_firebase_v1_$PROJECT"
    private val file = "firebase-v1-$PROJECT.bin"
    private var idToken = ""
    private var expires = 0L
    private var pause = 0L

    private fun load(): JSONObject {
        val bytes = requireNotNull(files.read(file))
        val result = master.unwrapWithFormat(alias, bytes)
        try {
            check(result.formatVersion == WrappedBlobFormat.FORMAT_V2_AAD)
            return JSONObject(result.plaintext.decodeToString()).also { check(it.getString("project") == PROJECT) }
        } finally {
            result.plaintext.fill(0)
        }
    }

    private fun save(data: JSONObject) {
        val bytes = data.toString().encodeToByteArray()
        try { files.writeAtomically(file, master.wrap(alias, bytes)) } finally { bytes.fill(0) }
    }

    private suspend fun <T> locked(block: suspend () -> T) =
        withContext(Dispatchers.IO) { mutex.withLock { block() } }

    // Explicit enrolment only. Even a failed first attempt leaves a wrapped, retryable intent.
    suspend fun enrol(): String = locked {
        if (!files.exists(file)) {
            check(!master.hasKey(alias))
            master.createKeyIfAbsent(alias)
            save(json("project" to PROJECT, "routes" to JSONObject(), "pending" to true))
        }
        val data = load()
        if (data.getBoolean("pending")) authenticate(data, true)
        data.getString("uid")
    }

    suspend fun enrolled() = locked {
        if (files.exists(file)) !load().getBoolean("pending")
        else {
            check(!master.hasKey(alias))
            false
        }
    }

    suspend fun uid() = locked { load().getString("uid") }
    suspend fun routes() = locked { load().getJSONObject("routes") }
    suspend fun change(block: (JSONObject) -> Unit) = locked {
        val data = load()
        block(data.getJSONObject("routes"))
        save(data)
    }

    suspend fun completedPass() = locked {
        val data = load()
        if (data.has("until") && clock() >= data.getLong("until")) {
            data.remove("until")
            data.remove("strikes")
            save(data)
        }
    }

    private fun quota(data: JSONObject, until: Long) =
        QuotaPause(until.takeIf { RetryPolicy().shouldRetry(data.optInt("strikes")) })

    private suspend fun call(data: JSONObject, path: String, token: String?, body: String?): Reply {
        val until = maxOf(pause, data.optLong("until"))
        if (clock() < until) throw quota(data, until)
        val response = http.request(path, token, body)
        if (response.status == 429 || (response.status == 400 &&
                ("TOO_MANY_ATTEMPTS" in response.body || "QUOTA_EXCEEDED" in response.body))) {
            // No more requests from any route during a quota pause. Bound automatic probes.
            pause = clock() + 86_400_000L
            data.put("until", pause).put("strikes", minOf(8, data.optInt("strikes") + 1))
            save(data)
            throw quota(data, pause)
        }
        if (response.status >= 500 || response.status == 408 || response.status == 409) {
            throw IOException("Service unavailable")
        }
        return response
    }

    private suspend fun authenticate(data: JSONObject, signup: Boolean) {
        val response = if (signup) {
            call(data, SIGNUP,
                null, json("returnSecureToken" to true).toString())
        } else {
            val refresh = URLEncoder.encode(data.getString("refresh"), "UTF-8")
            call(data, REFRESH, null,
                "grant_type=refresh_token&refresh_token=$refresh")
        }
        if (response.status != 200) throw Denied()
        val result = JSONObject(response.body)
        val uid = result.getString(if (signup) "localId" else "user_id")
        if (!uidPattern.matches(uid) || (!signup && data.getString("uid") != uid)) throw Denied()
        val token = result.getString(if (signup) "idToken" else "id_token")
        val refresh = result.getString(if (signup) "refreshToken" else "refresh_token")
        val lifetime = result.getLong(if (signup) "expiresIn" else "expires_in")
        check(token.isNotBlank() && refresh.isNotBlank() && lifetime in 1..86400)
        save(data.put("uid", uid).put("refresh", refresh).put("pending", false))
        idToken = token
        expires = clock() + (lifetime - 60).coerceAtLeast(0) * 1000
    }

    suspend fun firestore(path: String, body: JSONObject? = null): Reply = locked {
        val data = load()
        check(!data.getBoolean("pending"))
        if (idToken.isEmpty() || expires <= clock()) authenticate(data, false)
        val endpoint = "/v1/$ROOT$path"
        var response = call(data, endpoint, idToken, body?.toString())
        if (response.status == 401) {
            expires = 0
            authenticate(data, false)
            response = call(data, endpoint, idToken, body?.toString())
        }
        if (response.status == 401 || response.status == 403) throw Denied()
        response
    }
}
