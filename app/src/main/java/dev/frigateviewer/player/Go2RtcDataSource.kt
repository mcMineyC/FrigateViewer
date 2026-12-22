package dev.frigateviewer.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Reads a live stream from go2rtc's MSE WebSocket. After a one-line codec negotiation, the server
 * sends one continuous fragmented MP4, which ExoPlayer can parse like a file that never ends.
 */
@OptIn(UnstableApi::class)
class Go2RtcDataSource(private val client: OkHttpClient) : BaseDataSource(true) {
    private sealed interface Item {
        class Data(val bytes: ByteString) : Item
        class Failed(val error: IOException) : Item
    }

    private val queue = LinkedBlockingQueue<Item>()
    private var socket: WebSocket? = null
    private var uri: Uri? = null
    private var current: ByteString = ByteString.EMPTY
    private var offset = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        socket = client.newWebSocket(Request.Builder().url(dataSpec.uri.toString()).build(), Listener())
        current = next()
        offset = 0
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (this.offset >= current.size) {
            current = next()
            this.offset = 0
        }
        val count = minOf(length, current.size - this.offset)
        current.copyInto(this.offset, buffer, offset, count)
        this.offset += count
        bytesTransferred(count)
        return count
    }

    private fun next(): ByteString {
        val item = try {
            queue.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
        return when (item) {
            is Item.Data -> item.bytes
            is Item.Failed -> throw item.error
            null -> throw IOException("The camera stream stopped sending data")
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val open = socket ?: return
        socket = null
        open.cancel()
        queue.clear()
        transferEnded()
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type":"mse","value":"$CODECS"}""")
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            queue.add(Item.Data(bytes))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if ("\"type\":\"error\"" in text) queue.add(Item.Failed(IOException(text)))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            queue.add(Item.Failed(IOException("The stream was closed: $code")))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            queue.add(Item.Failed(t as? IOException ?: IOException(t)))
        }
    }

    class Factory(private val client: OkHttpClient) : DataSource.Factory {
        override fun createDataSource() = Go2RtcDataSource(client)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
        const val CODECS = "avc1.640029,avc1.64002A,avc1.640033,hvc1.1.6.L153.B0,mp4a.40.2,mp4a.40.5,flac,opus"
    }
}
