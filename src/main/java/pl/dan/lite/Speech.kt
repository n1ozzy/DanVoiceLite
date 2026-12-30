package pl.dan.lite

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import com.chaquo.python.Python
import com.chaquo.python.PyObject
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

// The screen and both Android services share the same native engines.
internal val speechWorker = Executors.newSingleThreadExecutor()

// The UI and the system services can go into the background independently.
class SpeechApp : Application() {
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) speechWorker.execute {
            if (Turn.idle && (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || !roomForModel()))
                Engines.release()
        }
    }
}

internal class Turn private constructor(val id: Long) {
    companion object {
        private val serial = AtomicLong()
        private val current = AtomicReference<Turn?>()
        val idle get() = current.get() == null
        fun claim() = Turn(serial.incrementAndGet()).takeIf { current.compareAndSet(null, it) }
    }
    val active get() = current.get() === this
    @Volatile var rendering = false
    fun close() {
        if (current.compareAndSet(this, null) && rendering) OmniVoice.cancel(id)
    }
}

internal fun Context.speakers() = assets.list("voices").orEmpty()
    .filter { it.endsWith(".rvq") }.map { it.removeSuffix(".rvq") }

internal fun Context.preferredSpeaker() =
    (preferences.all["speaker"] as? String)
        ?.takeIf { it in speakers() } ?: "Joniu"

internal val rules: PyObject get() = Python.getInstance().getModule("voice_bridge")

// On the 2 GB Automotive image keeping both engines killed even the
// foreground app. Reserve the measured load peak above Android's low mark.
internal fun Context.roomForModel(listenerOnly: Boolean = false): Boolean {
    val manager = getSystemService(ActivityManager::class.java)
    val memory = ActivityManager.MemoryInfo()
    manager.getMemoryInfo(memory)
    if (memory.lowMemory) return false
    val available = memory.availMem - memory.threshold
    // On a small head unit the single mapped encoder can still warm up before
    // the first tap. Waiting for space for both models delayed the first words.
    if (listenerOnly) return assets.openFd("models/encoder.ort").use { available > it.length }
    return !manager.isLowRamDevice && available > 1280L * 1024 * 1024
}

// Worker only. Each entry point also works before the activity has ever opened.
internal object Engines {
    private var configured = false
    private var recognizer: Parakeet? = null
    private var voiceLoaded = false

    private fun releaseListener() {
        recognizer?.release()
        recognizer = null
    }

    private fun releaseVoice() {
        if (voiceLoaded) OmniVoice.release()
        voiceLoaded = false
    }

    fun release() {
        releaseListener()
        releaseVoice()
    }

    fun prepareVoice(context: Context) {
        if (recognizer != null && !context.roomForModel()) releaseListener()
        voiceLoaded = true
    }

    fun configure(context: Context) {
        if (configured) return
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        rules.callAttr("configure", context.speechConfig())
        configured = true
        // v0.1 copied both models to private storage. Both now run from the APK.
        val old = File(context.noBackupFilesDir, "models-v1")
        if (old.isDirectory) {
            for (name in listOf("omnivoice-base-Q8_0.gguf", "omnivoice-tokenizer-Q8_0.gguf",
                "encoder.int8.onnx", "encoder.int8.weights", "decoder.int8.onnx",
                "joiner.int8.onnx", "tokens.txt", "ort.config")) {
                File(old, name).delete()
                File(old, "$name.part").delete()
            }
            old.delete() // Only succeeds for an empty directory.
        }
    }

    fun listener(context: Context, threads: Int = Settings.read(context).threads): Parakeet {
        recognizer?.let { if (it.threads == threads) return it else releaseListener() }
        configure(context)
        if (voiceLoaded && !context.roomForModel()) releaseVoice()
        return Parakeet(context.applicationContext.assets, threads).also { recognizer = it }
    }

