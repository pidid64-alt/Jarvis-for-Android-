# J.A.R.V.I.S. 2.9.5 — preview build

APK: [download `Jarvis-v2.9.5.apk` from the tagged source tree](https://github.com/pidid64-alt/Jarvis-for-Android-/blob/v2.9.5/releases/Jarvis-v2.9.5.apk?raw=1).

## Changes

- API provider secrets and opt-in memory/history payloads use AES/GCM with Android Keystore.
- Cloud endpoints require HTTPS; cleartext is disabled except local loopback Ollama without an API key.
- Auto-reply diagnostic logs no longer retain contact names or message/reply contents; pre-update logs are removed on first launch.
- School Mode: weekdays, configurable local hours/time zone (default Asia/Almaty, 08:00–14:00), system camera capture, explicit Auto Upload consent, Gemini Vision prompt, bounded JPEG compression, manual retry/cancel, opt-in encrypted text history.
- User-managed memory: explicit notes only, no automatic transcript persistence; encrypted storage, enable/disable, search and deletion.
- On-demand diagnostics: app/device RAM, process PSS/CPU time, battery, network and selected provider.
- Avoided unconditional SharedPreferences reads in command routing; compiler failures are no longer swallowed by build/test scripts.

## Verification

- `scripts/test-logic.sh`: 514 passed, 0 failed.
- `scripts/test-commands.sh`: 78 passed, 0 failed.
- `scripts/build-apk.sh`: completed; APK zip alignment and signature verification passed.
- No physical-device, camera, cloud API, runtime permission, battery/thermal or instrumented test was run.

## Important signing notice

This APK is signed with a newly generated local **debug** keystore. Its certificate SHA-256 fingerprint differs from the 2.9.4 APK. Android will reject an in-place update. Uninstalling 2.9.4 first deletes the app's local settings, history and Keystore-backed secrets. Do not uninstall if those data matter. A production/update-compatible build requires the original private signing keystore; do not distribute this preview as a seamless update.

The camera screen launches Android's camera app; this is not an embedded CameraX camera and does not watch the gallery. Images are uploaded only when School Mode and Auto Upload are enabled and the configured schedule is active.
