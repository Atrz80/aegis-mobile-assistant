# Privacy

- Audio is handled by Android's SpeechRecognizer; AEGIS stores only the
  resulting text of commands addressed to it (wake word in burst-loop mode).
- Memory and tasks are stored locally in SQLite. No analytics, no ads,
  no account, no bundled server, no API keys.
- Notification tracking is off until the user grants notification access,
  and stores only app package + notification title, locally.
- Tasks leave the phone only through a bridge the user configured.
