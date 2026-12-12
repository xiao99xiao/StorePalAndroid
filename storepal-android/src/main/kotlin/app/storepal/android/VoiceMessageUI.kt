package app.storepal.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

internal fun timeLabel(ms: Int): String = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)

@Composable
internal fun VoiceMessageButton(model: FeedbackViewModel, reply: Boolean) {
    val clip = model.voice(reply)
    val available = model.remainingVoiceBytes(reply)
    val focus = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    val enabled = !model.busy && !model.readingFiles
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(
            onClick = { focus.clearFocus(); editing = true },
            enabled = enabled && model.canRecord(reply),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("voice_edit"),
        ) {
            Icon(painterResource(R.drawable.sp_mic), null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (clip == null) R.string.sp_voice_record else R.string.sp_voice_label),
                modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            Text(timeLabel(clip?.voiceDuration ?: VOICE_LIMIT_MS))
        }
        if (clip != null) {
            TextButton(onClick = { model.setVoice(null, reply) }, enabled = enabled,
                modifier = Modifier.widthIn(max = 120.dp).testTag("voice_remove")) {
                Text(stringResource(R.string.sp_voice_remove), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (editing) VoiceEditor(clip, available, { editing = false }) {
        model.setVoice(it, reply)
        editing = false
    }
}

@Composable
private fun VoiceEditor(initial: PendingFile?, available: Int, cancel: () -> Unit, use: (PendingFile) -> Unit) {
    val context = LocalContext.current
    val audio = remember { VoiceRecorder(context.applicationContext, initial) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var pendingGrant by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) pendingGrant = true
        else audio.start(granted)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (pendingGrant) { pendingGrant = false; audio.start(true) }
    }
    fun record() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            audio.start(true)
        } else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    DisposableEffect(audio) { onDispose { audio.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { audio.interrupt() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { pendingGrant = false }
    LaunchedEffect(audio) { if (initial == null) record() }
    LaunchedEffect(audio.recording, audio.playing) {
        while (audio.recording || audio.playing) { delay(100); audio.tick() }
    }

    Dialog(onDismissRequest = cancel) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (audio.recording) R.string.sp_voice_recording else R.string.sp_voice_label),
                    style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                if (audio.recording || audio.clip != null) VoiceTimeline(audio)
                if (audio.recording) {
                    Button(onClick = audio::finish, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("voice_stop")) {
                        Text(stringResource(R.string.sp_voice_stop))
                    }
                } else {
                    if (audio.issue != 0) {
                        Text(stringResource(audio.issue), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        if (audio.issue == R.string.sp_voice_denied) {
                            TextButton(onClick = {
                                val settings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                                if (settings.resolveActivity(context.packageManager) != null) context.startActivity(settings)
                            }) { Text(stringResource(R.string.sp_voice_settings)) }
                        }
                    }
                    audio.clip?.let { clip ->
                        OutlinedButton(onClick = audio::togglePlay, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("voice_play")) {
                            Text(stringResource(if (audio.playing) R.string.sp_voice_pause else R.string.sp_voice_play))
                        }
                        if (clip.bytes.size > available) Text(stringResource(R.string.sp_attachment_limits), color = MaterialTheme.colorScheme.error)
                        Button(onClick = { use(clip) }, enabled = clip.bytes.size <= available,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("voice_use")) {
                            Text(stringResource(R.string.sp_voice_use))
                        }
                    }
                    if (audio.clip != null || audio.issue != 0) {
                        TextButton(onClick = { record() }) { Text(stringResource(if (audio.clip != null) R.string.sp_voice_again else R.string.sp_retry)) }
                    }
                }
                if (audio.issue != R.string.sp_voice_denied) Text(stringResource(R.string.sp_voice_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                TextButton(onClick = cancel) { Text(stringResource(R.string.sp_voice_cancel)) }
            }
        }
    }
}

@Composable
private fun VoiceTimeline(audio: VoiceRecorder) {
    val live = audio.recording
    val duration = if (live) VOICE_LIMIT_MS else audio.clip?.voiceDuration ?: VOICE_LIMIT_MS
    val progress = (audio.elapsed.toFloat() / duration).coerceIn(0f, 1f)
    val active = if (live) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Text("${timeLabel(audio.elapsed)} / ${timeLabel(duration)}", style = MaterialTheme.typography.headlineSmall)
    VoiceWaveform(audio, Modifier.fillMaxWidth().height(56.dp))
    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = active)
}

@Composable
internal fun VoiceWaveform(audio: VoiceRecorder, modifier: Modifier) {
    val live = audio.recording
    val progress = audio.elapsed.toFloat() / (audio.clip?.voiceDuration ?: VOICE_LIMIT_MS)
    val active = if (live) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val inactive = active.copy(alpha = 0.5f)
    Canvas(modifier) {
        val levels = audio.levels
        val count = (size.width / 5.dp.toPx()).toInt().coerceAtLeast(1)
        val step = size.width / count
        repeat(count) { i ->
            val index = if (live) levels.size - count + i else i * levels.size / count
            val height = (levels.getOrNull(index) ?: 0f) * (size.height - step) / 2
            val x = step * (i + 0.5f)
            drawLine(if (live || i < count * progress) active else inactive, Offset(x, center.y - height),
                Offset(x, center.y + height), strokeWidth = step * 0.55f, cap = StrokeCap.Round)
        }
    }
}
