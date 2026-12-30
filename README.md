# DAN Voice Lite

## Download 0.6

| What you want to do | Download |
| --- | --- |
| Install the standalone app | [Android ARM64 APK](https://github.com/n1ozzy/DanVoiceLite/releases/download/v0.6/DAN-Voice-Lite.apk) |
| Give the app to a car integrator | [APK, Polish setup guide and Java adapter in one ZIP](https://github.com/n1ozzy/DanVoiceLite/releases/download/v0.6/DAN-Voice-Lite-0.6.zip) |
| Build on a different computer | [Complete Android project with models, libraries and engine sources](https://github.com/n1ozzy/DanVoiceLite/releases/download/v0.6/Voice-Lite-0.6-project.zip) |

Use the complete project ZIP for a fresh machine. GitHub's automatic source archives omit the large model files. The [four voice references](local/assets/voices) and [speech settings](local/assets/speech.json) are tracked in this repository. Each speaker uses an encoded OmniVoice prompt (`.rvq`) and a transcript (`.txt`). No desktop DAN install, original WAV library or ElevenLabs account is needed to build or run the bundled voices.

**Model terms.** The bundled [OmniVoice weights](https://huggingface.co/Serveurperso/OmniVoice-GGUF#license) are licensed for noncommercial use under CC BY-NC 4.0. See [model and runtime credits](THIRD_PARTY.md).

The APK is a development build signed with the Android debug certificate. It was exercised on Android Automotive 13 and Android 15 emulators. Check microphone access, speaker routing and time to first audio on the actual head unit. Installation leaves the factory assistant unchanged.

## What runs on the device

One offline APK for ARM64 Android 8+ (API 26–35 targeted). The screen edits or dictates text and reads it in a selected voice. The same worker serves Android `TextToSpeech` and `SpeechRecognizer` clients. No network permission, server, translator, chat model or background microphone.

* `Microphone.kt` captures mono PCM at 16 kHz. Parakeet TDT runs through Sherpa's NeMo transducer. Capture begins while the model warms up. Each partial uses a recent window with overlapping context and aligns repeated words by timestamp. The next update waits for the selected interval or 1.5 times the previous decode time, whichever is longer, up to 8 seconds. Stop drains the pending device buffer. The final pass can correct the entire utterance up to 30 seconds. On longer input it revisits the tail. On devices with at most 2 GiB RAM, ONNX Runtime releases scratch space between passes.
* `Reading` uses DAN's text spans, phrase boundaries, normalization and one pre-encoded reference per voice (Joniu, Tomasz, Laura and Lily). OmniVoice renders 24 kHz mono PCM. The CPU engine refreshes the prefix every eight steps. At zero guidance it skips the unconditional pass. The queue holds the current clip and up to two upcoming clips. A fresh opening estimates the next clip's wait from its own render time. A cached opening waits for the next clip because a cache hit cannot predict a fresh render. Long messages can still have gaps.
* `FlowText` uses the timing of recent recognized words during dictation. During playback the display follows the audio presentation clock, falling back to the advancing playback head. OmniVoice returns no word timings. `SpeechTiming` estimates them from active PCM frames and the spoken length of expanded words and numbers. It holds the cursor during pauses without editing the sound. `SpeechEngine` reports the corresponding original UTF-16 ranges for system playback. The microphone and player share one cancellable turn.

The app reads the two models from uncompressed APK assets. The ONNX Runtime graphs contain Parakeet INT8 weights. The OmniVoice Q8 codec only needs the decoder because the references are already encoded. The baseline and dot-product libraries are two CPU builds of the same engine.

## Speech settings

The gear opens the native settings screen. Output, dictation and advanced synthesis share one draft. Preview sends a fixed Polish sentence through the local engine using the draft and bypasses the replay cache. It reports the time to submit playback and the duration of the PCM. Save applies the draft to the next request. Defaults only changes the draft. Back discards edits. The main screen still offers one-tap speaker selection.

* [OmniVoice generation parameters](https://github.com/k2-fsa/OmniVoice/blob/master/docs/generation-parameters.md) define 32 steps by default and 16 for faster synthesis. Lite defaults to 16. The 12-step quick option trades some articulation quality for shorter waits. Saved settings survive updates. One step count applies to all rows. The [official demo](https://github.com/k2-fsa/OmniVoice/blob/master/omnivoice/cli/demo.py) provides the ranges for speed (0.50–1.50×), steps (4–64) and guidance (0–4, default 2).
* Speed scales the estimated acoustic token count before synthesis. The fixed duration override stays unset. Articulation and phrasing can both change. The requested factor is approximate and total clip duration includes pauses. The separate postprocessing switch controls silence handling, normalization and fades. Denoising and postprocessing start enabled. The cache key includes all synthesis parameters.
* The advanced tab exposes the pinned [native generation parameters](https://github.com/ServeurpersoCom/omnivoice.cpp/blob/c86095415d1b5d7983f8892799e0992a9dbce5e9/src/omnivoice.h). Initial shift, layer penalty, position temperature, class temperature and seed are 0.1, 5, 5, 0 and 42. Slider limits are UI choices. Relative volume (10–120%) uses the existing peak-limited speech gain. It never writes to the system mixer.
* [Parakeet TDT v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) receives mono 16 kHz audio. The screen starts with live text and manual stop. Automatic stop uses the configurable silence interval (0.3–3 s), speech threshold in dBFS and minimum voiced time. These gates control the endpoint only. Capture ignores initial digital noise below approximately −72 dBFS and retains up to 300 ms of pre-roll. Once speech begins the audio passes through continuously. The partial update interval limits how often another decode may start. Final-only mode skips short intermediate passes. The one, two or four inference threads only affect recognition. [Android capture mode](https://developer.android.com/reference/android/media/MediaRecorder.AudioSource) selects voice recognition or the normal microphone.
* For external clients, [Android's speech rate](https://developer.android.com/reference/android/speech/tts/SynthesisRequest#getSpeechRate()) multiplies the saved speed, with a combined limit of 0.5–2×. [RecognizerIntent](https://developer.android.com/reference/android/speech/RecognizerIntent) controls partial results and can override the silence interval. Without an override, automatic mode uses the saved interval. Manual mode keeps the service's 1.1 second fallback because external clients do not have the app's Stop button.

The microphone buffer, displayed words and synthesized replay cache stay in memory. Rotation transfers the draft to the new screen in memory only. Closing the process discards it. There is no transcript or recording history. A calling app receives the requested results and controls its own storage.

## Use from another Android app

Copy [DanVoice.java](integration/DanVoice.java) into the host's `app/src/main/java/pl/dan/client/`. To upgrade from 0.5, replace the adapter and rebuild the host as well. Installing the APK alone leaves the old client code in place. Declare visibility and add the microphone permission only if using recognition.

```xml
<queries><package android:name="pl.dan.lite"/></queries>
<uses-permission android:name="android.permission.RECORD_AUDIO"/>
```

Install both apps in the same Android user profile. Accept microphone access in each before listening. Call from the main thread in a visible activity.

```java
DanVoice voice = new DanVoice(this, (text, done) -> caption.setText(text), this::showVoiceError);
voice.speak("Za dwieście metrów skręć w prawo.", "Joniu");
```

Call `listen()` separately. Empty partial text marks microphone readiness. Replace the whole caption on each update. A final result can correct earlier words. `finishListening()` requests the final text. `stop()` cancels either direction. Call `close()` on leaving the screen. Positive errors are Android recognition codes and negative errors are synthesis codes. Do not send longer input than `TextToSpeech.getMaxSpeechInputLength()` per system request.

The adapter targets `pl.dan.lite` explicitly. It does not change the default assistant. The car's software must be able to call Android speech services.

The optional third argument to `speak` accepts `AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` or `AudioAttributes.USAGE_ASSISTANT`. The client requests transient focus as playback starts, allowing ducking for [navigation guidance](https://developer.android.com/training/cars/apps/navigation#provide-audio-guidance). The two-argument overload leaves audio focus with the host. The head unit owns [routing and mixing](https://source.android.com/docs/automotive/audio/audio-focus). The service starts the callback after the first clip is ready. Test cold and warm starts on the target unit before scheduling time-sensitive prompts. Call `stop()` for superseded instructions. Replaying a cached phrase does not measure new synthesis.

## Build from a clone or the complete project ZIP

For Git, run `git clone https://github.com/n1ozzy/DanVoiceLite.git` and enter `DanVoiceLite`. On the first Gradle sync or build, the build script downloads the 1.2 GB project archive from this repository's release, checks its SHA-256 digest and restores missing model, native library and engine source directories. It leaves existing directories and tracked speaker prompts alone. A full ZIP already has those inputs. An offline Gradle invocation skips the download.

Open the directory containing `gradlew` and `settings.gradle.kts`. Use JDK 17, Android SDK 35, build tools 35.0.0, NDK 27.2.12479018, CMake 3.22.1 and Python 3.12. Set `ANDROID_HOME` to the SDK directory or select the SDK in Android Studio. Gradle may need the network for its first dependency download. The app itself works offline.

```sh
./gradlew assembleDebug
```

The debug APK is written to `build/outputs/apk/debug/DanVoiceLite-debug.apk`. A different computer normally uses its own debug key. Use a separate test device or the original signing certificate for an in-place update. Never put signing keys in this repository.

The complete archive includes the matching native libraries in `local/libs/arm64-v8a`, the prepared model data in `local/assets/models` and the CMake inputs in `local/omni`. The conversion steps below are only for changing those inputs.

## Rebuild native components and sign a release

Install Ninja and set `BUILD` to an absolute private cache folder. Keep personal configuration and additional voice material outside Git.

With the prepared `local/` directory, run `./build-fast.sh` after native changes, then `./gradlew assembleRelease`. Before signing, align native libraries to 16 KiB and uncompressed model data to 64 bytes. Preserve alignment when signing. Use the existing installation's certificate for in-place updates.

```sh
export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
out=build/outputs/apk/release
zipalign -f -P 16 64 "$out/DanVoiceLite-release-unsigned.apk" "$BUILD/aligned-lite.apk"
apksigner sign --alignment-preserved true --ks "$KEYSTORE" --out "$out/DanVoiceLite.apk" "$BUILD/aligned-lite.apk"
apksigner verify "$out/DanVoiceLite.apk"
zipalign -c -P 16 64 "$out/DanVoiceLite.apk"
```

Only refresh the private inputs when needed.

1. Place the [pinned OmniVoice CPU source](https://github.com/ServeurpersoCom/omnivoice.cpp/tree/c86095415d1b5d7983f8892799e0992a9dbce5e9) including GGML in `local/omni`. Put `omnivoice-base-Q8_0.gguf` in `local/assets/models/`. Build `native/export-decoder.cpp` against its host ggml-base and run it with the original codec and a separate output `local/assets/models/omnivoice-tokenizer-Q8_0.gguf`.
2. Run `python3 import-dan.py "$DAN_SOURCE" "$DAN_CONFIG"` and `PYTHONPATH="$DAN_SOURCE" python3 prepare-voices.py "$OMNI_ROOT" "$DAN_CONFIG"` in DAN's voice environment. The importer targets DAN revision `5cb1fb39` and reads the local voice profile. The launcher uses the original DAN wordmark from `dan/panel_pair/assets/dan-logo.png`.
3. For the one-time Parakeet build, use CMake 3.31.10 and Python onnxruntime 1.28.0. Run `native/build-parakeet.sh "$PARAKEET_INPUT"` where the input directory contains the three original `*.int8.onnx` graphs, `encoder.int8.weights` and `tokens.txt`. Keep source weights outside the asset folder. The script builds a dedicated NeMo entry point and packages only the three mapped graphs and tokens.
