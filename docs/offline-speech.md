# Offline speech: Vosk now, Sherpa-ONNX KWS seam

On-device logs showed the platform recogniser mangling "Aegis" in
Spanish and failing bursts with errors 7 (no match) and 11 (server
disconnected). AEGIS therefore moves speech on-device with open
source, instead of building wake/STT from scratch.

## What ships

| Piece | Engine | Licence | Delivery |
|---|---|---|---|
| Command STT (ES) | Vosk `vosk-model-small-es-0.42` (~40 MB) | Apache-2.0 (code + weights) | Downloaded on demand to app-private storage |
| Command STT (JA) | Vosk `vosk-model-small-ja-0.22` (~50 MB) | Apache-2.0 (code + weights) | Downloaded on demand |
| Wake gate | Transcript gate (`WakeGate`) on Vosk output | This repo (MIT) | In APK |
| Fallback STT | Platform `SpeechRecognizer` | Device vendor | Used until a model is downloaded, and for en-US |
| Dedicated wake engine | Sherpa-ONNX KeywordSpotter | Engine Apache-2.0 | **Seam only — see blocker** |

- Dependency: `com.alphacephei:vosk-android:0.3.75@aar` +
  `net.java.dev.jna:jna:5.18.1@aar` (JNA dual LGPL-2.1-or-later /
  Apache-2.0; used under Apache-2.0). See `NOTICE`.
- ABI filters `arm64-v8a` + `x86_64` (Pixel + CI emulator) keep dead
  native libraries out of the APK. Models are never bundled.
- Audio: 16 kHz mono PCM16 (`core/AudioConfig`), the format both
  Vosk and Sherpa-ONNX consume. `AudioRecordPipeline` feeds float
  frames to a `WakeWordEngine` and reports RMS level for the avatar.
- Wake phrases: `aegis`, `oye aegis`, `ok aegis`
  (`core/WakeKeywords`), plus the recogniser spellings `WakeGate`
  already accepts (ejis/egis/ayis/...).
- Engine choice is pure policy (`SpeechEnginePolicy`): Vosk when its
  model is installed, platform STT otherwise, clean stop when
  neither can run. Debug log records engine kind only, never
  transcripts.
- Model unpacking is zip-slip guarded and staged: a failed download
  never leaves a half model.

## Sherpa-ONNX blocker (verified 2026-12-25)

Sherpa-ONNX keyword spotting is the right dedicated wake engine
(open-vocabulary, no retraining, Apache-2.0 engine; the English
GigaSpeech KWS model `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01`
is Apache-2.0 per its model card). It is **not shipped yet** because:

1. No Maven Central Android artifact exists; the official AAR is
   published only via GitHub releases and bundles ONNX Runtime,
   growing the APK by tens of MB.
2. The Spanish open-vocabulary KWS model's weight licence could not
   be verified from an official source, so the app must not
   redistribute or auto-download those weights yet.

Unblock path: fetch the AAR at build time with a pinned SHA-256,
verify/pick a cleanly-licensed KWS model, download it on demand
like Vosk, tokenise the wake phrases with sherpa's `text2token`, and
implement `WakeWordEngine` over `KeywordSpotter`. The seam
(`WakeWordEngine` + `AudioRecordPipeline` + `FakeWakeWordEngine`)
and its tests are already in place; nothing pretends to spot
keywords today.

## Testing

Core tests cover the model catalog/licences, engine policy, wake
phrases, Vosk JSON parsing into the wake gate + command parser
(corpus path), PCM16 conversion, zip-slip guard, fake wake engine
and download progress. The CI emulator gate keeps running the
virtualised voice environment with fake STT/TTS; real Vosk quality
on the Pixel (ES/JA), battery and RAM are device-only checks via
the debug log (`engine=vosk-offline`).

## VAD duty-cycle gate (2026-12-26)

Burst-loop no longer runs Vosk open-ended. `DutyCycleVad` probes
800 ms, closes the mic for 700 ms, and starts Vosk only after
300 ms of consecutive speech-like frames (energy vs adaptive
noise floor + voice-like zero-crossing rate), feeding the probe
pre-roll. Trailing silence (800 ms) or an 8 s cap stops the
recogniser; ambient noise gives up as a miss after 14 probes.
Regression: `VadGateTest.ambientNoiseNeverStartsRecognizerOrKeepsMicOn`.
Sherpa-onnx VAD/KWS remains blocked as above; this reuses the
existing AudioRecord/Vosk components only.
