package dev.frigateviewer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.frigateviewer.data.SessionState
import dev.frigateviewer.data.Trust
import dev.frigateviewer.graph
import dev.frigateviewer.player.TimelineModel
import kotlinx.coroutines.CancellationException

enum class Tab(val label: String, val icon: ImageVector) {
    Live("Live", Icons.Rounded.Videocam),
    Timeline("Timeline", Icons.Rounded.Timeline),
    Review("Review", Icons.Rounded.NotificationsActive),
    Exports("Exports", Icons.Rounded.MovieCreation),
    System("System", Icons.Rounded.MonitorHeart),
}

@Composable
fun Root() {
    val graph = LocalContext.current.graph
    val state by graph.session.state.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize()) {
        if (state == SessionState.SignedIn) SignedIn() else LoginScreen(expired = state == SessionState.Expired)
    }
    CertificateDialog()
}

@Composable
private fun SignedIn() {
    val graph = LocalContext.current.graph
    val info by graph.repository.info.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val pending by graph.trust.pending.collectAsStateWithLifecycle()
    LaunchedEffect(attempt, pending == null) {
        error = null
        try {
            graph.repository.refreshInfo()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Unknown error"
        }
    }
    val server = info
    when {
        server != null && server.cameras.isEmpty() ->
            Message("No cameras", "This account cannot see any enabled camera.", action = "Try again") { attempt++ }
        server != null -> Shell(server)
        error != null -> Message("Cannot reach Frigate", error, action = "Try again") { attempt++ }
        else -> Loading()
    }
}

@Composable
private fun Shell(info: dev.frigateviewer.data.ServerInfo) {
    var tab by rememberSaveable { mutableStateOf(Tab.Live) }
    var openCamera by rememberSaveable { mutableStateOf<String?>(null) }
    val timeline: TimelineModel = viewModel()

    fun showTimeline(camera: String, time: Double) {
        timeline.open(camera, time)
        openCamera = null
        tab = Tab.Timeline
    }

    val camera = info.cameras.find { it.id == openCamera }
    if (camera != null) {
        BackHandler { openCamera = null }
        CameraScreen(info, camera, onBack = { openCamera = null }) { showTimeline(camera.id, it) }
        return
    }
    BackHandler(tab != Tab.Live) { tab = Tab.Live }

    val content: @Composable (Modifier) -> Unit = { modifier ->
        when (tab) {
            Tab.Live -> LiveScreen(info, modifier) { openCamera = it }
            Tab.Timeline -> TimelineScreen(info, timeline, modifier) { tab = Tab.Exports }
            Tab.Review -> ReviewScreen(info, modifier, ::showTimeline)
            Tab.Exports -> ExportsScreen(info, modifier)
            Tab.System -> SystemScreen(info, modifier)
        }
    }
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    if (width >= 600.dp) {
        Row(Modifier.fillMaxSize()) {
            WideNavigationRail {
                Tab.entries.forEach {
                    WideNavigationRailItem(
                        selected = tab == it, onClick = { tab = it }, railExpanded = false,
                        icon = { Icon(it.icon, null) }, label = { Text(it.label) },
                    )
                }
            }
            Scaffold(Modifier.weight(1f)) { padding -> content(Modifier.padding(padding).consumeWindowInsets(padding)) }
        }
    } else {
        Scaffold(bottomBar = {
            ShortNavigationBar {
                Tab.entries.forEach {
                    ShortNavigationBarItem(
                        selected = tab == it, onClick = { tab = it },
                        icon = { Icon(it.icon, null) }, label = { Text(it.label) },
                    )
                }
            }
        }) { padding -> content(Modifier.padding(padding).consumeWindowInsets(padding)) }
    }
}

/** Asks before trusting a certificate that the system cannot verify. Shown on top of any screen. */
@Composable
private fun CertificateDialog() {
    val trust = LocalContext.current.graph.trust
    val certificate by trust.pending.collectAsStateWithLifecycle()
    val cert = certificate ?: return
    val changed = trust.pin != null
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (changed) "The server's certificate changed" else "Trust this server?") },
        text = {
            Text(
                (if (changed) "This is not the certificate you approved before. It is expected if you renewed it. " +
                    "Otherwise someone may be intercepting your connection.\n\n"
                else "Android cannot verify this certificate, which is normal for Frigate's self-signed default. " +
                    "Compare the fingerprint with your server if you can.\n\n") +
                    "Issued to: ${cert.subjectX500Principal.name}\nValid until: ${formatDay(cert.notAfter.time / 1000.0)} " +
                    "${cert.notAfter.toInstant().atZone(java.time.ZoneId.systemDefault()).year}\n\nSHA-256:\n" +
                    Trust.fingerprint(cert),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default),
            )
        },
        confirmButton = { TextButton({ trust.approve(cert) }) { Text("Trust certificate") } },
        dismissButton = { TextButton({ trust.pending.value = null }) { Text("Cancel") } },
    )
}
