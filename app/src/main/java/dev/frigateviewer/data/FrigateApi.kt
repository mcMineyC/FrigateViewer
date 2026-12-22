package dev.frigateviewer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

class ApiException(val code: Int, message: String) : IOException(message)

val FrigateJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

class FrigateApi(private val session: Session, val client: OkHttpClient) {

    fun url(path: String, vararg query: Pair<String, Any?>): HttpUrl {
        val base = session.server ?: throw IOException("No server configured")
        return base.newBuilder().addPathSegments(path.trimStart('/')).apply {
            query.forEach { (k, v) -> if (v != null) addQueryParameter(k, v.toString()) }
        }.build()
    }

    /** Frigate reports container paths. Its web server exposes them below /media/frigate. */
    fun mediaUrl(path: String) = url(path.removePrefix("/media/frigate")).toString()

    suspend fun login(user: String, password: String) {
        val body = buildJsonObject { put("user", user); put("password", password) }
        execute(Request.Builder().url(url("api/login")).post(body.asBody()).build(), login = true).close()
    }

    /** Best effort: the local session ends even if the server cannot be reached. */
    suspend fun logout() {
        runCatching { execute(Request.Builder().url(url("api/logout")).build(), login = true).close() }
    }

    suspend fun profile(): Profile = get("api/profile")
    suspend fun config(): FrigateConfig = get("api/config")
    suspend fun stats(): JsonObject = get("api/stats")
    suspend fun go2rtcStream(name: String): Go2RtcStream = get("api/go2rtc/streams/$name")
    suspend fun storage(): JsonObject = get("api/recordings/storage")

    suspend fun reviews(
        after: Double? = null, before: Double? = null, cameras: String = "all",
        severity: String? = null, limit: Int? = null,
    ): List<Review> = get(
        "api/review", "after" to after, "before" to before, "cameras" to cameras,
        "severity" to severity, "limit" to limit,
    )

    suspend fun motion(after: Double, before: Double, cameras: String, scale: Int = 30): List<MotionBucket> =
        get("api/review/activity/motion", "after" to after, "before" to before, "cameras" to cameras, "scale" to scale)

    suspend fun gaps(after: Double, before: Double, cameras: String): List<TimeRange> =
        get("api/recordings/unavailable", "after" to after, "before" to before, "cameras" to cameras, "scale" to 30)

    suspend fun segments(camera: String, after: Double, before: Double): List<Segment> =
        get("api/$camera/recordings", "after" to after, "before" to before)

    suspend fun previews(camera: String, start: Double, end: Double): List<PreviewClip> =
        emptyWhenMissing { get("api/preview/$camera/start/$start/end/$end") }

    suspend fun previewFrames(camera: String, start: Double, end: Double): List<String> =
        emptyWhenMissing { get("api/preview/$camera/start/$start/end/$end/frames") }

    suspend fun exports(): List<Export> = get("api/exports")

    suspend fun startExport(camera: String, start: Long, end: Long, name: String?): ExportStarted {
        val body = buildJsonObject {
            put("source", "recordings")
            if (!name.isNullOrBlank()) put("name", name)
        }
        return decode(execute(request("api/export/$camera/start/$start/end/$end").post(body.asBody()).build()))
    }

    suspend fun renameExport(id: String, name: String) {
        val body = buildJsonObject { put("name", name) }
        execute(request("api/export/$id/rename").patch(body.asBody()).build()).close()
    }

    suspend fun deleteExport(id: String) {
        val body = buildJsonObject { putJsonArray("ids") { add(id) } }
        execute(request("api/exports/delete").post(body.asBody()).build()).close()
    }

    suspend fun markReviewed(ids: List<String>) {
        val body = buildJsonObject {
            putJsonArray("ids") { ids.forEach { add(it) } }
            put("reviewed", true)
        }
        execute(request("api/reviews/viewed").post(body.asBody()).build()).close()
    }

    private fun request(path: String) = Request.Builder().url(url(path))

    private suspend inline fun <reified T> get(path: String, vararg query: Pair<String, Any?>): T =
        decode(execute(Request.Builder().url(url(path, *query)).build()))

    private suspend inline fun <reified T> decode(response: Response): T = withContext(Dispatchers.IO) {
        response.use { FrigateJson.decodeFromString<T>(it.body.string()) }
    }

    private inline fun <T> emptyWhenMissing(block: () -> List<T>): List<T> =
        try {
            block()
        } catch (e: ApiException) {
            if (e.code == 404) emptyList() else throw e
        }

    private suspend fun execute(request: Request, login: Boolean = false): Response {
        val response = client.newCall(request.newBuilder().header("X-CSRF-TOKEN", "1").build()).await()
        if (response.isSuccessful) return response
        val code = response.code
        val message = withContext(Dispatchers.IO) {
            response.use { r ->
                runCatching {
                    val body = FrigateJson.parseToJsonElement(r.body.string()) as JsonObject
                    (body["message"] ?: body["detail"]).toString().trim('"')
                }.getOrNull()
            }
        }
        // Redirects are not followed: a redirect from the API means a proxy wants a new sign-in.
        if (!login && (code == 401 || code in 300..399)) session.expired()
        throw ApiException(code, message ?: "The server answered with status $code")
    }
}

private fun JsonObject.asBody(): RequestBody = toString().toRequestBody("application/json".toMediaType())

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) =
            cont.resume(response) { _, r, _ -> r.close() }
    })
}
