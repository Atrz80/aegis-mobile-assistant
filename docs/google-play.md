# Google Play readiness (future, not current test build)

Checked 2026-12-26. Current build is sideload/testing; do not break it for Play yet.

## Gaps vs Play (Dec 2026)
- Target SDK: repo 35; new apps/updates must target API 36 since 2026-08-31.
  Plan compile/target 36 + regression on Pixel/emulator before submission.
  https://support.google.com/googleplay/android-developer/answer/11926878
- Foreground service microphone: manifest type + FOREGROUND_SERVICE_MICROPHONE
  already declared. Play Console declaration required: use case (voice commands
  for virtual assistant), description, defer/interrupt impact, demo video.
  https://developer.android.com/develop/background-work/services/fgs/service-types
  https://support.google.com/googleplay/android-developer/answer/16965181?hl=en-GB&ref_topic=12798386
- Background mic: start only from user-visible action (activity/bubble/
  notification/widget); BOOT_COMPLETED must not start microphone FGS.
  Keep VAD duty-cycle, visible notification + stop, mic indicator honest.
- RECORD_AUDIO: runtime, prominent disclosure before request, only for
  user-invoked listening; no covert/continuous recording claims.
- SYSTEM_ALERT_WINDOW: optional only, never required for setup/core.
  Prefer Bubbles/notification; overlay path must justify or be removed
  in Play flavor to reduce review risk.
- No AccessibilityService, no NotificationListener, no SMS/contacts:
  keep banned; adding any triggers restricted-permission declarations.
- Privacy policy: public URL + in-app link required. Data safety form:
  declare audio (processed on-device, not collected/shared if true),
  model downloads, any external-assistant delegation = sharing, SDKs.
  Re-audit before answering; delegation changes the answer.
- INTERNET: justify model download/delegation only; consider Play flavor
  without delegation or with explicit consent + disclosure.
- Release: signed AAB, Play App Signing, 16 KB page-size native libs
  (Vosk/JNA) check, closed testing requirements for new personal accounts,
  content rating, target audience, ads declaration (none).

## Future-proof now
- Keep permissions minimal and optional paths working without overlay.
- Log no transcripts; keep debug off by default.
- Keep applicationId/signing stable for update-over-install.
- Prepare demo video script: user starts listening, wake command,
  avatar/bubble, stop from notification.