    fun warm(context: Context, turn: Turn? = null, ready: () -> Unit = {}) {
        speechWorker.execute {
            if (turn == null) {
                if (!Turn.idle || !context.roomForModel(listenerOnly = !voiceLoaded)) return@execute
            } else if (!turn.active) return@execute
            // A real request retries a failed warm-up and can report the error to the caller.
            try { listener(context) } catch (_: Exception) {}
            ready()
        }
    }
}

internal fun Context.speechConfig() = assets.open("speech.json").bufferedReader().use { it.readText() }
internal class Parakeet(private val assets: AssetManager, val threads: Int) {
    companion object { init { System.loadLibrary("parakeet") } }
    private class Result(val tokens: Array<String>, val timestamps: FloatArray)
    private external fun decode(assets: AssetManager, audio: FloatArray, threads: Int): Result
    external fun release()
    init { decode(assets, FloatArray(8000), threads) }

    fun transcribe(session: PyObject, samples: FloatArray, start: Int, final: Boolean): String {
        if (samples.isEmpty() || (!final && samples.size < 8000)) return ""
        // A short final tap may need padding to reach the minimum encoder window.
        val result = decode(assets, if (samples.size < 8000) samples.copyOf(8000) else samples, threads)
        return session.callAttr("text", result.tokens, result.timestamps, start, final).toString()
    }
}

// DAN source spans are Unicode code points. Android text offsets are UTF-16.
internal class Row(val speech: String, val start: Int, val length: Int, val spoken: FloatArray)
internal class Audio(val pcm: ByteArray, val renderMs: Long? = null)
internal class Clip(val audio: Audio, val row: Row, val last: Boolean) {
    val pcm get() = audio.pcm
    val frames get() = pcm.size / 2
    val timing = SpeechTiming(pcm, row)
}

internal class Reading(
    private val context: Context, val turn: Turn, private val text: String,
    val voice: String, rate: Int = 100, private val preview: Synthesis? = null
) {
    // Keep a single speed and quality for the entire message, including later rows.
    private val synthesis = (preview ?: Settings.read(context).speech).let {
        it.copy(speed = ((it.speed * rate + 50) / 100).coerceIn(50, 200))
    }
    private val offsets = IntArray(text.codePointCount(0, text.length) + 1).also {
        for (i in 1 until it.size)
            it[i] = it[i-1] + Character.charCount(text.codePointAt(it[i-1]))
    }
    fun offset(row: Row, shown: Int) = offsets[row.start + shown]

    private val rows by lazy {
        require(voice in context.speakers())
        Engines.configure(context)
        rules.callAttr("plan", text).asList().map {
            val f = it.asList()
            Row(f[0].toString(), f[1].toInt(), f[2].toInt(), f[3].toJava(FloatArray::class.java))
        }.also { require(it.isNotEmpty()) { "Nothing to read" } }
    }

    // Both clients pull from the same bounded queue. Never block the speech
    // worker while waiting for the next render or for Android to play audio.
    private val ready = ArrayDeque<CompletableFuture<Clip?>>()
    private var scheduled = 0

    private fun enqueue() {
        val index = scheduled++
        ready.addLast(CompletableFuture.supplyAsync({ render(index) }, speechWorker))
    }

    fun buffered(): CompletableFuture<Clip?> {
        // The first task also prepares the text on the worker. From then on
        // the plan is known, so a one-line request queues exactly one task.
        val opening = scheduled == 0
        if (opening || scheduled < rows.size) enqueue()
        val clip = ready.removeFirst()
        if (!opening) return clip
        return clip.thenCompose { first ->
            if (first == null || first.last || !turn.active) return@thenCompose clip
            repeat(minOf(2, rows.size - 1)) { enqueue() }
            // A replay gives no estimate of the next render. Wait for the
            // next clip in that case. Two cached clips are ready immediately.
            val next = ready.first()
            val renderMs = first.audio.renderMs ?: return@thenCompose next.thenApply { first }
            val playMs = first.frames / 24L
            val length = first.row.speech.length
            val nextLength = rows[1].speech.length
            val prebufferMs = (renderMs * nextLength - playMs * minOf(length, nextLength)) / length
            if (prebufferMs <= 0) return@thenCompose clip
            val deadline = CompletableFuture<Unit>()
            Handler(Looper.getMainLooper()).postDelayed({ deadline.complete(Unit) }, prebufferMs)
            CompletableFuture.anyOf(next, deadline).thenApply { first }
        }
    }

    fun render(index: Int = 0): Clip? {
        if (!turn.active) return null
        val row = rows[index]
        if (!turn.active) return null
        val audio = OmniVoice.synthesize(context, turn, voice, row.speech, synthesis, preview != null)
            ?: return null
        return Clip(audio, row, index == rows.lastIndex)
    }
}
internal object OmniVoice {
    init {
        // Keep the baseline ARM64 build for older head units.
        val accelerated = runCatching {
            val features = File("/proc/cpuinfo").useLines { rows -> rows.first { it.startsWith("Features") } }
            "asimddp" in features && "asimdhp" in features
        }.getOrDefault(false)
        if (!accelerated || runCatching { System.loadLibrary("voice_fast") }.isFailure)
            System.loadLibrary("voice")
    }
    private external fun render(id: Long, assets: AssetManager, input: ByteArray, prompt: ByteArray,
        codes: ByteArray, steps: Int, rate: Int, denoise: Boolean, guidance: Int,
        postprocess: Boolean, shift: Int, penalty: Int, positionTemp: Int, classTemp: Int,
        seed: Int, retry: Int): ByteArray?
    external fun cancel(id: Long)
    external fun release()

