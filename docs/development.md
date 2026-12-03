# Development

## Scope

The app controls how bytes the server already delivered are rendered. Accepted work:

| In scope | Out of scope |
|---|---|
| Script blocking, content extraction, overlay removal, tracker blocking, parameter stripping | User-agent or crawler spoofing, metered-paywall counter resetting, per-publisher circumvention lists, archive-service proxying |

Servers that gate content on their side (wsj.com) never transmit the body, so no client-side change reaches it. Step 0 of the extraction chain reads the publisher's schema.org `isAccessibleForFree` and reports that.

## Toolchain

| Item | Value |
|---|---|
| JDK | 17 |
| Android SDK | platform 37.1 (`compileSdkMinor = 1`), build-tools 37 |
| AGP, Kotlin, Gradle | 9.3.2, 2.4.10, 9.7.1 (AGP 9 has built-in Kotlin; the standalone `org.jetbrains.kotlin.android` plugin is rejected) |
| GeckoView | pinned in `gradle/libs.versions.toml`; Mozilla prunes date-stamped builds, so take the newest from `maven-metadata.xml` when a pin stops resolving. A bump can raise the compileSdk and AGP requirements. |
| Readability | `bash tools/fetch-readability.sh` before the first build |

## Build and run

```bash
bash tools/fetch-readability.sh
./gradlew :app:installArm64Debug
adb shell am start -n dev.lewis.mobilebrowser/.MainActivity
```

Use `installX86_64Debug` for an emulator and `installArmeabi-v7aDebug` for 32-bit ARM. Start the app with `-n`: when another browser is the default, a bare VIEW intent opens there. Quote URLs for the device shell (`adb shell "am start ... -d 'https://example.com/?a=1&b=2'"`): an unquoted `&` truncates the URL.

## Emulator

| Condition | Effect | Fix |
|---|---|---|
| 2 GB RAM | GeckoView is SIGKILLed at startup | Use 4 GB |
| HTTP proxy set with nothing listening | Every load fails while DNS and ping work | `adb shell settings put global http_proxy :0` |

## Verification

```bash
adb -s <device> logcat -d | grep BrowserEngine
adb -s <device> logcat -d | grep "blocked #"
```

The first shows the extraction source and character count, the second the tracker blocks with their category (`ContentBlocking.AntiTracking`: 2 = AD, 4 = ANALYTIC, 8 = SOCIAL, 64 = CRYPTOMINING, 128 = FINGERPRINTING).

## Contributing

| Rule | Detail |
|---|---|
| Commits | Conventional Commits: `type(scope): description`, imperative, lowercase |
| Line endings | LF, set by `.gitattributes` |
| Single session | `javaScriptEnabled` is process-global in GeckoView, so the app has one session; tabs mean last navigation wins or one runtime per JS mode |
| Findings | GeckoView traps go in [geckoview-notes.md](geckoview-notes.md) with the symptom that made them hard to find |
| Agent files | `AGENTS.md`, `CLAUDE.md`, `CONTRIBUTING.md` and `.cursorrules` are gitignored |
