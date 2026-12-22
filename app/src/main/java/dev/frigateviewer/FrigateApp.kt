package dev.frigateviewer

import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dev.frigateviewer.data.FrigateApi
import dev.frigateviewer.data.LiveState
import dev.frigateviewer.data.LoginProbe
import dev.frigateviewer.data.Repository
import dev.frigateviewer.data.SecurePrefs
import dev.frigateviewer.data.Session
import dev.frigateviewer.data.Trust
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class FrigateApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { graph.client })) }
            .build()
}

val Context.graph: Graph get() = (applicationContext as FrigateApp).graph

/** Objects shared by the whole app. */
@OptIn(UnstableApi::class)
class Graph(private val app: Application) {
    val scope = MainScope()
    val prefs = SecurePrefs(app)
    val trust = Trust(prefs)
    val session = Session(prefs)
    val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(session)
        .sslSocketFactory(trust.socketFactory, trust.manager)
        .hostnameVerifier(trust.hostnameVerifier)
        .followRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 32 })
        .build()
    val sockets: OkHttpClient = client.newBuilder().pingInterval(20, TimeUnit.SECONDS).build()
    val api = FrigateApi(session, client)
    val loginProbe = LoginProbe(client)
    val live = LiveState(api, sockets)
    val repository = Repository(api, scope)

    /** Preview clips never change, so they are kept on disk to make scrubbing instant. */
    val previewCache by lazy {
        SimpleCache(File(app.cacheDir, "previews"), LeastRecentlyUsedCacheEvictor(512L shl 20), StandaloneDatabaseProvider(app))
    }

    /** Ends the session and removes footage kept on the phone by the app. */
    suspend fun signOut() {
        api.logout()
        session.signOut()
        repository.clear()
        live.clear()
        withContext(Dispatchers.IO) {
            previewCache.keys.toList().forEach { previewCache.removeResource(it) }
            SingletonImageLoader.get(app).run {
                diskCache?.clear()
                memoryCache?.clear()
            }
        }
    }
}
