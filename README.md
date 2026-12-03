# Reader

An Android browser on GeckoView that lets you decide, per site, what JavaScript runs and what gets rendered: reader mode, tracker and ad blocking, and tracking-parameter stripping.

## Install and run

```bash
bash tools/fetch-readability.sh && ./gradlew :app:installArm64Debug
```

Start it with `adb shell am start -n dev.lewis.mobilebrowser/.MainActivity`. The home page is Google News; open a story, tap the book icon (Reader mode), and the article loads as a clean document.

Expected result: logcat shows the extraction source and size, and the site sheet shows the blocked-tracker count.

```
$ adb logcat -d | grep -E "BrowserEngine|blocked #"
blocked #1 cat=2   https://cdn.optimizely.com
blocked #2 cat=128 https://m.stripe.network
```

Stripping check:

```
in:  ...?utm_source=news&utm_campaign=test&fbclid=ABC&gclid=XYZ&mod=hp&keep=this&id=42
out: https://example.com/?keep=this&id=42
```

## Requirements

| Item | Value |
|---|---|
| Device | Android 8.0 (API 26) or newer; arm64-v8a, armeabi-v7a or x86_64 |
| Build | JDK 17, Android SDK platform 37.1 and build-tools 37 |
| Toolchain | AGP 9.3.2, Kotlin 2.4.10, Gradle 9.7.1, GeckoView 154 |
| Memory | An emulator needs 4 GB |

```bash
sdkmanager "platforms;android-37.1" "build-tools;37.0.0"
```

## Features

| Feature | What it does |
|---|---|
| Per-site JavaScript policy | Allow, Block, or Allow with cleanup, stored per origin and kept across restarts |
| Allow with cleanup | Runs scripts, then reverts scroll locks and removes fixed-position interstitials such as consent walls; it hides the banner and sends no consent |
| Reader mode | Five-stage extraction chain, rendered as a script-free document |
| Blocking level | Standard (ad, analytics, cryptomining and fingerprinting hosts), Strict (adds social trackers and blocks third-party cookies) or Off, set in the site sheet |
| Enhanced Tracking Protection | Gecko's built-in blocking on the Disconnect lists; network-level, so it works with JavaScript disabled |
| uBlock Origin | Optional, installed on demand from AMO as a signed XPI |
| Parameter stripping | Removes `utm_*`, `fbclid`, `gclid`, `mod` and similar click-tracking parameters before the load |
| Block counter | The site sheet shows "Tracking and ads — N blocked here" |
| New windows | `target="_blank"` links and `window.open()` open normally |
| Sign-in | Sessions persist, so a Google sign-in sticks; use Standard blocking, because Strict blocks third-party cookies and the handoff between `accounts.google.com` and `news.google.com` |

## What it does and does not do

It controls how content the server already sent is rendered: disabling JavaScript, extracting an article from the DOM or a JSON payload, hiding an overlay, dropping a tracking pixel. It does not obtain content a server withheld; there is no user-agent spoofing, metered-counter resetting, per-publisher rule list or archive proxying.

| Paywall type | Where the body lives | Reader mode |
|---|---|---|
| Soft | In the HTML or a hydration payload; JavaScript overlays a modal | Works |
| Metered | Sent until a cookie counter trips | Works until the meter trips |
| Hard, server-side (wsj.com) | Never sent to a signed-out client | Cannot work |

For a hard paywall the extractor reads the publisher's schema.org `isAccessibleForFree` declaration (step 0 of the chain) and the app shows a "nothing to extract" notice naming the publisher. Setting the origin's JavaScript to Block shows whether the text was present and covered.

## Architecture

```
app/src/main/
├── java/dev/lewis/mobilebrowser/
│   ├── BrowserApplication.kt      Intentionally empty (see docs/geckoview-notes.md)
│   ├── MainActivity.kt            VIEW-intent handling, home URL
│   ├── BrowserViewModel.kt        Wires engine, policy store and UI
│   ├── engine/
│   │   ├── BrowserEngine.kt       Session, delegates, policy, native messaging
│   │   ├── AdBlocking.kt          ETP levels, uBO install, parameter stripping
│   │   ├── SitePolicy.kt          Origin and JsPolicy model
│   │   └── SitePolicyStore.kt     DataStore persistence
│   ├── reader/
│   │   ├── ReaderModels.kt        Article and ReaderState
│   │   └── ReaderRenderer.kt      Builds the reader document
│   └── ui/                        Compose screens
└── assets/extensions/reader/
    ├── manifest.json
    ├── background.js              Native-messaging relay
    ├── content.js                 The extraction chain
    └── vendor/Readability.js      Fetched by tools/fetch-readability.sh (gitignored)
```

```
content.js  <--runtime port-->  background.js  <--native port-->  BrowserEngine.kt
```

Content scripts cannot open a native port, so the background script holds it and relays both directions.

### Extraction chain

| Step | Source |
|---|---|
| 0 | Access declaration: schema.org `isAccessibleForFree` |
| 1 | JSON-LD `articleBody` from a `NewsArticle` or `Article` node |
| 2 | Hydration payload (`__NEXT_DATA__`, `__NUXT__`, Apollo cache) by a depth-limited walk for the longest plausible body |
| 3 | Mozilla Readability |
| 4 | Text-density heuristic: paragraph volume minus link density |

Extracted HTML passes an allowlist sanitiser. Text-structure elements (paragraphs, headings, lists, tables, figures, links, images) and a few attributes stay; scripts, frames, forms, media, `meta`, `base`, SVG and MathML go with their content; any other element is unwrapped to its text. Link and image URLs are kept only on `http` and `https` (`mailto` for links). Reader documents load as base64 `data:` documents with a Content-Security-Policy of `default-src 'none'` plus images and inline style, so they carry no origin and run no script. Without Readability the chain falls to the heuristic, which pulled 1,430 characters from a CNN article where Readability pulled 17,530.

### Blocking layers

| Layer | Mechanism |
|---|---|
| 1 | Enhanced Tracking Protection |
| 2 | uBlock Origin, optional |
| 3 | Parameter stripping; these parameters ride in first-party URLs, so layers 1 and 2 do not touch them |

## Documentation

| Document | Contents |
|---|---|
| [docs/development.md](docs/development.md) | Contribution guide: scope, toolchain, build, emulator, verification, commit rules |
| [docs/geckoview-notes.md](docs/geckoview-notes.md) | GeckoView behaviours that cost debugging time |

## Troubleshooting

| Symptom | Fix |
|---|---|
| `checkDebugAarMetadata` fails | Install platform 37.1 exactly; GeckoView 154 rejects 37.0 |
| A GeckoView pin does not resolve | Take the newest `release` from Mozilla's `maven-metadata.xml`; the error names any raised compileSdk or AGP |
| `gradlew` task not found | ABI splits are on, so the task carries the ABI: `installArm64Debug`, `installX86_64Debug` |
| Every page fails in the emulator | Clear a dead proxy: `adb shell settings put global http_proxy :0` |
| Reader extracts little text | Run `bash tools/fetch-readability.sh` |

## License

This project's code and documentation are MIT ([LICENSE](LICENSE)). Mozilla's Readability (Apache-2.0) is fetched at build time and uBlock Origin (GPL-3.0) is installed from AMO at runtime; neither is redistributed by this project.
