# AEGIS — Always-On Executive Guardian & Intelligence System

A Jarvis-like assistant that lives on your Android phone: it listens in
bursts, transcribes what you say, keeps a local memory, tracks what matters,
and delegates real tasks to an external assistant through a queue/bridge.

> **Real use case.** You are walking, driving or cooking. You say:
> *"Aegis, remember that the car is parked on level 2"* — stored locally.
> *"Aegis, delegate check my email for invoices and summarise them"* —
> queued and dispatched through your configured bridge to the assistant that
> actually does the work. *"Aegis, remind me to call the dentist"* — tracked.
> No unlocking the phone, no typing, no losing the thought.

## What it honestly is — and is not

- **Not literal 24/7 listening.** Android does not let a normal app hold the
  microphone open forever in the background, and the battery cost would be
  unacceptable. AEGIS listens in **short bursts** (button-triggered, or a
  burst-loop with pauses between sessions) inside a foreground service with a
  **visible notification**. In burst-loop mode it only acts on utterances
  containing the wake word *"Aegis"*.
- **Transcription** uses Android's built-in `SpeechRecognizer`. Quality and
  on-device vs cloud processing depend on the device and its speech service.
- **Memory is local.** Notes, reminders and tasks live in a SQLite database
  on the phone. Nothing leaves the device except tasks you explicitly
  delegate through a bridge you configure.
- **No bundled backend, no account, no tracking.** There is no server in
  this project and no API key anywhere.

## The bridge problem (read this)

Delegating to an external assistant has no public
"send a task as the user" API. AEGIS therefore ships **bridge options**, not
magic. See [docs/bridge-options.md](docs/bridge-options.md):

1. **File queue (default):** tasks are appended as JSON lines to
   `aegis-task-queue.jsonl` in the app's external files folder. Sync or
   share that file however you like; the assistant side reads it.
2. **HTTP webhook:** POST task JSON to an HTTPS endpoint *you* control.
3. **Email / shared space:** patterns documented for sending the queue to an
   assistant reachable by email or a shared workspace.

## Architecture

```
 voice ──► AegisService (foreground, burst listening)
              │  SpeechRecognizer transcript
              ▼
           CommandParser (pure Kotlin, unit-tested)
              ├── REMEMBER / NOTE / REMIND ──► MemoryStore (SQLite, local)
              └── DELEGATE ──► task queue (SQLite) ──► TaskBridge
                                                        ├── FileQueueBridge (default)
                                                        └── HttpBridge (your endpoint)
```

Details: [docs/architecture.md](docs/architecture.md) ·
Privacy: [docs/privacy.md](docs/privacy.md) ·
Footprint: [docs/footprint.md](docs/footprint.md)

## Face & voice

When invoked, an avatar face appears in a screen corner: a shield-ring
face drawn with plain Canvas vectors (no image assets), mouth animating
while AEGIS speaks, ring pulsing while it listens, eyes scanning while
it thinks. **Drag it** to whichever corner suits you — it snaps to the
nearest edge and remembers the spot. After **20 seconds** without
interaction it disappears; the service stays latent, waiting for the next
"Aegis, ...". Showing it over other apps needs the optional
"display over other apps" grant (system settings, never a popup);
without it the face shows in-app only and nothing else changes.

Burst-loop activates on a wake *prefix* ("Aegis, ..." — including the
spellings Spanish speech recognition actually produces: ejis, egis,
ayis, aeguis, eguis, águis, optionally after oye/ok/hey) or on a clear
command verb (recuerda/recuérdame/delega/busca + content). Ambient
conversation, mid-sentence mentions and note-shaped speech are ignored
and never stored, with a short cooldown and duplicate suppression so it
does not keep triggering in a lived-in room. Saying just "Aegis" opens
a brief follow-up window for the next sentence.

The speaking voice is configurable in-app: pitch and speed sliders
(0.5x-2.0x) and voice selection from whatever voices the device's TTS
engine offers. AEGIS confirms commands aloud ("Stored." / "Delegated.").
One voice-session state machine owns the microphone: the mic stays
muted while AEGIS speaks (plus a short echo guard), echo of its own
voice is dropped before the wake gate, duplicate starts and stale
recogniser callbacks cannot multiply the loop, and partial-result
storms show the listening face once per burst with debounced mode
flips — so the indicator stays stable instead of jumping.

