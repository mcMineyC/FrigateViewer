package dev.frigateviewer

import dev.frigateviewer.data.CameraConfig
import dev.frigateviewer.data.FrigateConfig
import dev.frigateviewer.data.FrigateJson
import dev.frigateviewer.data.LoginMethod
import dev.frigateviewer.data.LoginProbe
import dev.frigateviewer.data.PreviewClip
import dev.frigateviewer.data.PreviewSet
import dev.frigateviewer.data.Review
import dev.frigateviewer.data.Segment
import dev.frigateviewer.data.SegmentIndex
import dev.frigateviewer.data.Streams
import dev.frigateviewer.data.currentEvent
import dev.frigateviewer.data.number
import dev.frigateviewer.data.obj
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DataTest {
    private fun config(streams: String, vararg inputs: String, live: String = "{}", onvif: String = ""): FrigateConfig {
        val list = inputs.withIndex().joinToString { (i, path) ->
            """{"path":"$path","roles":["${if (i == 0) "detect" else "record"}"]}"""
        }
        return FrigateJson.decodeFromString(
            """{"go2rtc":{"streams":$streams},"cameras":{"yard":{"ffmpeg":{"inputs":[$list]},
               "live":{"streams":$live},"onvif":{"host":"$onvif"}}}}"""
        )
    }

    private val reolink = "ffmpeg:http://192.0.2.4/flv?port=1935&app=bcs&stream=channel0_main.bcs&user=*&password=*"

    @Test
    fun `resolves a camera behind go2rtc and ignores live streams that do not exist`() {
        val c = config(
            """{"yard_main":["$reolink"],"yard_sub":["$reolink"]}""",
            "rtsp://127.0.0.1:8554/yard_sub", "rtsp://127.0.0.1:8554/yard_main", live = """{"yard":"yard"}""",
        )
        val camera = Streams.camera("yard", c)
        assertEquals("yard_sub", camera.lowStream)
        assertEquals("yard_main", camera.highStream)
        assertEquals("192.0.2.4", Streams.cameraHost("yard", c))
    }

    @Test
    fun `accepts masked credentials and options`() {
        val c = config("""{"a":"rtsp://*:*@192.0.2.9:554/ch1#video=copy"}""", "rtsp://127.0.0.1:8554/a")
        assertEquals("192.0.2.9", Streams.cameraHost("yard", c))
    }

    @Test
    fun `follows streams that refer to other streams`() {
        val c = config(
            """{"a":["ffmpeg:b#audio=opus"],"b":["ffmpeg:rtsp://127.0.0.1:8554/c"],"c":["rtsp://192.0.2.7/x"]}""",
            "rtsp://127.0.0.1:8554/a",
        )
        assertEquals("192.0.2.7", Streams.cameraHost("yard", c))
    }

    @Test
    fun `survives streams that refer to themselves and falls back to onvif`() {
        val c = config("""{"a":["ffmpeg:a"]}""", "rtsp://127.0.0.1:8554/a", onvif = "192.0.2.8")
        assertEquals("192.0.2.8", Streams.cameraHost("yard", c))
        assertNull(Streams.cameraHost("yard", c.copy(cameras = mapOf("yard" to CameraConfig()))))
    }

    @Test
    fun `reads a camera without go2rtc`() {
        val c = config("{}", "rtsp://*:*@192.0.2.5:554/stream")
        assertEquals("192.0.2.5", Streams.cameraHost("yard", c))
        assertNull(Streams.camera("yard", c).lowStream)
    }

    private val index = SegmentIndex(
        "yard", listOf(Segment(100.0, 110.0, 10.0), Segment(110.003, 120.0, 9.997), Segment(500.0, 510.0, 10.0)),
    )

    @Test
    fun `skips gaps when mapping time to the playlist`() {
        assertEquals(0L, index.positionAt(100.0))
        assertEquals(5_000L, index.positionAt(105.0))
        assertEquals(19_997L, index.positionAt(120.0))
        assertNull(index.positionAt(300.0))
        assertNull(index.positionAt(99.0))
        assertEquals(24_997L, index.positionAt(505.0))
        assertEquals(500.0, index.nextStart(300.0)!!, 0.0)
        assertNull(index.nextStart(505.0))
        assertEquals("the end stays seekable", 29_697L, index.positionAt(510.0))
        assertNull(SegmentIndex("yard", emptyList()).positionAt(1.0))
    }

    @Test
    fun `picks preview footage`() {
        val set = PreviewSet(
            listOf(PreviewClip("yard", "x.mp4", 0.0, 3600.0)),
            listOf("preview_front-door-3600.5.webp", "preview_front-door-3610.25.webp"),
        )
        assertEquals("x.mp4", set.clipAt(10.0)?.src)
        assertNull(set.clipAt(3600.0))
        assertEquals("preview_front-door-3600.5.webp", set.frameAt(3605.0))
        assertEquals("preview_front-door-3610.25.webp", set.frameAt(9999.0))
        assertNull(PreviewSet(emptyList(), emptyList()).frameAt(1.0))
    }

    @Test
    fun `parses numbers the way Frigate writes them`() {
        val stats = FrigateJson.parseToJsonElement("""{"gpu":{"gpu":"2.95%","mem":"-%"},"cpu":"21.7"}""") as JsonObject
        assertEquals(2.95f, stats.obj("gpu").number("gpu"))
        assertNull(stats.obj("gpu").number("mem"))
        assertEquals(21.7f, stats.number("cpu"))
    }

    @Test
    fun `detects how a server signs people in`() {
        fun detect(profile: LoginProbe.Answer, login: LoginProbe.Answer) = LoginProbe.classify(profile) { login }
        val page = "<html>Sign in</html>"
        val denied = LoginProbe.Answer(401, page)
        assertEquals(LoginMethod.Password, detect(denied, LoginProbe.Answer(401, """{"detail":"No authorization headers."}""")))
        assertEquals(LoginMethod.Password, detect(denied, LoginProbe.Answer(405, """{"detail":"Method Not Allowed"}""")))
        assertEquals(LoginMethod.Sso, detect(LoginProbe.Answer(302, ""), LoginProbe.Answer(302, "")))
        assertEquals(LoginMethod.Sso, detect(denied, denied))
        assertEquals(LoginMethod.Open, detect(LoginProbe.Answer(200, """{"username":"anonymous"}"""), denied))
        assertNull(detect(LoginProbe.Answer(200, page), LoginProbe.Answer(200, page)))
    }

    @Test
    fun `finds the event at the playhead`() {
        val events = listOf(Review("a", "yard", 1000.0, 1010.0), Review("b", "yard", 1005.0, 1020.0), Review("c", "yard", 1500.0))
        fun at(time: Double, clicked: String? = null) = currentEvent(events, time, clicked)?.id
        assertEquals("a", at(998.0))
        assertEquals("a", at(1003.0))
        assertEquals("b", at(1003.0, clicked = "b"))
        assertEquals("b", at(1007.0))
        assertEquals("b", at(1140.0))
        assertNull(at(1141.0, clicked = "b"))
        assertNull(at(1379.0))
        assertEquals("c", at(1380.0))
        assertEquals("still in progress", "c", at(9999.0))
        assertNull(currentEvent(emptyList(), 1.0))
    }
}
