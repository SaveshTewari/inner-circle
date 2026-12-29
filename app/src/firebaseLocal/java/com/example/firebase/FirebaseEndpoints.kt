package com.example.firebase

import java.net.URL

internal const val PROJECT = "demo-inner-circle"
internal const val SIGNUP = "/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-only"
internal const val REFRESH = "/securetoken.googleapis.com/v1/token?key=demo-only"

// Numeric loopback only. Forward these two ports over a trusted local ADB session.
internal fun endpoint(path: String): URL {
    val port = when {
        path == SIGNUP || path == REFRESH -> 19099
        path == "/v1/$ROOT:commit" || (path.startsWith("/v1/$ROOT/accounts/") &&
            path.substringAfter("/accounts/").matches(Regex("[A-Za-z0-9_/-]+(:runQuery)?"))) -> 18080
        else -> error("Unsupported request")
    }
    return URL("http", "127.0.0.1", port, path)
}