## Commands understood today

Deterministic prefixes only — no fake "AI understanding":

| You say | Result |
|---|---|
| `Aegis, remember that …` / `recuerda que …` / `覚えて…` | stored in local memory |
| `Aegis, note …` / `apunta …` / `メモして…` | stored as a note |
| `remind me to … in 10 minutes` / `recuérdame … en 2 horas` / `30分後に…` | reminder that fires a notification (inexact alarm, may slip minutes in Doze; no exact-alarm permission) |
| `Aegis, delegate …` / `delega …` / `お願い…` | queued + dispatched via bridge, spoken result |
| `search for …` / `busca …` / `探して…` | spoken top local-memory match |
| `task status` / `cómo van mis tareas` / `タスクの状態` | spoken queue counts |
| anything else (listen-once mode) | stored as a note |

Speech language (STT + TTS) defaults to Spanish (es-ES) and is
selectable in-app: Spanish, English or Japanese — subject to the
device's recogniser/TTS voice data. Confirmations are spoken in the
command's language.

Battery guards: burst-loop pauses back off exponentially on empty bursts
(1.5 s → 30 s), stops below 15% battery when not charging (toggleable),
and auto-stops after 4 hours. Settings persist across restarts.

Debug mode (off by default, in-app toggle): bounded event log
(500 entries / 256 KB file, one rotated backup) recording events only —
never transcripts, memory or task text, with token/email redaction.
View it in-app, share it, or export it to the app-external folder
(`aegis-debug.log`) so you or your assistant can read it.

## Build & run

Requirements: Android Studio (or JDK 17 + Android SDK 35), a device or
emulator with a speech recognition service.

```bash
# Generate the Gradle wrapper once (not committed as a binary):
gradle wrapper --gradle-version 8.9
./gradlew testDebugUnitTest jacocoDebugReport  # unit + Robolectric + coverage
./gradlew connectedDebugAndroidTest            # Espresso/UI Automator (emulator)
./gradlew assembleDebug       # debug APK
```

Install the APK and complete the one-time setup (microphone,
optional offline model). The avatar-over-apps (overlay) permission
is **optional and never required**: without it the floating avatar
is an Android Bubble where supported, otherwise the AEGIS
notification opens the avatar — no restricted-settings dance.
Overlay is used only if you already granted it. After setup there is
no options screen: launching AEGIS starts burst-loop and closes; the
floating avatar appears when you say "Aegis, ..." (or a clear command),
drag/snap it anywhere, tap to invoke, **long-press it for settings**,
and it hides after 20 s idle. Wake detection runs on the existing
Vosk + WakeGate path; dedicated Sherpa-ONNX KWS remains a documented
seam (see `docs/offline-speech.md` blocker: no Maven AAR, Spanish KWS
model licence unverified).

## Updating

`applicationId` is stable (`com.arengineering.aegis`) and builds must
keep the same signing key: a new APK then installs **over** the
previous one, preserving data and granted permissions — no uninstall
or re-setup needed. (Changing applicationId or signing key would
force a fresh install; do not do either casually.)

## Status

Skeleton / MVP. Proven: pure-Kotlin core compiles and **89 unit +
integration tests pass** on the JVM (parser, bounded queue, bridges,
limits, ES/EN/JA commands, reminder times, memory search, battery
policy, debug-log bounds/redaction, ServiceGuard crash decisions, and a
voice→parse→queue→bridge-file→read-back round trip); worst-case full
queue measured at ~0.9 MB heap. See [docs/footprint.md](docs/footprint.md).
Test gate (Robolectric, Espresso, UI Automator, JaCoCo, CI emulator):
[docs/testing.md](docs/testing.md). Crash hardening after a Pixel voice
crash: mic permission checked before the microphone foreground service
starts, explicit FGS type, non-sticky service, guarded recognizer/TTS/
overlay. Not yet proven: that build on the real Pixel (Play Protect,
recognizer/TTS quality, battery) — debug logs are the evidence channel.

## License

MIT — see [LICENSE](LICENSE).

Offline speech (Vosk ES/JA on demand, platform STT fallback, Sherpa-ONNX KWS seam): see `docs/offline-speech.md`.
