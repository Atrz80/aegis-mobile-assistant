# Testing pyramid and gate

AEGIS must pass this gate before any build is handed over as "ready".
Runtime dependencies: Vosk offline STT only (models downloaded on
demand, see docs/offline-speech.md); every library below is test-only.

| Layer | Tool | Runs | Covers |
|---|---|---|---|
| Unit (pure Kotlin core) | JUnit 4 | JVM, seconds | CommandParser ES/EN/JA, limits/memory bounds, task queue + bridge, avatar 20 s hide, voice config, reminders, burst/battery policy, ServiceGuard crash decisions |
| Integration (core) | JUnit 4 | JVM | Transcript -> parse -> memory/queue -> bridge JSONL file -> read back; bounded memory under load |
| Android framework on JVM | Robolectric 4.14 | JVM, no emulator | MainActivity creation + controls, MemoryStore real SQLite, AegisService without mic permission stops cleanly (Pixel crash regression) |
| Instrumented smoke | Espresso 3.6 | Emulator/device | Title/controls visible, Stop + Refresh do not crash, Listen/burst-loop tapped with mic permission granted, and without it on a fresh install (no crash either way; views matched by unique ID, never substring) |
| System smoke | UI Automator 2.3 | Emulator/device | Launch by package, title visible |
| Virtualised voice env | Espresso + UI Automator + fake STT/TTS | Emulator (CI) | Burst-loop with mocked Spanish corpus: ambient ignored, wake command stored/confirmed, overlay face visible, drag snaps + persists, screenshots as artifacts |
| Coverage | JaCoCo 0.8.12 | CI artifact | `jacocoDebugReport` HTML/XML uploaded per CI run |

## Gate (CI, every push/PR)

1. `gradle testDebugUnitTest jacocoDebugReport` — unit + Robolectric green.
2. `gradle assembleDebug` — APK builds; uploaded as `aegis-debug-apk`.
3. Emulator job (API 35, google_apis, KVM, pixel_8 profile): Espresso +
   UI Automator + virtualised voice environment green,
   in two `connectedDebugAndroidTest` phases. Phase 1 runs only
   `VoiceWithoutMicPermissionEspressoTest` on the fresh install (mic not
   yet granted); phase 2 runs everything else. Revoking a granted runtime
   permission from inside instrumentation kills the app process — and the
   tests running in it — so the no-permission state is never created by
   revoking, only by ordering.

A red job blocks the handover. Coverage is reported, not yet thresholded:
the Android layer (SpeechRecognizer/TTS/overlay on real hardware) cannot
be meaningfully covered on JVM/emulator, so a blanket percentage would
be theatre. Raise the bar per-package as Robolectric coverage grows.

## Still only provable on the Pixel

Play Protect acceptance, real SpeechRecognizer/TTS quality (ES/JA),
overlay over other apps, mic foreground-service behaviour under
Android 14/15 background rules, battery/RAM. Debug mode logs are the
evidence channel for those.

## Voice fixtures (synthetic, no recordings)

`VoicePhraseCorpusTest` holds the owner's everyday Spanish commands
(recuerda, recuérdame en X, delega, busca, estado, nota), accent-dropped
recogniser forms and Japanese variants as **text transcripts only**.
No voice recordings are stored or cloned; a synthetic TTS voice may
speak a line for on-device smoke checks, but the gate runs on text so
manual voice testing is not required. Default language is es-ES.
STT resilience is covered too: error 7 (no match) and 11 (server
disconnected) retry with exponential backoff to the 30 s cap, fatal
errors stop cleanly.

## Virtualised voice environment (dedicated testing-agent lane)

The owner does not manually voice-test. A dedicated testing agent runs
this lane instead; everything below is automated and needs no real
voice, no microphone and nobody talking to a phone.

**How it runs**

- CI `instrumented` job: emulator API 35, `google_apis`, x86_64,
  `pixel_8` profile, KVM, animations disabled, no audio/camera. That is
  the closest profile the CI image offers today to the owner's
  Pixel 9a (SDK 37 on the real device); bump `api-level`/`profile` in
  `.github/workflows/ci.yml` when the runner image ships API 37 /
  `pixel_9a`. Locally the same suite runs with
  `gradle connectedDebugAndroidTest` against any emulator/device.
- Speech is mocked at the seam (`core/SpeechSeams.kt`):
  `FakeSpeechInput` replays synthetic Spanish corpus transcripts and
  STT errors (7 no-match, 11 server-disconnected) into the real
  foreground service; `FakeSpeechOutput` records confirmations instead
  of speaking. The service only uses the fakes when a test installs
  them via `AegisService.speechInputOverride/speechOutputOverride`;
  production always builds the real recogniser/TTS.
- `VirtualizedVoiceEnvTest` (Espresso + UI Automator) drives the real
  UI: tap burst-loop, ambient speech must be ignored and never stored,
  a wake-prefix command must be stored and confirmed, the overlay face
  must appear (mode asserted via its content description, no pixel
  matching), then the face is dragged and its snapped corner position
  must persist. Overlay permission is granted on the emulator via
  `appops`, the automated equivalent of the manual system toggle.
