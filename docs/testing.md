# Testing pyramid and gate

AEGIS must pass this gate before any build is handed over as "ready".
Runtime dependencies stay **zero**; every library below is test-only.

| Layer | Tool | Runs | Covers |
|---|---|---|---|
| Unit (pure Kotlin core) | JUnit 4 | JVM, seconds | CommandParser ES/EN/JA, limits/memory bounds, task queue + bridge, avatar 20 s hide, voice config, reminders, burst/battery policy, ServiceGuard crash decisions |
| Integration (core) | JUnit 4 | JVM | Transcript -> parse -> memory/queue -> bridge JSONL file -> read back; bounded memory under load |
| Android framework on JVM | Robolectric 4.14 | JVM, no emulator | MainActivity creation + controls, MemoryStore real SQLite, AegisService without mic permission stops cleanly (Pixel crash regression) |
| Instrumented smoke | Espresso 3.6 | Emulator/device | Title/controls visible, Stop + Refresh do not crash, Listen/burst-loop tapped with mic permission granted, and without it on a fresh install (no crash either way; views matched by unique ID, never substring) |
| System smoke | UI Automator 2.3 (one test) | Emulator/device | Launch by package, title visible |
| Coverage | JaCoCo 0.8.12 | CI artifact | `jacocoDebugReport` HTML/XML uploaded per CI run |

## Gate (CI, every push/PR)

1. `gradle testDebugUnitTest jacocoDebugReport` — unit + Robolectric green.
2. `gradle assembleDebug` — APK builds; uploaded as `aegis-debug-apk`.
3. Emulator job (API 34, google_apis, KVM): Espresso + UI Automator green,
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
