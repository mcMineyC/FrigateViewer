package dev.frigateviewer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.frigateviewer.data.SessionState
import dev.frigateviewer.ui.FrigateTheme
import dev.frigateviewer.ui.Root
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = graph
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.session.state.collectLatest { state ->
                    if (state == SessionState.SignedIn) coroutineScope {
                        launch { graph.live.run() }
                        launch { graph.repository.pollStats() }
                    }
                }
            }
        }
        setContent { FrigateTheme { Root() } }
    }
}
