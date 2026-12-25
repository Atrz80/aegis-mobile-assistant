# Footprint: designed lightweight, bounded by construction

AEGIS aims to be as light as possible: zero third-party runtime
dependencies, no UI framework (programmatic views), no bundled ML model,
transcription delegated to Android's built-in speech service, and every
store capped by `core/Limits.kt`. Nothing in the app can grow without
limit.

## Hard bounds (enforced in code, covered by tests)

| Resource | Cap | Enforcement |
|---|---|---|
| Voice transcript | 4,000 chars | parser truncates input |
| Task / memory text | 2,000 chars | `Limits.boundText` on every write |
| In-memory task queue | 500 tasks | evicts oldest finished; refuses if all pending |
| SQLite memory entries | 1,000 rows | oldest pruned on insert |
| SQLite task rows | 500 rows | oldest finished pruned; QUEUED never dropped |
| "Recent" query results | 100 rows max | `Limits.clampRecent` |
| Bridge queue file | ~1 MB | rotates, keeps one `.1` backup |
| Debug log | 500 entries / 256 KB | ring buffer + file rotation, one backup, events only |
| Burst-loop session | 4 h max | auto-stop; pause backs off 1.5 s → 30 s on misses |

## Measured (JVM, core logic, 2026-12-25)

- **55 unit + integration tests pass** (parser, queue, bridges, limits,
  avatar hide-timer/state, voice config clamping,
  voice→parse→queue→bridge-file→read-back round trip).
- Full queue (500 tasks × 2,000 chars, the absolute worst case):
  **~0.9 MB heap** measured; conservative estimate in code ~2.0 MB.
  Typical tasks are one sentence, so real use is a few KB.
- Parsing: 10,000 commands in ~48 ms (~5 µs each) — negligible CPU.
- Compiled core classes: ~68 KB. Whole app source: ~870 lines of Kotlin.
- Release build enables R8 minification + resource shrinking.
- Avatar face: custom Canvas view, zero image assets, three reused Paint
  objects, ~20 fps redraw only while visible and animating; hidden after
  20 s idle, so its steady-state cost is zero. Voice settings are three
  SharedPreferences values; TTS is the system engine, nothing bundled.

## Honest unknowns (need a real device)

- APK size, idle/active RAM on a Pixel, and battery cost of burst
  listening have **not** been measured yet — no Android SDK/device in the
  build environment used so far. The dominant costs will be Android's
  speech recognizer and the foreground service, not AEGIS logic.
- SQLite caps bound disk to roughly 1,000×2,000 + 500×2,000 chars of text
  (~3 MB worst case, typically far less).
