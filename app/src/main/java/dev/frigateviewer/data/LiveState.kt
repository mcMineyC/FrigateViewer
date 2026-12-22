package dev.frigateviewer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

data class CameraState(
    val enabled: Boolean? = null,
    val detecting: Boolean? = null,
    val recording: Boolean? = null,
    val motion: Boolean = false,
    /** Labels of tracked objects by event id. */
    val objects: Map<String, String> = emptyMap(),
)

/** Camera state pushed by Frigate over its WebSocket. */
class LiveState(private val api: FrigateApi, private val client: OkHttpClient) {
    private val _cameras = MutableStateFlow<Map<String, CameraState>>(emptyMap())
    val cameras: StateFlow<Map<String, CameraState>> = _cameras

    @Volatile
    private var socket: WebSocket? = null

    /** Stays connected until cancelled. */
    suspend fun run() {
        var failures = 0
        while (true) {
            val connectedAt = System.currentTimeMillis()
            connectOnce()
            failures = if (System.currentTimeMillis() - connectedAt > 30_000) 0 else failures + 1
            delay((1000L shl failures.coerceAtMost(5)))
        }
    }

    /** Only administrators are allowed to do this. Frigate ignores it for other roles. */
    fun toggle(camera: String, feature: String, on: Boolean) {
        send("$camera/$feature/set", if (on) "ON" else "OFF")
    }

    fun clear() = _cameras.update { emptyMap() }

    private suspend fun connectOnce() = coroutineScope {
        val closed = CompletableDeferred<Unit>()
        val ws = client.newWebSocket(
            Request.Builder().url(api.url("ws")).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching { handle(text) }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    closed.complete(Unit)
                }
            },
        )
        socket = ws
        // Asking again now and then corrects anything missed, such as an object that disappeared.
        val refresh = launch {
            while (true) {
                send("onConnect", "")
                delay(30_000)
            }
        }
        try {
            closed.await()
        } finally {
            refresh.cancel()
            socket = null
            ws.cancel()
        }
    }

    private fun send(topic: String, payload: String) {
        socket?.send(buildJsonObject { put("topic", topic); put("payload", payload); put("retain", false) }.toString())
    }

    private fun handle(text: String) {
        val message = FrigateJson.parseToJsonElement(text) as? JsonObject ?: return
        val topic = message.string("topic") ?: return
        val payload = message["payload"] ?: return
        when (topic) {
            "camera_activity" -> snapshot(payload.unwrap() as? JsonObject ?: return)
            "events" -> event(payload.unwrap() as? JsonObject ?: return)
            else -> {
                val parts = topic.split('/')
                val on = (payload as? JsonPrimitive)?.contentOrNull == "ON"
                when {
                    parts.size == 2 && parts[1] == "motion" -> change(parts[0]) { copy(motion = on) }
                    parts.size == 3 && parts[2] == "state" -> when (parts[1]) {
                        "detect" -> change(parts[0]) { copy(detecting = on) }
                        "recordings" -> change(parts[0]) { copy(recording = on) }
                        "enabled" -> change(parts[0]) { copy(enabled = on) }
                    }
                }
            }
        }
    }

    private fun snapshot(cameras: JsonObject) = cameras.forEach { (name, value) ->
        val state = value as? JsonObject ?: return@forEach
        val config = state["config"] as? JsonObject
        change(name) {
            copy(
                enabled = config.flag("enabled") ?: enabled,
                detecting = config.flag("detect") ?: detecting,
                recording = config.flag("record") ?: recording,
                motion = state.flag("motion") ?: motion,
                objects = (state["objects"] as? JsonArray)?.filterIsInstance<JsonObject>()
                    ?.associate { (it.string("id") ?: "") to (it.string("label") ?: "object") } ?: objects,
            )
        }
    }

    private fun event(event: JsonObject) {
        val after = event["after"] as? JsonObject ?: return
        val id = after.string("id") ?: return
        val falsePositive = after.flag("false_positive") == true
        change(after.string("camera") ?: return) {
            if (event.string("type") == "end" || falsePositive) copy(objects = objects - id)
            else copy(objects = objects + (id to (after.string("label") ?: "object")))
        }
    }

    private fun change(camera: String, block: CameraState.() -> CameraState) =
        _cameras.update { it + (camera to (it[camera] ?: CameraState()).block()) }

    /** Some payloads are JSON documents encoded as a string. */
    private fun JsonElement.unwrap(): JsonElement =
        if (this is JsonPrimitive && isString) FrigateJson.parseToJsonElement(content) else this
}

fun JsonObject?.string(key: String): String? = (this?.get(key) as? JsonPrimitive)?.contentOrNull
fun JsonObject?.flag(key: String): Boolean? = (this?.get(key) as? JsonPrimitive)?.booleanOrNull
fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject

/** Frigate reports many numbers as strings such as "2.95%", and unknown values as "-%". */
fun JsonObject?.number(key: String): Float? = string(key)?.trim()?.removeSuffix("%")?.toFloatOrNull()
