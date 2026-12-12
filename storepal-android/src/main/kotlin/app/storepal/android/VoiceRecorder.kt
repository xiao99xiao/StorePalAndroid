package app.storepal.android

import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

internal const val VOICE_LIMIT_MS = 60_000

/** Owned by a single recording dialog. Unconfirmed takes never reach the upload queue. */
internal class VoiceRecorder(private val context: Context, initial: PendingFile?) {
    var clip by mutableStateOf(initial); private set
    var elapsed by mutableIntStateOf(0); private set
    var levels by mutableStateOf(initial?.levels.orEmpty()); private set
    var issue by mutableIntStateOf(0); private set
    var recording by mutableStateOf(false); private set
    var playing by mutableStateOf(false); private set

    private var input: MediaRecorder? = null
    private var output: RandomAccessFile? = null
    private var player: MediaPlayer? = null
    private var startTime = 0L
    private var closed = false
    private val manager = context.getSystemService(AudioManager::class.java)
    private val focus = AudioManager.OnAudioFocusChangeListener { if (it < 0) interrupt() }

    // Unlink immediately. Only our open descriptors can access the audio, even
    // if Android kills the process before the user dismisses the editor.
    private fun temporaryAudio(): RandomAccessFile {
        val file = File.createTempFile("sp-audio-", ".m4a", context.cacheDir)
        val handle = RandomAccessFile(file, "rw")
        if (!file.delete()) { handle.close(); error("Unable to create private recording") }
        return handle
    }

    @Suppress("DEPRECATION")
    private fun requestFocus() {
        check(manager.requestAudioFocus(focus, AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() { manager.abandonAudioFocus(focus) }

    @Suppress("DEPRECATION")
    fun start(granted: Boolean) {
        if (closed || recording) return
        if (!granted) { issue = R.string.sp_voice_denied; return }
        pause()
        try {
            requestFocus()
            val file = temporaryAudio().also { output = it }
            val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            input = recorder
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(24_000)
                setAudioEncodingBitRate(64_000)
                setOutputFile(file.fd)
                setMaxDuration(VOICE_LIMIT_MS)
                setOnInfoListener { source, what, _ ->
                    if (source === input && what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) finish()
                }
                setOnErrorListener { source, _, _ ->
                    if (source === input) { releaseInput(); issue = R.string.sp_voice_failed }
                }
                prepare()
                start()
            }
            recording = true
            startTime = SystemClock.elapsedRealtime()
            levels = emptyList()
            elapsed = 0
            issue = 0
        } catch (_: Exception) {
            releaseInput()
            issue = R.string.sp_voice_failed
        }
    }

    fun tick() {
        if (recording) {
            elapsed = (SystemClock.elapsedRealtime() - startTime).toInt().coerceIn(0, VOICE_LIMIT_MS)
            if (elapsed >= VOICE_LIMIT_MS) { finish(); return }
            val peak = runCatching { input?.maxAmplitude ?: 0 }.getOrDefault(0)
            levels = levels + sqrt(peak / 32767f).coerceIn(0f, 1f)
        } else if (playing) {
            elapsed = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
        }
    }

    fun finish() {
        val recorder = input ?: return
        val file = output ?: return
        try {
            // Some devices have already stopped on reaching the hardware limit.
            runCatching { recorder.stop() }
            val metadata = MediaMetadataRetriever()
            val duration = try {
                metadata.setDataSource(file.fd)
                metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            } finally { metadata.release() }
            if (duration < 1000) { issue = R.string.sp_voice_short; return }
            require(file.length() in 1..app.storepal.core.AttachmentLimits.MAX_FILE_BYTES.toLong())
            file.seek(0)
            val bytes = ByteArray(file.length().toInt()).also { file.readFully(it) }
            clip = PendingFile("voice.m4a", bytes, voiceDuration = duration.coerceAtMost(VOICE_LIMIT_MS), levels = levels)
        } catch (_: Exception) {
            issue = if (SystemClock.elapsedRealtime() - startTime < 1000) R.string.sp_voice_short else R.string.sp_voice_failed
        } finally { releaseInput() }
    }

    private fun releaseInput() {
        recording = false
        val recorder = input
        input = null
        runCatching { recorder?.release() }
        runCatching { output?.close() }
        output = null
        elapsed = 0
        levels = clip?.levels.orEmpty()
        abandonFocus()
    }

    fun togglePlay() {
        val current = clip ?: return
        if (playing) { pause(); return }
        try {
            requestFocus()
            val audio = MediaPlayer().also { player = it }
            temporaryAudio().use { file ->
                file.write(current.bytes)
                file.seek(0)
                audio.setDataSource(file.fd)
            }
            audio.setOnCompletionListener { if (it === player) { pause(); elapsed = 0 } }
            audio.setOnErrorListener { source, _, _ ->
                if (source === player) { pause(); issue = R.string.sp_voice_failed }
                true
            }
            audio.prepare()
            if (elapsed > 0) audio.seekTo(elapsed)
            audio.start()
            playing = true
            issue = 0
        } catch (_: Exception) {
            pause()
            issue = R.string.sp_voice_failed
        }
    }

    private fun pause() {
        val audio = player
        player = null
        if (audio != null) {
            elapsed = runCatching { audio.currentPosition }.getOrDefault(0)
            audio.release()
        }
        playing = false
        abandonFocus()
    }

    fun interrupt() { if (recording) finish() else if (playing) pause() }

    // A replacement that exceeds the remaining quota must never be played
    // in place of the original file still queued for sending.
    fun restore(draft: PendingFile?) {
        pause()
        elapsed = 0
        clip = draft
        levels = draft?.levels.orEmpty()
        issue = 0
    }

    fun close() {
        closed = true
        if (recording) releaseInput() else pause()
    }
}
