# AEGIS architecture

## Layers
- `core/` — pure Kotlin, zero Android imports: `CommandParser`, `TaskQueue`,
  `AegisTask`, `TaskBridge` (`FileQueueBridge`, `HttpBridge`). Unit-tested on the JVM.
- `android/` — `MainActivity` (plain programmatic UI, no framework),
  `AegisService` (foreground service, burst listening via `SpeechRecognizer`),
  `MemoryStore` (SQLite), `AegisNotificationListener` (optional).

## Why bursts, not always-on
Android background microphone access is restricted, foreground services must
show a notification, and continuous recognition drains battery and heats the
device. Burst mode (short recognizer sessions separated by pauses) plus a
wake-word filter is the honest approximation of "always there" that a normal
app can actually ship. A true low-power wake-word engine (e.g. a small
on-device keyword-spotting model) is a future upgrade, not a current claim.

## Data flow
Transcript -> CommandParser -> memory (SQLite) or task queue (SQLite) ->
bridge dispatch -> status updated (QUEUED/DISPATCHED/FAILED/DONE).

## Two layers: lightweight local + delegation power

Think Google Assistant's shape, with a stronger back end:

1. **Local layer (lightweight, instant, offline).** Wake word, burst
   listening, deterministic commands (`remember`, `note`, `remind`),
   local SQLite memory and tracking. No model, no network, no account.
   This is deliberately small — see docs/footprint.md for the bounds.
2. **Power layer (delegation).** `delegate ...` hands real work to an
   external assistant (e.g. Muse) that has tools, memory and context the
   phone app does not: email, calendar, research, code, follow-ups.
   AEGIS tracks each delegated task's status locally.

Honest constraint: there is **no public Muse API to send a task as the
user**, so the power layer connects through a bridge the user configures
(file queue, HTTPS webhook, email/shared-space patterns — see
docs/bridge-options.md). AEGIS never claims a direct Muse integration
that does not exist; if such an API appears, it becomes just another
`TaskBridge` implementation.
