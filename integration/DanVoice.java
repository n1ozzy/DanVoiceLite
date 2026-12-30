package pl.dan.client;

import android.content.*;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.*;
import android.speech.*;
import android.speech.tts.*;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

/**
 * Optional host-side adapter. Call on the main thread. Replace the displayed text
 * on each callback. The boolean marks a final result. Close when leaving the screen.
 */
public final class DanVoice implements AutoCloseable {
    private static final String APP = "pl.dan.lite";
    private static final ComponentName MIC = new ComponentName(APP, APP + ".DictationService");
    private final Context context;
    private final AudioManager audio;
    private final BiConsumer<String, Boolean> display;
    private final IntConsumer error;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private SpeechRecognizer stt;
    private ServiceConnection link;
    private AudioFocusRequest focus;
    private int turn;

    public DanVoice(Context host, BiConsumer<String, Boolean> display, IntConsumer error) {
        this.context = host.getApplicationContext();
        this.audio = context.getSystemService(AudioManager.class);
        this.display = display;
        this.error = error;
    }

    public void speak(String text, String speaker) {
        speak(text, speaker, AudioAttributes.USAGE_MEDIA);
    }

    /** Use navigation guidance or assistant for a car. The two-argument call keeps the host's default policy. */
    public void speak(String text, String speaker, int usage) {
        stop();
        int id = turn;
        if ((usage != AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                && usage != AudioAttributes.USAGE_ASSISTANT && usage != AudioAttributes.USAGE_MEDIA)
                || text == null || text.trim().isEmpty() || text.length() > TextToSpeech.getMaxSpeechInputLength()) {
            fail(id, TextToSpeech.ERROR_INVALID_REQUEST);
            return;
        }
        Intent service = new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(APP);
        if (context.getPackageManager().resolveService(service, 0) == null) {
            fail(id, TextToSpeech.ERROR_SERVICE);
            return;
        }
        tts = new TextToSpeech(context, status -> ui.post(() -> {
            if (id != turn) return;
            Set<Voice> voices = status == TextToSpeech.SUCCESS ? tts.getVoices() : null;
            Voice selected = null;
            if (voices != null) for (Voice v : voices) {
                if (!v.isNetworkConnectionRequired() && v.getName().equals(speaker)) selected = v;
            }
            if (selected == null || tts.setVoice(selected) != TextToSpeech.SUCCESS) {
                fail(id, voices == null ? TextToSpeech.ERROR_SERVICE : TextToSpeech.ERROR_INVALID_REQUEST);
                return;
            }
            AudioAttributes attributes = new AudioAttributes.Builder().setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            if (usage != AudioAttributes.USAGE_MEDIA && tts.setAudioAttributes(attributes) != TextToSpeech.SUCCESS) {
                fail(id, TextToSpeech.ERROR_OUTPUT);
                return;
            }
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                public void onStart(String key) {
                    if (usage != AudioAttributes.USAGE_MEDIA) ui.post(() -> requestFocus(id, attributes));
                }
                public void onRangeStart(String key, int start, int end, int frame) {
                    ui.post(() -> { if (id == turn) display.accept(text.substring(0, end), false); });
                }
                public void onDone(String key) { ui.post(() -> complete(id, text)); }
                public void onStop(String key, boolean interrupted) { ui.post(() -> fail(id, TextToSpeech.STOPPED)); }
                public void onError(String key) { onError(key, TextToSpeech.ERROR); }
                public void onError(String key, int code) { ui.post(() -> fail(id, code)); }
            });
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, String.valueOf(id)) != TextToSpeech.SUCCESS)
                fail(id, TextToSpeech.ERROR_SERVICE);
        }), APP);
    }

    private void requestFocus(int id, AudioAttributes attributes) {
        if (id != turn || focus != null) return;
        int gain = attributes.getUsage() == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
            ? AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK : AudioManager.AUDIOFOCUS_GAIN_TRANSIENT;
        focus = new AudioFocusRequest.Builder(gain).setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(change -> {
                if (change < 0) fail(id, TextToSpeech.STOPPED);
            }, ui).build();
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            fail(id, TextToSpeech.ERROR_OUTPUT);
    }

    public void listen() {
        stop();
        int id = turn;
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail(id, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
            return;
        }
        // A direct bind makes the caller visible for the system permission check
        // on Android Automotive 13. Only SpeechRecognizer opens a session.
        Intent service = new Intent(RecognitionService.SERVICE_INTERFACE).setComponent(MIC);
        link = new ServiceConnection() {
            public void onServiceConnected(ComponentName name, IBinder binder) {
                if (id != turn) return;
                try { startRecognition(id); }
                catch (SecurityException denied) { fail(id, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS); }
            }
            public void onServiceDisconnected(ComponentName name) { fail(id, SpeechRecognizer.ERROR_SERVER); }
            public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }
            public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
        };
        // Android requires unbinding even after a failed or denied bind.
        try {
            if (context.bindService(service, link, Context.BIND_AUTO_CREATE)) return;
        } catch (SecurityException denied) {
            fail(id, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
            return;
        }
        fail(id, SpeechRecognizer.ERROR_CLIENT);
    }

    private void startRecognition(int id) {
        stt = SpeechRecognizer.createSpeechRecognizer(context, MIC);
        stt.setRecognitionListener(new RecognitionListener() {
            public void onReadyForSpeech(Bundle b) { if (id == turn) display.accept("", false); }
            public void onBeginningOfSpeech() {}
            public void onRmsChanged(float db) {}
            public void onBufferReceived(byte[] bytes) {}
            public void onEndOfSpeech() {}
            public void onEvent(int type, Bundle b) {}
            public void onError(int code) { fail(id, code); }
            public void onPartialResults(Bundle b) { result(b, false); }
            public void onResults(Bundle b) { result(b, true); }
            private void result(Bundle b, boolean done) {
                if (id != turn) return;
                List<String> words = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (words == null || words.isEmpty()) {
                    if (done) fail(id, SpeechRecognizer.ERROR_NO_MATCH);
                } else if (done) complete(id, words.get(0));
                else display.accept(words.get(0), false);
            }
        });
        stt.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pl-PL")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true));
    }

    public void finishListening() {
        if (stt != null) stt.stopListening();
        else if (link != null) stop(); // Button released before the mic service connected.
    }
    private void complete(int id, String text) {
        if (id == turn) { stop(); display.accept(text, true); }
    }
    private void fail(int id, int code) {
        if (id == turn) { stop(); error.accept(code); }
    }
    public void stop() {
        turn++;
        if (stt != null) { stt.destroy(); stt = null; }
        if (link != null) { context.unbindService(link); link = null; }
        if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        if (focus != null) {
            audio.abandonAudioFocusRequest(focus);
            focus = null;
        }
    }
    public void close() { stop(); }
}
