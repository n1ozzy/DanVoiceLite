package pl.dan.lite

import android.Manifest.permission.RECORD_AUDIO
import android.content.ContextParams
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.*
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent.*
import android.speech.SpeechRecognizer.*

class DictationService : RecognitionService() {
    private val main = Handler(Looper.getMainLooper())
    private var mic: Microphone? = null
    private var caller: Callback? = null

    private fun finish() {
        mic?.cancel()
        mic = null
        caller = null
    }

    private fun unsupported(intent: Intent): Int? {
        val lang = intent.getStringExtra(EXTRA_LANGUAGE)?.substringBefore('-')?.substringBefore('_')
        return when {
            intent.hasExtra(EXTRA_AUDIO_SOURCE) -> ERROR_CLIENT // Never substitute a live mic for a file.
            !lang.isNullOrBlank() && !lang.equals("pl", true) && !lang.equals("pol", true) ->
                if (Build.VERSION.SDK_INT >= 31) ERROR_LANGUAGE_NOT_SUPPORTED else ERROR_CLIENT
            else -> null
        }
    }

    override fun onStartListening(intent: Intent, listener: Callback) {
        if (checkSelfPermission(RECORD_AUDIO) != PERMISSION_GRANTED)
            return listener.error(ERROR_INSUFFICIENT_PERMISSIONS)
        unsupported(intent)?.let { return listener.error(it) }
        val context = if (Build.VERSION.SDK_INT >= 31) createContext(ContextParams.Builder()
            .setNextAttributionSource(listener.callingAttributionSource).build()) else this
        val turn = Turn.claim() ?: return listener.error(ERROR_RECOGNIZER_BUSY)
        caller = listener
        val capture = Microphone(context, turn)
        mic = capture
        val partials = intent.getBooleanExtra(EXTRA_PARTIAL_RESULTS, false)
        // Android callers can supply their own interval. Manual mode is for the in-app Stop button.
        val fallback = capture.options.silenceMs.takeIf { it > 0 } ?: 1100
        val silence = intent.getLongExtra(EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, fallback.toLong())
            .coerceIn(300L, 10000L).toInt()
        fun emit(block: Callback.() -> Unit) {
            main.post {
                if (caller === listener) try { listener.block() } catch (_: RemoteException) { finish() }
            }
        }
        var heard = false
        fun Callback.reportSpeech() {
            if (heard) return
            heard = true
            beginningOfSpeech()
        }
        capture.start(ready = { emit { readyForSpeech(Bundle()) } },
            speech = { emit { reportSpeech() } }, silenceMs = silence, partials = partials,
            update = { words, done, _ -> emit {
                // Quiet speech can be recognized below the endpoint threshold.
                if (words.isNotEmpty()) reportSpeech()
                val result = Bundle().apply { putStringArrayList(RESULTS_RECOGNITION, arrayListOf(words)) }
                if (done) {
                    finish()
                    if (heard) endOfSpeech()
                    if (words.isEmpty()) error(if (heard) ERROR_NO_MATCH else ERROR_SPEECH_TIMEOUT)
                    else results(result)
                } else if (partials && words.isNotEmpty()) partialResults(result)
            } },
            fail = { e -> emit {
                finish()
                error(if (e is SecurityException) ERROR_INSUFFICIENT_PERMISSIONS else ERROR_AUDIO)
            } })
    }

    override fun onStopListening(listener: Callback) { if (caller === listener) mic?.stop() }
    override fun onCancel(listener: Callback) { if (caller === listener) finish() }
    override fun onDestroy() { finish(); super.onDestroy() }

    @android.annotation.TargetApi(33)
    override fun onCheckRecognitionSupport(intent: Intent, callback: SupportCallback) {
        unsupported(intent)?.let { return callback.onError(it) }
        callback.onSupportResult(RecognitionSupport.Builder().setInstalledOnDeviceLanguages(listOf("pl-PL")).build())
    }
}
