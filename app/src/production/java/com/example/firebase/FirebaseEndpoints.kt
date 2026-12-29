package com.example.firebase

import com.example.BuildConfig
import java.net.URL

internal const val PROJECT = BuildConfig.FIREBASE_PROJECT
private const val KEY = BuildConfig.FIREBASE_CLIENT_KEY
internal const val SIGNUP = "/v1/accounts:signUp?key=$KEY"
internal const val REFRESH = "/v1/token?key=$KEY"

private val mailboxPath = Regex(
    Regex.escape("/v1/$ROOT/accounts/") +
        "[A-Za-z0-9_-]{1,128}/peers/[A-Za-z0-9_-]{1,128}/pairs/[0-9a-f]{64}(/inboxes/[12]:runQuery)?"
)

internal fun productionUrl(path: String): URL {
    val host = when {
        path == SIGNUP -> "identitytoolkit.googleapis.com"
        path == REFRESH -> "securetoken.googleapis.com"
        path == "/v1/$ROOT:commit" || mailboxPath.matches(path) -> "firestore.googleapis.com"
        else -> error("Unsupported request")
    }
    return URL("https", host, path)
}

internal fun endpoint(path: String): URL {
    // Only the separately authorised build can reach URL.openConnection.
    check(BuildConfig.FIREBASE_ACTIVATED) { "Production transport locked" }
    check(PROJECT.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")) && !PROJECT.startsWith("demo-") &&
        KEY.matches(Regex("AIza[A-Za-z0-9_-]{35}")))
    return productionUrl(path)
}
