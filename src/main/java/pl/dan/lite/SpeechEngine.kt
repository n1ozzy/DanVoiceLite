package pl.dan.lite

import android.app.Activity
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.speech.tts.*
import android.speech.tts.TextToSpeech.*
import android.util.Log
import java.util.Locale

// Android owns playback for other apps. Only the standalone screen uses Playback.
class SpeechEngine : TextToSpeechService() {
    private val speakers by lazy { speakers() }
    @Volatile private var cancel: (() -> Unit)? = null

    override fun onGetLanguage() = arrayOf("pol", "POL", "")
    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?) = when {
        !lang.equals("pol", true) && !lang.equals("pl", true) -> LANG_NOT_SUPPORTED
        country.equals("POL", true) || country.equals("PL", true) -> LANG_COUNTRY_AVAILABLE
        else -> LANG_AVAILABLE
    }
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?) =
        onIsLanguageAvailable(lang, country, variant)
    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?) =
        if (onIsLanguageAvailable(lang, country, variant) < 0) null else preferredSpeaker()
    override fun onGetVoices() = speakers.map {
        Voice(it, Locale.forLanguageTag("pl-PL"), Voice.QUALITY_NORMAL, Voice.LATENCY_HIGH,
            false, setOf(Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS))
    }
    override fun onIsValidVoiceName(name: String?) = if (name in speakers) SUCCESS else ERROR
    override fun onLoadVoice(name: String?) = onIsValidVoiceName(name)
    override fun onStop() { cancel?.invoke() }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val turn = Turn.claim()
        try {
            if (turn == null) return callback.error(ERROR_SERVICE)
            cancel = turn::close
            val text = request.charSequenceText.toString()
            val name = request.voiceName?.takeIf { it.isNotBlank() } ?: preferredSpeaker()
            if (text.none(Char::isLetterOrDigit) || name !in speakers) return callback.error(ERROR_INVALID_REQUEST)
            val reading = Reading(applicationContext, turn, text, name, request.speechRate.coerceIn(50, 200))
            var frame = 0
            val limit = callback.maxBufferSize and -2
            check(limit > 0)
            while (turn.active) {
                val pending = reading.buffered()
                // Stop both the native render and the wait behind other work on the shared worker.
                cancel = { turn.close(); pending.cancel(false) }
                if (!turn.active) return
                val clip = pending.get() ?: return
                if (!turn.active) return
                // A car host can duck the radio in onStart. Wait for actual PCM before signalling it.
                if (frame == 0 && callback.start(24000, AudioFormat.ENCODING_PCM_16BIT, 1) != SUCCESS) return
                // The caller can reveal the original string with onRangeStart.
                val row = clip.row
                var i = 0
                while (i < row.length) {
                    if (!turn.active) return
                    // Removed markup can map many source characters to one audio frame.
                    val at = clip.timing.frame(i)
                    val start = reading.offset(row, i++)
                    while (i < row.length && clip.timing.frame(i) == at) i++
                    callback.rangeStart(frame + at, start, reading.offset(row, i))
                }
                var pos = 0
                while (pos < clip.pcm.size && turn.active) {
                    val size = minOf(limit, clip.pcm.size - pos)
                    if (callback.audioAvailable(clip.pcm, pos, size) != SUCCESS) return
                    pos += size
                }
                if (clip.last) break
                frame += clip.frames
            }
        } catch (e: Exception) {
            if (turn?.active == false) return
            Log.e("VoiceLite", "Speech synthesis failed (${e.javaClass.simpleName})")
            callback.error(ERROR_SYNTHESIS)
        } finally {
            cancel = null
            turn?.close()
            callback.done()
        }
    }
}

// System settings ask for installed languages before enabling a TTS engine.
class VoiceData : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setResult(Engine.CHECK_VOICE_DATA_PASS, Intent()
            .putStringArrayListExtra(Engine.EXTRA_AVAILABLE_VOICES, arrayListOf("pol-POL"))
            .putStringArrayListExtra(Engine.EXTRA_UNAVAILABLE_VOICES, arrayListOf()))
        finish()
    }
}
