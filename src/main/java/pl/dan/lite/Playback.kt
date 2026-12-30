package pl.dan.lite

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.AudioTimestamp
import android.os.SystemClock

// Keep captions on the presentation clock, not the write-ahead position.
internal class Playback(context: Context, private val samples: ByteArray, interrupted: () -> Unit) {
    private var player: AudioTrack? = null
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { change -> if (change < 0 && player != null) interrupted() }
        .build()
    private var lastHead = 0
    private var advanced = 0L
    private val stamp = AudioTimestamp()
    private var origin = 0L
    private var timed = false
    private var shown = 0

    fun play(): Boolean {
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size).build()
        player = track
        check(track.write(samples, 0, samples.size) == samples.size)
        track.play()
        advanced = SystemClock.elapsedRealtime()
        return true
    }
    fun progress(): Int? {
        val track = player ?: return null
        val head = track.playbackHeadPosition
        if (head != lastHead) {
            lastHead = head
            advanced = SystemClock.elapsedRealtime()
        }
        check(SystemClock.elapsedRealtime() - advanced < 2500) { "Playback stalled" }
        if (head == 0) return 0
        val now = System.nanoTime()
        if (origin == 0L) origin = now
        // Some routes have no hardware timestamps. In that case use the
        // first advancing head as the start and never run ahead of it.
        if (!timed && now - origin < 500_000_000L && track.getTimestamp(stamp) && stamp.framePosition > 0) {
            val start = stamp.nanoTime - stamp.framePosition * 1_000_000_000L / track.sampleRate
            if (kotlin.math.abs(now - start) < 1_000_000_000L) {
                origin = start
                timed = true
            }
        }
        val played = ((now - origin) * track.sampleRate / 1_000_000_000L).toInt()
        shown = maxOf(shown, minOf(head, played))
        return shown.takeIf { it < samples.size / 2 }
    }
    fun close() {
        player?.release()
        player = null
        manager.abandonAudioFocusRequest(focus)
    }
}
