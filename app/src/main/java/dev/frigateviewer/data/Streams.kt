package dev.frigateviewer.data

/** Finds which go2rtc streams serve a camera, and which physical device is behind them. */
object Streams {
    private val restream = Regex("""^rtsps?://(?:[^@/]*@)?(\[[^]]+]|[^:/?#]+)(?::(\d+))?/([^?#]+)""")
    private val authority = Regex("""^[a-z][a-z0-9+.-]*://(?:[^/?#]*@)?(\[[^]]+]|[^:/?#]+)""", RegexOption.IGNORE_CASE)
    private val loopback = setOf("127.0.0.1", "localhost", "[::1]", "0.0.0.0", "::1")

    /** The go2rtc stream name when the path is a restream of a known stream, otherwise null. */
    fun restreamName(path: String, config: FrigateConfig): String? {
        val match = restream.find(path) ?: return null
        val (host, port, name) = match.destructured
        val local = host in loopback || port == "8554"
        return name.trimEnd('/').takeIf { local && it in config.go2rtc.streams }
    }

    fun camera(id: String, config: FrigateConfig): Camera {
        val camera = config.cameras.getValue(id)
        fun input(role: String) = camera.ffmpeg.inputs.filter { role in it.roles }
            .firstNotNullOfOrNull { restreamName(it.path, config) }

        // live.streams can name streams that go2rtc does not have, so only existing ones count.
        val configured = camera.live.streams.values.filter { it in config.go2rtc.streams }
        val fallback = configured.firstOrNull() ?: id.takeIf { it in config.go2rtc.streams }
        val high = input("record") ?: fallback ?: input("detect")
        val low = input("detect") ?: configured.lastOrNull() ?: high
        return Camera(id, camera, low, high)
    }

    fun host(url: String): String? =
        authority.find(url.substringAfterScheme())?.groupValues?.get(1)?.takeIf { it.lowercase() !in loopback }

    /** Original address of the camera, following go2rtc streams that refer to each other. */
    fun cameraHost(id: String, config: FrigateConfig): String? {
        val camera = config.cameras[id] ?: return null
        val seen = mutableSetOf<String>()

        fun fromStream(name: String): String? {
            if (!seen.add(name)) return null
            return config.go2rtc.sources(name).firstNotNullOfOrNull { source ->
                val bare = source.substringAfterScheme()
                val reference = restreamName(bare, config) ?: bare.takeIf { it in config.go2rtc.streams }
                if (reference != null) fromStream(reference) else host(source)
            }
        }

        return camera.ffmpeg.inputs.firstNotNullOfOrNull { input ->
            val stream = restreamName(input.path, config)
            if (stream != null) fromStream(stream) else host(input.path)
        } ?: camera.live.streams.values.firstNotNullOfOrNull { fromStream(it) }
            ?: camera.onvif.host.ifBlank { null }
    }

    /** Drops go2rtc module prefixes such as "ffmpeg:" and options such as "#video=copy". */
    private fun String.substringAfterScheme(): String {
        var value = substringBefore('#')
        while (true) {
            val prefix = value.substringBefore(':', "")
            if (prefix.isEmpty() || value.startsWith("$prefix://")) return value
            if (!prefix.all { it.isLetterOrDigit() } || prefix.first().isDigit()) return value
            value = value.substring(prefix.length + 1)
        }
    }
}