    private data class Key(val voice: String, val text: String, val synthesis: Synthesis)
    private val cache = LinkedHashMap<Key, ByteArray>(16, .75f, true)
    private val maxEntries by lazy { rules["RENDER_CACHE_ENTRIES"]!!.toInt() }
    private val maxBytes by lazy { rules["RENDER_CACHE_BYTES"]!!.toInt() }

    fun synthesize(context: Context, turn: Turn, voice: String, text: String, synthesis: Synthesis,
                   preview: Boolean = false): Audio? {
        val key = Key(voice, text, synthesis)
        // A preview measures actual rendering, even on a repeated sentence.
        if (!preview) cache[key]?.let { return Audio(it) }
        val start = System.nanoTime()
        Engines.prepareVoice(context)
        fun reference(ext: String) = context.assets.open("voices/$voice.$ext").use { it.readBytes() }
        val prompt = reference("txt")
        val codes = reference("rvq")
        turn.rendering = true
        try {
            for (retry in 0..rules["SILENT_CHUNK_RETRIES"]!!.toInt()) {
                if (!turn.active) return null
                val pcm = render(turn.id, context.assets, text.toByteArray(), prompt, codes,
                    synthesis.steps, synthesis.speed, synthesis.denoise, synthesis.guidance,
                    synthesis.postprocess, synthesis.shift, synthesis.penalty, synthesis.positionTemp,
                    synthesis.classTemp, synthesis.seed, retry) ?: return null
                if (!turn.active) return null
                val bytes = rules.callAttr("finish", pcm, synthesis.postprocess, synthesis.volume)
                    .toJava(ByteArray::class.java)
                if (bytes.isEmpty()) continue
                // Match DAN's bounded playback cache. No text or audio goes to disk.
                if (!preview && turn.active && bytes.size <= maxBytes) {
                    cache[key] = bytes
                    while (cache.size > maxEntries || cache.values.sumOf { it.size } > maxBytes)
                        cache.remove(cache.keys.first())
                }
                return Audio(bytes, (System.nanoTime() - start) / 1_000_000L)
            }
            error("Silent synthesis")
        } finally { turn.rendering = false }
    }
}
