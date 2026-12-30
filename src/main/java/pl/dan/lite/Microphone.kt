package pl.dan.lite

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioFormat.*
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.pow

// Both Android entry points use DAN's sliding window and Agreement.
internal class Microphone(private val context: Context, val turn: Turn) {
    @Volatile private var running = true
    @Volatile private var next = Int.MAX_VALUE
    @Volatile private var decoded = 0
    val options = Settings.read(context)
    private val engine by lazy { Engines.listener(context.applicationContext, options.threads) }
    private val session by lazy { rules.callAttr("Recognition") }
    fun stop() { running = false }
    fun cancel() { turn.close(); stop() }

    @SuppressLint("MissingPermission")
    fun start(update: (String, Boolean, Int) -> Unit, fail: (Throwable) -> Unit,
              ready: () -> Unit = {}, speech: () -> Unit = {}, silenceMs: Int = 0,
              partials: Boolean = options.liveText) = thread(name="voice-mic") {
        val sr = 16000
        val frame = ShortArray(sr / 10)
        val window = FloatArray(sr * 120)
        var used = 0
        var offset = 0
        var signal = false
        var timeout = 0
        var shown = ""
        var decodeError: Exception? = null
        fun submit(final: Boolean) {
            if (!turn.active) return
            next = Int.MAX_VALUE // Only the worker schedules another partial.
            val total = offset + used
            val full = final && offset == 0 && used <= timeout
            // Keep the usual 16 s window. If decoding fell behind, also
            // keep all unread audio and two seconds around the last cut.
            val first = if (full) 0 else maxOf(offset, minOf(total - 16 * sr, decoded - 2 * sr))
            val snapshot = window.copyOfRange(first - offset, used)
            speechWorker.execute {
                if (!turn.active || (!running && !final)) return@execute
                // A failed partial also drains and releases the mic. Deliver
                // its error once, in place of the queued final recognition.
                decodeError?.let { return@execute fail(it) }
                try {
                    val recognizer = engine
                    val started = SystemClock.elapsedRealtime()
                    do {
                        if (!turn.active || (!running && !final)) return@execute
                        // Catch up in overlapping windows without emitting stale drafts.
                        val end = if (full) total else minOf(total, maxOf(decoded, first) + 14 * sr)
                        val start = session.callAttr("start_sample", end, full).toInt().coerceIn(first, end)
                        val audio = if (start == first && end == total) snapshot
                            else snapshot.copyOfRange(start - first, end - first)
                        val done = final && end == total
                        val words = recognizer.transcribe(session, audio, start, done)
                        decoded = end
                        if (turn.active && end == total && (done || (running && partials && words != shown))) {
                            shown = words
                            update(words, done, session["pace_ms"]!!.toInt())
                        }
                    } while (decoded < total)
                    // Vozzy leaves about a third of real time free between passes.
                    // Without live text we need only occasional long-utterance checkpoints.
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val wait = if (partials) maxOf(options.intervalMs, minOf(8000L, elapsed * 3 / 2).toInt()) else 8000
                    next = total + wait * (sr / 1000)
                } catch (e: Exception) {
                    decodeError = e
                    stop()
                    if (final && turn.active) fail(e)
                }
            }
        }
        var input: AudioRecord? = null
        try {
            val settings = JSONObject(context.speechConfig())
            val threshold = 32768 * 10.0.pow(options.thresholdDb / 20.0)
            val minimum = sr * options.minimumMs / 1000
            timeout = (sr * settings.getDouble("stt_timeout_seconds")).toInt()
            val size = AudioRecord.getMinBufferSize(sr, CHANNEL_IN_MONO, ENCODING_PCM_16BIT)
            check(size > 0)
            val source = if (options.speechMic) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.MIC
            val builder = AudioRecord.Builder().setAudioSource(source)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setChannelMask(CHANNEL_IN_MONO)
                    .setEncoding(ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(maxOf(size, sr))
            if (Build.VERSION.SDK_INT >= 31) builder.setContext(context)
            if (!turn.active) return@thread
            if (!running) { update("", true, 0); return@thread }
            val record = builder.build()
            input = record
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            // Capture from the first frame, but snapshot the latest audio
            // once the model is warm. A cold load can outlast the first words.
            Engines.warm(context.applicationContext, turn) {
                next = if (partials) maxOf(sr / 2, sr * options.intervalMs / 1000) else 12 * sr
            }
            var voiced = 0
            var quiet = 0
            var lastBuffer = SystemClock.elapsedRealtime()
            var remaining = record.bufferSizeInFrames
            while (turn.active) {
                // At Stop drain at most one device buffer, not just one 100 ms frame.
                val draining = !running
                if (used == window.size) {
                    val dropped = used - 16 * sr
                    window.copyInto(window, 0, dropped, used)
                    offset += dropped
                    used -= dropped
                }
                // Some head units open a mic but never deliver a buffer.
                // Even then Stop must not wait for a blocking hardware read.
                val n = record.read(frame, 0, minOf(frame.size, window.size - used), AudioRecord.READ_NON_BLOCKING)
                if (n == 0) {
                    if (draining) break
                    check(SystemClock.elapsedRealtime() - lastBuffer < 2500) { "No microphone buffers" }
                    Thread.sleep(20)
                    continue
                }
                check(n > 0) { "AudioRecord read $n" }
                if (offset == 0 && used == 0 && !draining) ready()
                lastBuffer = SystemClock.elapsedRealtime()
                var energy = 0L
                for (i in 0 until n) {
                    energy += frame[i].toLong() * frame[i]
                    window[used++] = frame[i] / 32768f
                }
                // Idle inputs can dither even with the microphone muted. Ignore
                // only the initial noise floor (about -72 dBFS), retain 300 ms
                // of pre-roll, and never gate the rest of the utterance.
                if (!signal && energy > 8L * 8 * n) {
                    val onset = frame.indexOfFirst { it < -8 || it > 8 }
                    val skipped = used - n + onset - sr * 300 / 1000
                    if (skipped > 0) {
                        window.copyInto(window, 0, skipped, used)
                        used -= skipped
                        offset = 0
                    }
                    signal = true
                }
                if (draining) {
                    remaining -= n
                    if (remaining <= 0) break
                    continue
                }
                // Manual dictation runs until Stop. An optional silence interval ends a phrase.
                if (silenceMs > 0) {
                    if (energy >= threshold * threshold * n) {
                        if (voiced == 0) speech()
                        voiced += n
                        quiet = 0
                    } else quiet += n
                    if ((voiced >= minimum && quiet >= silenceMs * (sr / 1000)) ||
                        (voiced < minimum && used >= timeout) || used == window.size) break
                }
                if (signal && offset + used >= next) submit(false)
            }
            running = false
            // A client may start the next capture from its result callback.
            input = null
            record.release()
            if (signal) submit(true) else if (turn.active) update("", true, 0)
        } catch (e: Exception) {
            stop()
            if (turn.active) fail(e)
        } finally {
            input?.release()
            window.fill(0f)
            frame.fill(0)
        }
    }
}
