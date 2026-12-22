package dev.frigateviewer.ui

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun Loading(modifier: Modifier = Modifier) = Box(modifier.fillMaxSize(), Alignment.Center) { ContainedLoadingIndicator() }

@Composable
fun Message(
    title: String, text: String? = null, icon: ImageVector = Icons.Rounded.CloudOff,
    action: String? = null, modifier: Modifier = Modifier, onAction: () -> Unit = {},
) = Column(
    modifier.fillMaxSize().padding(32.dp),
    Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
    Text(title, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
    if (text != null) Text(
        text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (action != null) Button(onAction) { Text(action) }
}

/** M3 Expressive connected button group for picking exactly one option. */
@Composable
fun <T> ConnectedChoice(
    options: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit,
) = Row(modifier, Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
    options.forEachIndexed { i, option ->
        ToggleButton(
            checked = option == selected,
            onCheckedChange = { onSelect(option) },
            modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
            shapes = when (i) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
        ) { Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** Label that stays readable on top of video. */
@Composable
fun VideoBadge(text: String, modifier: Modifier = Modifier, color: Color = Color.Black.copy(alpha = 0.6f)) =
    Surface(modifier, shape = MaterialTheme.shapes.small, color = color, contentColor = Color.White) {
        Text(
            text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }

/** Small status symbol on top of video. The description is for screen readers. */
@Composable
fun VideoIcon(icon: ImageVector, description: String, modifier: Modifier = Modifier) =
    Surface(modifier, shape = MaterialTheme.shapes.small, color = Color.Black.copy(alpha = 0.6f), contentColor = Color.White) {
        Icon(icon, description, Modifier.padding(4.dp).size(16.dp))
    }

fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

fun Context.openWeb(url: String) =
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
        .onFailure { toast("No web browser is available") }

fun formatTime(context: Context, seconds: Double, withSeconds: Boolean = false): String {
    val hours = if (DateFormat.is24HourFormat(context)) "HH" else "h"
    val suffix = if (DateFormat.is24HourFormat(context)) "" else " a"
    val pattern = "$hours:mm" + (if (withSeconds) ":ss" else "") + suffix
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date((seconds * 1000).toLong()))
}

fun formatDay(seconds: Double): String {
    val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEE d MMM")
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date((seconds * 1000).toLong()))
}

fun String.asLabel() = replace('_', ' ').replaceFirstChar { it.uppercase() }
