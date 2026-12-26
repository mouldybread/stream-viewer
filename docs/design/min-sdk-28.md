# minSdk 28 (Android 9)

The app needs Android 9 (API 28) or later. `app/build.gradle.kts` sets `minSdk = 28`. It was 29 from decision 5 of the overhaul (#2), and 25 before that; it went down to 28 so the app runs on Android 9 devices such as the Facebook Portal+.

**v1.1.6 is the last release for Android 7 and 8.** Anyone on those versions stays on v1.1.6.

## Why 28 and not lower

- The foreground service, the boot receiver and the background-start rules (P3) are written for Android 10 behaviour: an app cannot open an Activity from the background, so the service only starts the web server after a reboot and keeps a command until the screen opens. Android 9 allows more (an Activity may start from the background), so the same code works there; nothing relies on the Android 10 restriction.
- Notification channels (API 26) and the foreground service permission (API 28) are always available, so there are no checks for them.

## Review for minSdk 28

- Lint's `NewApi` check reports no call that needs API 29 or later without a version check. The only new lint finding was `ObsoleteSdkInt` for `mipmap-anydpi-v26`, now `mipmap-anydpi`.
- The version checks that remain:

| Check | Where | Result |
|---|---|---|
| `SDK_INT >= 34` (foreground service type) | `StreamViewerService.promoteToForeground` | Kept. Only API 34 requires the type. `android:foregroundServiceType` in the manifest is ignored below API 29. |
| `SDK_INT < 33` (`POST_NOTIFICATIONS`) | `MainActivity.requestNotificationPermission` | Kept. The permission exists from API 33. |
| `SDK_INT >= R` (window insets controller) | `MainActivity.hideSystemUI` | Kept. API 28 and 29 use the system UI flags. |

- Things lint cannot see:
  - Crypto. The ESPHome server's X25519 is the app's own code. SHA-256 and HmacSHA256 exist on every version. ChaCha20-Poly1305 is called `ChaCha20/Poly1305/NoPadding` on Android 9 and `ChaCha20-Poly1305` on the JDK, so `ChaChaPoly` uses whichever name the platform knows (a platform with neither is reported as such, not as a wrong key).
  - The stream page (`stream.js`) uses no JavaScript newer than an Android 9 WebView supports (no optional chaining, `??`, `at()` or `replaceAll()`). The WebView is updated separately from Android, so a device with an old WebView can still fail.

## Tests

The emulator job (P6) runs API 29 and API 34 images; API 28 is not in CI. Android 9 is checked on a device.
