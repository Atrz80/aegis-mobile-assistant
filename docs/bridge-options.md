# Bridge options: getting tasks to your external assistant

There is no public API that lets a third-party Android app submit tasks to a
personal assistant (such as Muse) as if the user typed them. AEGIS is
honest about that and offers bridges the user controls:

1. **File queue (implemented, default).** JSON lines appended to
   `aegis-task-queue.jsonl`. Sync via any file sync, share sheet, or cable.
   The assistant side (or a watcher the user sets up) reads new lines.
2. **HTTP webhook (implemented).** POST JSON to a user-configured HTTPS
   endpoint with optional bearer token. The user runs or rents that endpoint.
3. **Email (documented pattern, not implemented).** Send queued tasks to an
   assistant mailbox from the user's own mail app/account. Requires the
   user's explicit setup; AEGIS never sends mail silently.
4. **Shared space / queue file in cloud storage (pattern).** The file queue
   placed in a synced folder both sides can read.

Each bridge marks tasks DISPATCHED only after a successful hand-off; failures
stay visible as FAILED instead of being silently dropped.
