package dev.frigateviewer.data

import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class SessionState { SignedOut, SignedIn, Expired }

/** Server address and session cookies. The password is never stored. */
class Session(private val prefs: SecurePrefs) : CookieJar {
    @Serializable
    private data class StoredCookie(
        val name: String, val value: String, val expiresAt: Long, val domain: String,
        val path: String, val secure: Boolean, val hostOnly: Boolean,
    )

    @Volatile
    var server: HttpUrl? = prefs.plain.getString("server", null)?.toHttpUrlOrNull()
        private set

    private var cookies: List<StoredCookie> =
        prefs.getSecret("cookies")?.let { runCatching { Json.decodeFromString<List<StoredCookie>>(it) }.getOrNull() }
            .orEmpty()

    private val _state = MutableStateFlow(
        if (server != null && prefs.plain.getBoolean("signed_in", false)) SessionState.SignedIn else SessionState.SignedOut
    )
    val state: StateFlow<SessionState> = _state

    fun setServer(url: HttpUrl) {
        if (url != server) replaceCookies(emptyList())
        server = url
        prefs.plain.edit { putString("server", url.toString()) }
    }

    fun signedIn() = moveTo(SessionState.SignedIn)

    fun expired() {
        if (_state.value == SessionState.SignedIn) moveTo(SessionState.Expired)
    }

    fun signOut() {
        replaceCookies(emptyList())
        moveTo(SessionState.SignedOut)
    }

    private fun moveTo(next: SessionState) {
        _state.value = next
        prefs.plain.edit { putBoolean("signed_in", next == SessionState.SignedIn) }
    }

    /** Adopts cookies from the SSO web view. Android does not expose their attributes, so they are host-only. */
    fun adoptCookies(url: HttpUrl, header: String) {
        val adopted = header.split(';').mapNotNull { part ->
            val name = part.substringBefore('=').trim()
            if (name.isEmpty() || '=' !in part) null
            else StoredCookie(name, part.substringAfter('=').trim(), Long.MAX_VALUE, url.host, "/", url.isHttps, true)
        }
        synchronized(this) { replaceCookies(adopted) }
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (url.host != server?.host) return
        val now = System.currentTimeMillis()
        val fresh = cookies.map { StoredCookie(it.name, it.value, it.expiresAt, it.domain, it.path, it.secure, it.hostOnly) }
        val names = fresh.map { it.name }.toSet()
        val merged = (this.cookies.filter { it.name !in names } + fresh).filter { it.expiresAt > now }
        if (merged != this.cookies) replaceCookies(merged)
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (url.host != server?.host) return emptyList()
        return cookies.map { c ->
            Cookie.Builder().name(c.name).value(c.value).path(c.path)
                .apply { if (c.hostOnly) hostOnlyDomain(c.domain) else domain(c.domain) }
                .apply { if (c.secure) secure() }
                .apply { if (c.expiresAt < MAX_DATE) expiresAt(c.expiresAt) }
                .build()
        }.filter { it.matches(url) }
    }

    private fun replaceCookies(next: List<StoredCookie>) {
        cookies = next
        prefs.putSecret("cookies", if (next.isEmpty()) null else Json.encodeToString(next))
    }

    private companion object {
        const val MAX_DATE = 253402300799999L
    }
}
