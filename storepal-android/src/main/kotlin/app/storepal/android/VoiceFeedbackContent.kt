package app.storepal.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay

@Composable
internal fun VoiceFeedbackContent(
    model: FeedbackViewModel, onRecording: (Boolean) -> Unit,
    close: () -> Unit, openStandard: (history: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val audio = remember(model.sent) { VoiceRecorder(context.applicationContext, model.voice(false)) }
    var retaking by remember { mutableStateOf(false) }
    val preview = model.voice(false) != null && !retaking
    val enabled = !model.busy && !model.readingFiles && !audio.recording
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val minimumHeight = with(LocalDensity.current) { (windowHeight.toDp() * 0.45f).coerceIn(342.dp, 430.dp) }
    DisposableEffect(audio) { onDispose { audio.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { audio.interrupt() }
    LaunchedEffect(audio.recording, audio.playing) {
        onRecording(audio.recording)
        while (audio.recording || audio.playing) { delay(100); audio.tick() }
    }
    LaunchedEffect(audio.clip) {
        val take = audio.clip ?: return@LaunchedEffect
        if (take !== model.voice(false)) {
            model.setVoice(take, false)
            if (model.voice(false) === take) retaking = false
            else audio.restore(model.voice(false))
        }
    }
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
        .heightIn(min = minimumHeight).padding(horizontal = 24.dp).padding(bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { audio.interrupt(); close() }, enabled = enabled) {
                Icon(painterResource(R.drawable.sp_voice_close), stringResource(R.string.sp_close))
            }
            Text(stringResource(R.string.sp_voice_title), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (model.voice(false) == null) {
                IconButton(onClick = { openStandard(true) }, enabled = enabled) {
                    Icon(painterResource(R.drawable.sp_voice_inbox), stringResource(R.string.sp_conversations))
                }
            } else Spacer(Modifier.width(48.dp))
        }
        Spacer(Modifier.height(16.dp))
        when {
            model.sent -> {
                Text(stringResource(R.string.sp_sent), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.sp_sent_detail), textAlign = TextAlign.Center)
                if (model.partial) Text(stringResource(R.string.sp_partial), color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(24.dp))
                Button(close) { Text(stringResource(R.string.sp_close)) }
                TextButton(model::startAgain) { Text(stringResource(R.string.sp_another)) }
            }
            preview -> VoiceReview(audio, model) {
                audio.interrupt()
                model.clearError()
                retaking = true
            }
            else -> {
                HoldToRecord(audio)
                model.error?.let {
                    ErrorMessage(it)
                    if (!retaking && model.otherFiles(false).isNotEmpty()) Attachments(model, false)
                }
                if (audio.recording) {
                    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.sp_voice_release), color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    TextButton(onClick = { if (retaking) retaking = false else openStandard(false) }) {
                        if (!retaking) {
                            Icon(painterResource(R.drawable.sp_voice_keyboard), null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(stringResource(if (retaking) R.string.sp_voice_previous else R.string.sp_voice_text))
                    }
                }
            }
        }
    }
}

@Composable
private fun HoldToRecord(audio: VoiceRecorder) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    // A permission dialog ends the gesture. Never open a mic from its callback.
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { denied = !it }
    fun start() {
        denied = false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            audio.start(true)
            if (audio.recording) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    val live = audio.recording
    val color = if (live) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val onColor = if (live) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
    Column(Modifier.heightIn(min = 76.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        if (live) {
            Text("${timeLabel(audio.elapsed)} / ${timeLabel(VOICE_LIMIT_MS)}", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            VoiceWaveform(audio, Modifier.width(186.dp).height(28.dp))
        } else {
            Text(stringResource(R.string.sp_voice_hold), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.sp_voice_limit), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
    Spacer(Modifier.height(16.dp))
    val action = stringResource(if (live) R.string.sp_voice_stop else R.string.sp_voice_record)
    Box(Modifier.size(156.dp).testTag("voice_hold").semantics {
        role = Role.Button
        contentDescription = action
        onClick { if (audio.recording) audio.finish() else start(); true }
    }.pointerInput(audio) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            start()
            try {
                do {
                    val event = awaitPointerEvent()
                    val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                    finger.consume()
                } while (finger.pressed)
            } finally { audio.finish() }
        }
    }.background(color.copy(alpha = 0.06f), CircleShape).padding(12.dp)
        .background(color.copy(alpha = 0.12f), CircleShape).padding(12.dp)
        .background(color, CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.sp_mic), null, Modifier.size(48.dp), tint = onColor)
    }
    Spacer(Modifier.height(16.dp))
    val issue = if (denied) R.string.sp_voice_denied else audio.issue
    if (issue != 0 && !live) {
        Text(stringResource(issue), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (denied) TextButton(onClick = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
        }) { Text(stringResource(R.string.sp_voice_settings)) }
    }
}

@Composable
private fun VoiceReview(audio: VoiceRecorder, model: FeedbackViewModel, retake: () -> Unit) {
    var expanded by remember { mutableStateOf(model.message.isNotEmpty()) }
    val focus = LocalFocusManager.current
    val enabled = !model.busy && !model.readingFiles
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.09f),
        MaterialTheme.shapes.large).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledIconButton(onClick = audio::togglePlay, enabled = enabled, modifier = Modifier.size(48.dp).testTag("voice_play")) {
            Icon(painterResource(if (audio.playing) R.drawable.sp_voice_pause else R.drawable.sp_voice_play),
                stringResource(if (audio.playing) R.string.sp_voice_pause else R.string.sp_voice_play))
        }
        VoiceWaveform(audio, Modifier.weight(1f).height(32.dp))
        Text(timeLabel(if (audio.elapsed > 0) audio.elapsed else audio.clip?.voiceDuration ?: 0),
            style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { focus.clearFocus(); retake() }, enabled = enabled,
            contentPadding = PaddingValues(4.dp), modifier = Modifier.testTag("voice_retake")) {
            Text(stringResource(R.string.sp_voice_retake))
        }
    }
    if (audio.issue == R.string.sp_voice_failed) Text(stringResource(audio.issue))
    Spacer(Modifier.height(16.dp))
    var editingEmail by remember { mutableStateOf(false) }
    val invalid = !editingEmail && model.email.isNotEmpty() && !validEmail(model.email)
    OutlinedTextField(model.email, model::email, Modifier.fillMaxWidth().testTag("feedback_email")
        .onFocusChanged { editingEmail = it.isFocused },
        label = { Text(stringResource(R.string.sp_voice_email)) }, singleLine = true, enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        isError = invalid,
        supportingText = if (invalid) { { Text(stringResource(R.string.sp_voice_invalid)) } } else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done))
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("voice_options")
        .semantics { if (expanded) collapse { expanded = false; true } else expand { expanded = true; true } }
        .clickable(enabled) { focus.clearFocus(); expanded = !expanded },
        verticalAlignment = Alignment.CenterVertically) {
        val count = model.otherFiles(false).size
        Text(stringResource(R.string.sp_voice_more) + if (count == 0) "" else " ($count)",
            Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(painterResource(R.drawable.sp_voice_expand), null, Modifier.rotate(if (expanded) 180f else 0f))
    }
    if (expanded) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Categories(model, voice = true)
            OutlinedTextField(model.message, model::message, Modifier.fillMaxWidth(), enabled = enabled,
                label = { Text(stringResource(R.string.sp_voice_note)) }, maxLines = 6,
                isError = model.message.length > 5000)
            Attachments(model, false)
            Text(stringResource(R.string.sp_diagnostics), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    model.error?.let { ErrorMessage(it) }
    Spacer(Modifier.height(12.dp))
    Button(onClick = { focus.clearFocus(); audio.interrupt(); model.submit() },
        enabled = enabled && validEmail(model.email) && model.voice(false) != null && model.acceptsMessage(false),
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("feedback_send")) {
        Text(stringResource(if (model.busy) R.string.sp_sending else R.string.sp_send_feedback))
    }
}
