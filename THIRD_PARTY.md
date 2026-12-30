# Model and runtime credits

The bundled speech weights have their own licensing terms. A public download does not grant unrestricted commercial rights.

| Component | Origin and changes | License |
| --- | --- | --- |
| OmniVoice pretrained weights | [Xiaomi / k2-fsa OmniVoice](https://huggingface.co/k2-fsa/OmniVoice#license), [Serveurperso GGUF conversion](https://huggingface.co/Serveurperso/OmniVoice-GGUF#license). Lite uses the Q8_0 base weights. | [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/) · noncommercial use |
| Audio codec | [Higgs Audio v2 tokenizer](https://huggingface.co/bosonai/higgs-audio-v2-tokenizer). Lite packages decoder weights from the GGUF codec and uses pre-encoded reference tokens. | [Apache 2.0](licenses/Apache-2.0.txt) |
| Parakeet TDT 0.6B v3 | [NVIDIA Parakeet](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3). The app uses INT8 graphs converted to ORT for local recognition. | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| OmniVoice reference implementation | [k2-fsa/OmniVoice](https://github.com/k2-fsa/OmniVoice) | [Apache 2.0](licenses/Apache-2.0.txt) |
| CPU implementation | [omnivoice.cpp](https://github.com/ServeurpersoCom/omnivoice.cpp/tree/c86095415d1b5d7983f8892799e0992a9dbce5e9) with [Android adaptations](native/android.patch) | [MIT](licenses/omnivoice.cpp-MIT.txt) |
| GGML | [ServeurpersoCom GGML](https://github.com/ServeurpersoCom/ggml/tree/9b044a1dabb929ba14444fab3fdff5ddebe067ee) | [MIT](licenses/ggml-MIT.txt) |
| Speech recognition runtime | [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx/tree/v2.0.4) with [NeMo adaptations](native/parakeet.patch) | [Apache 2.0](licenses/Apache-2.0.txt) |
| ONNX Runtime | [Microsoft ONNX Runtime](https://github.com/microsoft/onnxruntime) | [MIT](licenses/onnxruntime-MIT.txt) |
| Python bridge | [Chaquopy](https://github.com/chaquo/chaquopy) | [MIT](licenses/chaquopy-MIT.txt) |

The four speaker prompts are application data. The model licenses above do not establish rights to use other people's voices or to imply endorsement. The standalone Android build does not use a network speech service.
