package pl.dan.lite

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.*
import android.widget.LinearLayout.LayoutParams
import java.util.Locale

class SettingsActivity : Activity() {
    private val pl = Locale.forLanguageTag("pl")
    private val wide get() = resources.configuration.screenWidthDp >= 630
    private val short get() = resources.configuration.screenHeightDp <= 510
    private val voices by lazy { speakers().sortedBy { listOf("Joniu", "Tomasz", "Laura", "Lily").indexOf(it) } }
    private var page = 0
    private var draft = Settings()
    private val voice get() = draft.speech
    private val tabs = listOf("Głos", "Dyktowanie", "Zaawansowane")
    private lateinit var pages: LinearLayout
    private lateinit var panels: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var footer: LinearLayout
    private lateinit var sample: Button
    private lateinit var result: TextView
    private var preview: Turn? = null
    private var playback: Playback? = null
    private val example = "Za dwieście metrów skręć w prawo."

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = state?.getInt("page") ?: 0
        draft = state?.getSerializable("settings") as? Settings
            ?: Settings.read(this).copy(speaker = preferredSpeaker())
        val root = screenRoot(if (wide && !short) 22 else 12)
        val width = if (resources.configuration.screenWidthDp >= 1200) dp(1140) else -1
        val header = strip()
        val available = resources.configuration.screenWidthDp
        val inline = available >= 580 && resources.configuration.fontScale <= 1.25f
        val back = action("", Color.TRANSPARENT) { finish() }.apply {
            contentDescription = "Anuluj"
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.back, 0, 0, 0)
        }
        header.addView(back, LayoutParams(dp(48), dp(48)))
        if (available >= 810 || (!inline && available >= 360))
            header.add(caption("Ustawienia", if (wide) 22 else 18, white, true), 1f)
        else header.add(Space(this), 1f)
        pages = strip().apply { background = shape(slate, 12) }
        tabs.forEachIndexed { index, label ->
            val tab = action(label) { if (index != page) { page = index; showPage() } }
            tab.textSize = if (wide) 15f else 13f
            tab.setPadding(dp(3), dp(6), dp(3), dp(6))
            pages.add(tab, if (index == 2) 1.4f else if (index == 1) 1.1f else .75f)
        }
        if (inline) {
            header.addView(pages, LayoutParams(dp(if (available >= 990) 448 else 330), -2))
            header.add(Space(this), 1f)
        }
        header.add(action("Domyślne", Color.TRANSPARENT, quiet) { draft = Settings(); showPage() }.apply {
            textSize = 14f
            setPadding(dp(6), dp(4), dp(6), dp(4))
        })
        header.add(action("Zapisz", amber, dark) { draft.save(this); finish() }.apply {
            if (available >= 810) minWidth = dp(108)
        }, gap = if (wide) 14 else 4)
        root.addView(header, LayoutParams(width, -2))
        if (!inline) root.addView(pages, LayoutParams(width, -2).apply { topMargin = dp(8) })

        panels = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        scroll = ScrollView(this).apply {
            isFillViewport = wide
            addView(FrameLayout(context).apply {
                addView(panels, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
            })
        }
        root.addView(scroll, LayoutParams(width, 0, 1f).apply {
            topMargin = dp(if (short) 6 else 10)
            bottomMargin = dp(if (short) 4 else 8)
        })
        footer = strip().apply {
            background = shape(slate, 12)
            val padding = if (short) 0 else dp(4)
            setPadding(padding, padding, dp(10), padding)
        }
        sample = action("Odsłuchaj", lineColor) { if (preview == null) listen() else stopPreview() }
        sample.compoundDrawablePadding = dp(8)
        footer.add(sample)
        result = caption("", if (wide) 15 else 13, quiet)
        footer.add(result, 1f, gap = if (wide) 18 else 10)
        root.addView(footer, LayoutParams(width, -2))
        setContentView(root)
        showPage()
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putInt("page", page)
        out.putSerializable("settings", draft)
        super.onSaveInstanceState(out)
    }

    private fun panel(name: String, build: SettingsPanel.() -> Unit) {
        val box = SettingsPanel(this, name, short, short && page == 0).apply(build)
        val params = if (wide) LayoutParams(0, -1, 1f) else LayoutParams(-1, -2)
        if (panels.childCount > 0) {
            if (wide) params.marginStart = dp(16) else params.topMargin = dp(10)
        }
        panels.addView(box, params)
    }

    private fun showPage(keepPosition: Boolean = false) {
        stopPreview()
        tabs.indices.forEach { index ->
            val tab = pages.getChildAt(index) as Button
            tab.isSelected = index == page
            if (tab.isSelected) tab.tint(lineColor, amber) else tab.tint(Color.TRANSPARENT, quiet)
        }
        footer.visibility = if (page == 1) View.GONE else View.VISIBLE
        panels.removeAllViews()
        when (page) {
            0 -> output()
            1 -> input()
            else -> advanced()
        }
        if (!keepPosition) scroll.scrollTo(0, 0)
    }

    private fun setSpeech(value: Synthesis) {
        draft = draft.copy(speech = value)
        stopPreview()
    }

    private fun tenths(n: Int) = String.format(pl, "%.1f", n / 10.0)
    private fun hundredths(n: Int) = String.format(pl, "%.2f", n / 100.0)
    private fun seconds(ms: Int) = String.format(pl, "%.1f s", ms / 1000.0)

    private fun output() {
        panel("Lektor") {
            choices("", draft.speaker, voices.map { it to it }) {
                draft = draft.copy(speaker = it)
                stopPreview()
            }
            slider("Tempo mowy", "Efekt zależy od głosu i treści zdania", 50..150 step 5,
                voice.speed, { hundredths(it) + "×" }) { setSpeech(voice.copy(speed = it)) }
            slider("Głośność głosu", "Bez zmiany głośności systemu", 10..120 step 5,
                voice.volume, { "$it%" }) { setSpeech(voice.copy(volume = it)) }
        }
        panel("Synteza · OmniVoice") {
            val selectPreset = choices("", voice.steps, listOf(12 to "Szybko · 12", 16 to "Standard · 16", 32 to "Dokładnie · 32")) {
                setSpeech(voice.copy(steps = it))
                showPage(true)
            }
            slider("Kroki syntezy", "Mniej kroków skraca czas oczekiwania", 4..64, voice.steps, Int::toString) {
                selectPreset(it)
                setSpeech(voice.copy(steps = it))
            }
            toggle("Ogranicz szum", "Dotyczy głosu lektora, nie mikrofonu", voice.denoise) {
                setSpeech(voice.copy(denoise = it))
            }
            toggle("Obróbka dźwięku", "Łagodzi początek i koniec, skraca długie cisze", voice.postprocess) {
                setSpeech(voice.copy(postprocess = it))
            }
        }
    }

    private fun input() {
        panel("Rozpoznawanie · Parakeet") {
            choices("Mikrofon", draft.speechMic, listOf(true to "Do mowy", false to "Zwykły")) {
                draft = draft.copy(speechMic = it)
            }
            choices("Wątki procesora", draft.threads, listOf(1 to "1", 2 to "2", 4 to "4")) {
                draft = draft.copy(threads = it)
            }
            toggle("Tekst na żywo", "Pokazuj słowa przed końcem dyktowania", draft.liveText) {
                draft = draft.copy(liveText = it)
                showPage(true)
            }
            if (draft.liveText) slider("Odstęp między odczytami", "", 150..1000 step 50,
                draft.intervalMs, { "$it ms" }) { draft = draft.copy(intervalMs = it) }
        }
        panel("Koniec dyktowania") {
            choices("", draft.automatic, listOf(false to "Ręcznie", true to "Po ciszy")) {
                draft = draft.copy(automatic = it)
                showPage(true)
            }
            if (draft.automatic) {
                slider("Długość ciszy", "", 300..3000 step 100,
                    draft.pauseMs, ::seconds) { draft = draft.copy(pauseMs = it) }
            } else {
                add(caption("Naciśnij „Zatrzymaj”, żeby zakończyć. Poniższe progi dotyczą trybu „Po ciszy” i aplikacji zewnętrznych.", 14, quiet), top = 14)
            }
            slider("Próg mowy", "W hałasie przesuń w prawo. Przy cichej mowie w lewo.",
                -60..-20, draft.thresholdDb, { "$it dBFS" }) { draft = draft.copy(thresholdDb = it) }
            slider("Minimalny czas mowy", "", 100..1000 step 50,
                draft.minimumMs, { "$it ms" }) { draft = draft.copy(minimumMs = it) }
        }
    }

    private fun advanced() {
        panel("OmniVoice · dekodowanie") {
            slider("Siła prowadzenia (CFG)", "Wpływ tekstu i próbki lektora na brzmienie",
                0..40, voice.guidance, ::tenths) { setSpeech(voice.copy(guidance = it)) }
            slider("Rozkład kroków", "Niższa wartość wzmacnia początkowe etapy syntezy",
                1..100, voice.shift, ::hundredths) { setSpeech(voice.copy(shift = it)) }
            slider("Kara dla głębszych warstw", "Wyższa wartość opóźnia generowanie detali",
                0..100, voice.penalty, ::tenths) { setSpeech(voice.copy(penalty = it)) }
        }
        panel("OmniVoice · losowość") {
            slider("Temperatura pozycji", "Zmienność kolejności uzupełniania dźwięku",
                0..100, voice.positionTemp, ::tenths) { setSpeech(voice.copy(positionTemp = it)) }
            slider("Temperatura klas", "Przy zerze model wybiera najbardziej prawdopodobny dźwięk",
                0..100, voice.classTemp, ::hundredths) { setSpeech(voice.copy(classTemp = it)) }
            slider("Ziarno losowania", "Zmienia wariant, gdy jedna z temperatur jest dodatnia",
                0..99, voice.seed, Int::toString) { setSpeech(voice.copy(seed = it)) }
        }
    }

    private fun stopPreview(message: String = "„$example”") {
        preview?.close()
        preview = null
        playback?.close()
        playback = null
        sample.text = "Odsłuchaj"
        sample.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.play, 0, 0, 0)
        result.text = message
    }

    private fun listen() {
        val turn = Turn.claim() ?: return stopPreview("Silnik mowy jest zajęty.")
        preview = turn
        val selection = draft
        sample.text = "Zatrzymaj"
        sample.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.stop, 0, 0, 0)
        result.text = "Przygotowuję głos · ${selection.speaker}"
        val start = SystemClock.elapsedRealtime()
        speechWorker.execute {
            if (!turn.active) return@execute
            val clip = try {
                Reading(applicationContext, turn, example, selection.speaker, preview = selection.speech).render()
            } catch (_: Exception) { null }
            runOnUiThread {
                if (preview !== turn) return@runOnUiThread
                if (clip == null) return@runOnUiThread stopPreview("Nie udało się przygotować próbki.")
                val sound = Playback(this, clip.pcm) { if (preview === turn) stopPreview() }
                playback = sound
                try {
                    if (!sound.play()) return@runOnUiThread stopPreview("Dźwięk jest teraz zajęty.")
                } catch (_: Exception) {
                    return@runOnUiThread stopPreview("Nie udało się odtworzyć próbki.")
                }
                val ready = seconds((SystemClock.elapsedRealtime() - start).toInt())
                val length = seconds(clip.frames / 24)
                val report = "Start po $ready   ·   Odtwarzanie $length"
                result.text = report
                fun finish() {
                    if (preview !== turn) return
                    val playing = try { sound.progress() != null } catch (_: Exception) {
                        return stopPreview("Odtwarzanie zostało przerwane.")
                    }
                    if (playing) sample.postDelayed(::finish, 80) else stopPreview(report)
                }
                finish()
            }
        }
    }

    override fun onStop() {
        stopPreview()
        super.onStop()
    }
}
