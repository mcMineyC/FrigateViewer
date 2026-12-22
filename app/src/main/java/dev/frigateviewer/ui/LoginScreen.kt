package dev.frigateviewer.ui

import android.annotation.SuppressLint
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.frigateviewer.Graph
import dev.frigateviewer.data.ApiException
import dev.frigateviewer.data.LoginMethod
import dev.frigateviewer.data.UntrustedCertificateException
import dev.frigateviewer.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Accepts an address without a scheme and assumes HTTPS for it. */
private fun parseServer(text: String): HttpUrl? {
    val trimmed = text.trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    return (if ("://" in trimmed) trimmed else "https://$trimmed").toHttpUrlOrNull()
}

@Composable
fun LoginScreen(expired: Boolean) {
    val graph = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(graph.session.server?.toString()?.trimEnd('/') ?: "") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(if (expired) "Your session ended. Please sign in again." else null) }
    var sso by remember { mutableStateOf(false) }
    var method by rememberSaveable { mutableStateOf(LoginMethod.Password) }
    // The address that was last probed, so that leaving the field again does not undo a manual choice.
    var probed by remember { mutableStateOf<HttpUrl?>(null) }

    fun detect() {
        val url = parseServer(server) ?: return
        if (url == probed) return
        probed = url
        scope.launch {
            try {
                withTrustPrompt(graph) {
                    val found = graph.loginProbe.detect(url)
                    // Ignore the answer if the address was edited in the meantime.
                    if (url == probed && found != null) {
                        method = found
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not reachable or not trusted. Signing in reports the reason, and leaving the field tries again.
                if (url == probed) probed = null
            }
        }
    }
    LaunchedEffect(Unit) { detect() }

    fun attempt(block: suspend () -> Unit) {
        val url = parseServer(server)
        if (url == null) {
            error = "Enter the address of your Frigate server."
            return
        }
        graph.session.setServer(url)
        scope.launch {
            busy = true
            error = null
            try {
                withTrustPrompt(graph, block)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when {
                    e is ApiException && e.code == 401 -> "Wrong username or password."
                    e is ApiException && e.code == 429 -> "Too many attempts. Wait a minute and try again."
                    e is ApiException && e.code in 300..399 -> "This address needs single sign-on.".also { method = LoginMethod.Sso }
                    e.isUntrusted() -> "The server's certificate was not trusted."
                    else -> e.message ?: "Could not connect."
                }
            }
            busy = false
        }
    }

    fun signIn() = attempt {
        graph.api.login(user.trim(), password)
        graph.api.profile()
        graph.session.signedIn()
    }

    if (sso) {
        SsoLogin(onClose = { sso = false })
        return
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), Alignment.Center) {
        Column(
            Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Text("Frigate Viewer", style = MaterialTheme.typography.displaySmallEmphasized)
            OutlinedTextField(
                server, {
                    server = it
                            probed = null
                },
                Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) detect() }, label = { Text("Server address") },
                placeholder = { Text("https://192.168.1.10:8971") }, singleLine = true,
                supportingText = if (server.trim().startsWith("http://")) {
                    { Text("Not encrypted. Others on the network can read your password.") }
                } else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            if (method != LoginMethod.Open) ConnectedChoice(
                listOf(LoginMethod.Password, LoginMethod.Sso), method,
                { if (it == LoginMethod.Sso) "SSO" else "Password" }, Modifier.fillMaxWidth(),
            ) { method = it }
            if (method == LoginMethod.Password) {
                OutlinedTextField(
                    user, { user = it }, Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
                    label = { Text("Username") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = ImeAction.Next,
                    ),
                )
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                    label = { Text("Password") }, singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton({ visible = !visible }) {
                            Icon(
                                if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                if (visible) "Hide password" else "Show password",
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { signIn() }),
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                {
                    when (method) {
                        LoginMethod.Password -> signIn()
                        // Connecting first lets the user approve a self-signed certificate before the web view opens.
                        LoginMethod.Sso -> attempt { probe(graph); sso = true }
                        LoginMethod.Open -> attempt { graph.api.profile(); graph.session.signedIn() }
                    }
                },
                Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
                enabled = !busy && (method != LoginMethod.Password || user.isNotBlank() && password.isNotEmpty()),
            ) {
                if (busy) LoadingIndicator(Modifier.size(32.dp))
                else Text(if (method == LoginMethod.Password) "Sign in" else "Continue")
            }
        }
    }
}

private fun Throwable.isUntrusted() = generateSequence(this) { it.cause }.any { it is UntrustedCertificateException }

/** Any answer from the server is fine here, only the connection matters. */
private suspend fun probe(graph: Graph) {
    try {
        graph.api.profile()
    } catch (_: ApiException) {
    } catch (_: kotlinx.serialization.SerializationException) {
    }
}

/** Repeats [block] once if the user approves the server's certificate. */
private suspend fun withTrustPrompt(graph: Graph, block: suspend () -> Unit) {
    val before = graph.trust.pin
    try {
        block()
    } catch (e: Exception) {
        if (!e.isUntrusted()) throw e
        graph.trust.pending.first { it == null }
        if (graph.trust.pin == before) throw e
        block()
    }
}

/**
 * Lets the identity provider run its own login pages, then takes over the resulting cookies.
 * The app never sees the credentials typed here.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SsoLogin(onClose: () -> Unit) {
    val graph = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    val server = graph.session.server ?: return onClose()
    var web by remember { mutableStateOf<WebView?>(null) }

    BackHandler { web?.takeIf { it.canGoBack() }?.goBack() ?: onClose() }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Sign in") },
            navigationIcon = { IconButton(onClose) { Icon(Icons.Rounded.Close, "Cancel") } },
        )
    }) { padding ->
        AndroidView(
            modifier = Modifier.padding(padding).fillMaxSize().imePadding(),
            factory = { context ->
                WebView(context).apply {
                    web = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().removeAllCookies(null)
                    webViewClient = object : WebViewClient() {
                        private var checking = false

                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                            val cert = error.certificate.x509Certificate
                            if (cert != null && graph.trust.matches(cert)) handler.proceed() else handler.cancel()
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            val page = url.toHttpUrlOrNull() ?: return
                            if (page.host != server.host || page.port != server.port || checking) return
                            checking = true
                            scope.launch {
                                // Frigate's own login page sets its cookie without loading a new page.
                                repeat(300) {
                                    val cookies = CookieManager.getInstance().getCookie(server.toString())
                                    if (cookies != null) {
                                        graph.session.adoptCookies(server, cookies)
                                        if (runCatching { graph.api.profile() }.isSuccess) {
                                            graph.session.signedIn()
                                            return@launch
                                        }
                                    }
                                    delay(2_000)
                                }
                                checking = false
                            }
                        }
                    }
                    loadUrl(server.toString())
                }
            },
            onRelease = {
                it.destroy()
                CookieManager.getInstance().removeAllCookies(null)
            },
        )
    }
}
