package dev.frigateviewer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

enum class LoginMethod {
    Password, Sso,

    /** The server lets everyone in. */
    Open,
}

/** Finds out how a server wants people to sign in, without sending any credentials. */
class LoginProbe(client: OkHttpClient) {
    class Answer(val code: Int, val body: String)

    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()

    /** Null when the answers do not look like Frigate or a login proxy. */
    suspend fun detect(server: HttpUrl): LoginMethod? =
        classify(ask(server, "api/profile")) { ask(server, "api/login") }

    private suspend fun ask(server: HttpUrl, path: String): Answer = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(server.newBuilder().addPathSegments(path).build()).build()
        client.newCall(request).await().use { Answer(it.code, it.peekBody(64 * 1024).string()) }
    }

    companion object {
        inline fun classify(profile: Answer, login: () -> Answer): LoginMethod? {
            if (profile.code == 200 && profile.json()?.containsKey("username") == true) return LoginMethod.Open
            val answer = login()
            return when {
                // Frigate never protects its login route, so an answer from Frigate itself means that nothing
                // stands in front of it. A GET is refused, but as JSON with an explanation.
                answer.json()?.containsKey("detail") == true -> LoginMethod.Password
                // A login proxy intercepts the same request before it reaches Frigate.
                answer.code in 300..399 || answer.code == 401 || answer.code == 403 -> LoginMethod.Sso
                else -> null
            }
        }

        fun Answer.json(): JsonObject? = runCatching { FrigateJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
    }
}
