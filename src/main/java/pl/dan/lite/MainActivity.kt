package pl.dan.lite

import android.Manifest.permission.RECORD_AUDIO
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.widget.LinearLayout.LayoutParams

class MainActivity : Activity() {
    private lateinit var field: FlowText
    private lateinit var status: TextView
    private lateinit var voiceButton: Button
    private lateinit var settings: ImageButton
    private lateinit var listen: Button
    private lateinit var read: Button
    private lateinit var stop: Button
    private val voices by lazy { speakers() }
    private var voice = "Joniu"
    private var turn: Turn? = null
    private var mic: Microphone? = null
    private var output: Playback? = null
    private fun screen() {
        val wide = resources.configuration.screenWidthDp >= 650
        val root = screenRoot()
        fun label(value: String, size: Int) = TextView(this).apply {
            text = value; textSize = size.toFloat(); setTextColor(white)
            gravity = Gravity.CENTER
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val size = if (wide) 25 else 18
        header.addView(label("DAN", size).apply { setTextColor(amber); typeface = Typeface.DEFAULT_BOLD })
        if (resources.configuration.screenWidthDp >= 370) header.addView(label("  Voice Lite", size))
        header.addView(Space(this), LayoutParams(0, 0, 1f))
        voiceButton = button("") {
            PopupMenu(this, voiceButton).apply {
                voices.forEach { menu.add(it) }
                setOnMenuItemClickListener {
                    pick(it.title.toString())
                    preferences.edit().putString("speaker", voice).apply()
                    true
                }
                show()
            }
        }
        header.addView(voiceButton, LayoutParams(dp(if (wide) 176 else 126), dp(50)))
        settings = ImageButton(this).apply {
            contentDescription = "Ustawienia"
            setImageResource(R.drawable.settings)
            background = shape(slate, 18)
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        header.addView(settings, LayoutParams(dp(50), dp(50)).apply { marginStart = dp(10) })
        root.addView(header, LayoutParams(-1, dp(68)))
        field = FlowText(this).apply {
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            gravity = Gravity.START or Gravity.TOP
            setTextColor(white); setHintTextColor(quiet)
            hint = "Wpisz tekst lub naciśnij „Dyktuj”"
            textSize = if (wide) 34f else 24f
            background = null
            setPadding(dp(6), dp(10), dp(6), dp(6))
            setHorizontallyScrolling(false)
            setSingleLine(false)
            inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        root.addView(field, LayoutParams(-1, 0, 1f))
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listen = button("Dyktuj") {
            if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) dictate()
            else requestPermissions(arrayOf(RECORD_AUDIO), 1)
        }
        read = button("Czytaj", true) { speak() }
        stop = button("Zatrzymaj", true) {
            val capture = mic
            if (capture == null) halt() else {
                status.text = "Kończę rozpoznawanie…"
                stop.text = "Anuluj"
                mic = null // A second tap can cancel a slow final decode.
                capture.stop()
            }
        }
        for (b in listOf(listen, read, stop)) {
            row.addView(b, LayoutParams(0, -1, 1f).apply { setMargins(dp(6), 0, dp(6), 0) })
        }
        root.addView(row, LayoutParams(if (wide) dp(596) else -1, dp(if (wide) 72 else 58)))
        status = label("", 15).apply { setTextColor(quiet) }
        root.addView(status, LayoutParams(-1, dp(44)))
        setContentView(root)
        root.requestFocus()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        screen()
        field.setText(lastNonConfigurationInstance as? String)
        idle()
        if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) Engines.warm(applicationContext)
    }

    // Rotation can hand the draft directly to the new screen in memory. Never serialize it.
    override fun onRetainNonConfigurationInstance(): Any = field.text.toString()

    override fun onResume() {
        super.onResume()
        pick(preferredSpeaker())
    }

    private fun pick(name: String?) {
        voice = voices.firstOrNull { it.equals(name, true) } ?: voice
        voiceButton.text = "$voice  ▾"
    }

    private fun idle(message: String = "Offline") {
        field.locked(false)
        field.hint = "Wpisz tekst lub naciśnij „Dyktuj”"
        stop.visibility = View.GONE
        for (b in listOf(listen, read, voiceButton, settings)) {
            b.visibility = View.VISIBLE; b.isEnabled = true
        }
        status.text = message
    }

    private fun begin(message: String): Turn? {
        val job = Turn.claim() ?: run { status.text = "Silnik mowy jest zajęty."; return null }
        turn = job
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
        field.locked(true)
        read.visibility = View.GONE; listen.visibility = View.GONE
        stop.text = "Zatrzymaj"
        stop.visibility = View.VISIBLE
        voiceButton.isEnabled = false
        settings.isEnabled = false
        status.text = message
        return job
    }

    private fun halt(message: String = "Offline") {
        turn?.close()
        turn = null
        mic?.stop()
        mic = null
        output?.close()
        output = null
        idle(message)
    }

    override fun onStop() {
        if (turn != null) halt()
        super.onStop()
    }

    private fun problem(job: Turn, message: String, error: Throwable) = runOnUiThread {
        if (job.active) {
            Log.e("VoiceLite", "$message (${error.javaClass.simpleName})")
            halt(if (error is java.io.IOException) "Sprawdź wolne miejsce w urządzeniu." else message)
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 1 || isFinishing || isDestroyed || turn != null) return
        if (results.firstOrNull() == PERMISSION_GRANTED) dictate()
        else status.text = "Zezwól na mikrofon w ustawieniach aplikacji."
    }

    private fun dictate() {
        val original = field.text.toString()
        val prefix = if (original.isEmpty() || original.last().isWhitespace()) original else "$original "
        val job = begin("Włączam mikrofon…") ?: return
        field.hint = ""
        val capture = Microphone(applicationContext, job)
        val options = capture.options
        mic = capture
        capture.start(silenceMs = options.silenceMs, update = { words, done, pace -> runOnUiThread {
            if (job.active) {
                field.revise(if (words.isEmpty()) original else prefix + words, if (options.liveText) pace else 0)
                if (done) halt(if (words.isEmpty()) "Nie rozpoznano mowy. Sprawdź mikrofon."
                    else "Możesz poprawić tekst lub go odczytać")
            }
        } }, fail = { problem(job, "Nie udało się rozpoznać mowy.", it) },
            ready = { runOnUiThread { if (job.active && mic === capture) status.text = "Słucham…" } })
    }

    private fun speak() {
        val text = field.text.toString()
        if (text.none(Char::isLetterOrDigit)) { status.text = "Najpierw wpisz lub podyktuj tekst."; return }
        val job = begin("Przygotowuję głos · $voice") ?: return
        field.move(0f)
        render(Reading(applicationContext, job, text, voice))
    }

    private fun render(reading: Reading) {
        status.text = "Przygotowuję głos · $voice"
        reading.buffered().whenComplete { clip, error ->
            runOnUiThread {
                if (!reading.turn.active) return@runOnUiThread
                if (error != null) problem(reading.turn, "Nie udało się odczytać tekstu.", error.cause ?: error)
                else if (clip == null) halt()
                else play(reading, clip)
            }
        }
    }

    private fun play(reading: Reading, clip: Clip) {
        val sound = Playback(this, clip.pcm) {
            if (reading.turn.active) halt("Czytanie przerwane")
        }
        output = sound
        try {
            if (!sound.play()) return halt("Dźwięk jest teraz zajęty.")
        } catch (e: Exception) {
            problem(reading.turn, "Błąd odtwarzania", e); return
        }
        status.text = "$voice czyta"
        val end = reading.offset(clip.row, clip.row.length).toFloat()
        fun tick() {
            if (!reading.turn.active) return
            val progress = try { sound.progress() } catch (e: Exception) {
                problem(reading.turn, "Odtwarzanie zostało przerwane.", e); return
            }
            if (progress == null) {
                sound.close()
                output = null
                field.move(end)
                if (clip.last) halt() else render(reading)
            } else {
                val position = clip.timing.position(progress)
                val index = position.toInt().coerceAtMost(clip.row.length - 1)
                val start = reading.offset(clip.row, index)
                field.move(start + (reading.offset(clip.row, index + 1) - start) * (position - index))
                field.postOnAnimation(::tick)
            }
        }
        tick()
    }
}
