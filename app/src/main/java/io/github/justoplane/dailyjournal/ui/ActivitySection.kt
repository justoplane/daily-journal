package io.github.justoplane.dailyjournal.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.justoplane.dailyjournal.data.Entry
import io.github.justoplane.dailyjournal.data.EntryState
import io.github.justoplane.dailyjournal.pipeline.PipelineProgress
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dayFormat = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
private val timeFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

private fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun formatMoment(millis: Long): String {
    val t = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    val day = if (t.toLocalDate() == LocalDate.now()) "today" else t.format(dayFormat)
    return "$day at ${t.format(timeFormat)}"
}

/** Where an entry is in the pipeline, in plain words. */
private fun statusText(e: Entry): String = when {
    e.state == EntryState.APPENDED -> "Added to journal" + (e.appendedAt?.let { " ${formatMoment(it)}" } ?: "")
    e.skipped -> "Skipped after repeated errors. Tap Retry now to try again."
    else -> when (e.state) {
        EntryState.RECORDING -> "Recording"
        EntryState.RECORDED -> "Step 1 of 4: waiting to upload audio"
        EntryState.AUDIO_UPLOADED -> "Step 2 of 4: audio uploaded, waiting to transcribe"
        EntryState.TRANSCRIBED -> "Step 3 of 4: transcribed, waiting to clean up"
        EntryState.FORMATTED -> "Step 4 of 4: cleaned up, waiting to add to journal"
        EntryState.APPENDED -> ""
    }
}

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
}

/** Queue state, live progress of the current step, and the last few entries. */
@Composable
fun ActivitySection(
    queueStatus: String?,
    progress: PipelineProgress?,
    recent: List<Entry>,
    journalFileId: String?,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Queue: ${queueStatus ?: "idle"}", style = MaterialTheme.typography.bodyMedium)
        if (journalFileId != null) {
            OutlinedButton(onClick = { open(context, "https://drive.google.com/file/d/$journalFileId/view") }) {
                Text("Open journal.md in Drive")
            }
        }
        if (recent.isEmpty()) {
            Text("No entries yet.", style = MaterialTheme.typography.bodySmall)
        }
        recent.forEach { e -> EntryCard(e, progress?.takeIf { it.entryId == e.id }) }
    }
}

@Composable
private fun EntryCard(e: Entry, progress: PipelineProgress?) {
    val context = LocalContext.current
    val link = e.driveAudioLink
    val done = e.state == EntryState.APPENDED
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (link != null) Modifier.clickable { open(context, link) } else Modifier),
        colors = if (done) CardDefaults.cardColors() else CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val t = e.recordedTime
            val title = buildString {
                append(t.format(dayFormat)).append(" · ").append(t.format(timeFormat))
                if (e.durationMs > 0) append(" · ").append(formatDuration(e.durationMs))
                if (e.recovered) append(" · cut short")
            }
            Text(title, fontWeight = FontWeight.SemiBold)
            if (progress != null) {
                val pct = progress.fraction?.let { " ${(it * 100).toInt()}%" } ?: ""
                Text(progress.step + pct, style = MaterialTheme.typography.bodySmall)
                val fraction = progress.fraction
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            } else {
                Text(statusText(e), style = MaterialTheme.typography.bodySmall)
            }
            if (!done && e.lastError != null) {
                Text(
                    "Last error: ${e.lastError}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 3,
                )
            }
            if (link != null) {
                Text("Tap to open the audio in Drive", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
