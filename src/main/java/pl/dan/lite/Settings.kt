package pl.dan.lite

import android.content.Context
import android.content.SharedPreferences
import java.io.Serializable

internal val Context.preferences: SharedPreferences
    get() = getSharedPreferences("speech", Context.MODE_PRIVATE)

// Keep slider values integral. Divide by the indicated scale once at the native boundary.
// Waveform settings are also the key for the in-memory replay cache.
internal data class Synthesis(
    val steps: Int = 16, val speed: Int = 100, val volume: Int = 100,
    val denoise: Boolean = true, val postprocess: Boolean = true,
    val guidance: Int = 20, val shift: Int = 10, val penalty: Int = 50,
    val positionTemp: Int = 50, val classTemp: Int = 0, val seed: Int = 42
) : Serializable

internal data class Settings(
    val speech: Synthesis = Synthesis(),
    val speaker: String = "Joniu",
    val automatic: Boolean = false,
    val pauseMs: Int = 1000,
    val thresholdDb: Int = -41,
    val minimumMs: Int = 300,
    val liveText: Boolean = true,
    val intervalMs: Int = 250,
    val threads: Int = 4,
    val speechMic: Boolean = true
) : Serializable {
    val silenceMs get() = if (automatic) pauseMs else 0

    fun save(context: Context) {
        context.preferences.edit().putString("speaker", speaker)
            .putInt("steps", speech.steps).putInt("speed", speech.speed).putInt("volume", speech.volume)
            .putBoolean("denoise", speech.denoise).putBoolean("postprocess", speech.postprocess)
            .putInt("guidance", speech.guidance).putInt("shift", speech.shift)
            .putInt("penalty", speech.penalty).putInt("positionTemp", speech.positionTemp)
            .putInt("classTemp", speech.classTemp).putInt("seed", speech.seed)
            .putInt("silenceMs", silenceMs).putInt("pauseMs", pauseMs)
            .putInt("thresholdDb", thresholdDb).putInt("minimumMs", minimumMs)
            .putBoolean("liveText", liveText).putInt("intervalMs", intervalMs)
            .putInt("threads", threads).putBoolean("speechMic", speechMic).apply()
    }

    companion object {
        fun read(context: Context): Settings {
            val saved = context.preferences.all
            val defaults = Settings()
            val d = defaults.speech
            fun number(key: String, allowed: IntProgression, fallback: Int) =
                (saved[key] as? Int)?.takeIf { it in allowed } ?: fallback
            fun flag(key: String, fallback: Boolean) = saved[key] as? Boolean ?: fallback
            // Version 0.3 used 0 for manual stop and 1000 or 2000 for automatic stop.
            val silence = number("silenceMs", 300..3000 step 100, 0)
            return Settings(
                speech = Synthesis(
                    steps = number("steps", 4..64, d.steps),
                    speed = number("speed", 50..150 step 5, d.speed),
                    volume = number("volume", 10..120 step 5, d.volume),
                    denoise = flag("denoise", d.denoise),
                    postprocess = flag("postprocess", d.postprocess),
                    guidance = number("guidance", 0..40, d.guidance),
                    shift = number("shift", 1..100, d.shift),
                    penalty = number("penalty", 0..100, d.penalty),
                    positionTemp = number("positionTemp", 0..100, d.positionTemp),
                    classTemp = number("classTemp", 0..100, d.classTemp),
                    seed = number("seed", 0..99, d.seed)
                ),
                speaker = saved["speaker"] as? String ?: defaults.speaker,
                automatic = silence > 0,
                pauseMs = if (silence > 0) silence else number("pauseMs", 300..3000 step 100, defaults.pauseMs),
                thresholdDb = number("thresholdDb", -60..-20, defaults.thresholdDb),
                minimumMs = number("minimumMs", 100..1000 step 50, defaults.minimumMs),
                liveText = flag("liveText", defaults.liveText),
                intervalMs = number("intervalMs", 150..1000 step 50, defaults.intervalMs),
                threads = (saved["threads"] as? Int)?.takeIf { it == 1 || it == 2 || it == 4 } ?: defaults.threads,
                speechMic = flag("speechMic", defaults.speechMic)
            )
        }
    }
}