- Evidence: screenshots (`01-in-app-avatar-idle`,
  `02-overlay-after-wake-command`, `03-overlay-dragged-to-corner`) are
  written to the app-external `aegis-screenshots/` folder, pulled by CI
  and uploaded as the `aegis-emulator-screenshots` artifact;
  instrumented HTML reports upload on failure. Video is not recorded:
  screenshots per state plus mode assertions are the evidence, and the
  face-gesture maths itself is unit-tested (`AvatarFace`).

**Wake gate (constant-activation fix)**

Burst-loop no longer activates on room conversation (`core/WakeGate.kt`,
`WakeGateTest`): only a wake *prefix* counts (mid-sentence mentions and
ambient NOTE-shaped speech are ignored and never stored), wake-only
opens an 8 s follow-up window, a 3 s cooldown blocks retriggering from
the sentence tail/confirmation echo, and identical re-emitted
transcripts are suppressed for 10 s. Spanish recogniser spellings
(ejis/egis/ayis/aeguis/eguis/águis, optionally after oye/ok/hey) count
at the start only, and clear command verbs
(recuerda/recuérdame/delega/busca + content) are accepted without the
wake word — a real on-device log showed Spanish STT mangling "Aegis"
until every command died as IGNORE_NO_WAKE, while ambient NOTE verbs
(apunta/nota) stay ignored. Partial results show the listening face
early and salvage a command if the recogniser then errors (7/6);
error 11 (server disconnected) quick-retries three times at 800 ms
before normal backoff, and the burst pause caps at 5 s so wake
attempts do not land in a long dead gap. Listen-once bypasses the
gate: the button tap is the invocation.

**Voice session stability (echo / partials / stale callbacks)**

On-device report: voice communication "jumped constantly and did
weird things". Root causes: every recogniser callback scheduled
another burst (pending runnables never cancelled, duplicate starts
began parallel loops, stale callbacks kept dead loops alive), the
mic reopened ~1 s after a command while the spoken confirmation was
still playing (TTS echo partials/finals, errors 7/11, and
clear-command-shaped search read-back that could re-trigger and
re-store itself), and every addressed partial re-showed the face
while the handler forced IDLE right after queueing TTS.

Fix: one pure-Kotlin state machine owns the mic
(`core/VoiceSession.kt`, `VoiceSessionTest`): IDLE -> LISTENING ->
PROCESSING -> SPEAKING -> IDLE. Only IDLE starts a burst, each burst
carries a generation and stale callbacks schedule nothing, the mic
is muted while speaking plus a 700 ms echo guard, finals matching
the last spoken line within 4 s are dropped as echo before the wake
gate, only the first addressed partial per burst shows the listening
face, and `ModeDebouncer` coalesces avatar flips (SPEAKING/HIDDEN
immediate, 500 ms dwell otherwise). A watchdog finishes utterances
whose TTS engine never reports done. The virtualised emulator lane
covers it end to end (`ttsEchoPartialStormAndErrorsDoNotRetrigger`:
partial storm, echo read-back, errors 11/7, then a real command must
land exactly once); core tests simulate the same with fake STT/TTS
and injected time. One timing trap that lane caught: the short
"Guardado." watchdog (~1.5 s) plus the burst pause (~1 s) reopened
the mic inside the wake gate's 3 s cooldown, so the next real
command was consumed and discarded as IGNORE_COOLDOWN — and with
the search read-back never spoken, its echo matched no spoken line
and re-stored itself. Bursts are now deferred until the cooldown
ends (`WakeGate.millisUntilCooldownEnd`, enforced in both
`scheduleNextBurst` and `startBurst`) instead of being consumed.

**Avatar overlay**

Draggable corner window (`AvatarOverlay` + pure `AvatarPosition`):
defaults to the top-end corner, drag anywhere, snaps to the nearest
edge on release, position persists across invocations/restarts, tap
resets the 20 s idle hide. Faces: listening ring pulses with mic
level, thinking eyes scan, speaking mouth moves, idle is still
(`AvatarFace`, `AvatarPositionFaceTest`).

**Testing-agent role**

One agent owns this lane end to end: add corpus phrases/gate cases as
regressions for every on-device surprise, keep the emulator job green,
inspect the screenshot artifacts, and only then hand a build over.
The owner is the final acceptance check on the real Pixel, not the
test harness.

## Offline speech (Vosk + Sherpa seam)

`OfflineSpeechTest` covers the model catalog/licences, engine policy
(Vosk offline first, platform STT fallback), wake phrases
(aegis/oye aegis/ok aegis), Vosk JSON parsing into WakeGate +
CommandParser, PCM16/AudioRecord frame math, zip-slip guard, fake
wake engine and download progress. The emulator gate still runs the
virtualised voice environment on fake STT/TTS: no model download, no
microphone, no owner voice. Real Vosk quality/battery on the Pixel
is a device check via the debug log (`engine=vosk-offline`).
Sherpa-ONNX KWS is a documented seam, not a shipped engine
(docs/offline-speech.md).
