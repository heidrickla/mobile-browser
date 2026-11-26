# Reader — an Android browser with real content control

A GeckoView-based Android browser built around one idea: **you decide what runs
and what gets rendered on your device.** Per-site JavaScript policy, a reader
mode with a five-stage extraction chain, tracker and ad blocking, and
click-tracking parameter stripping.

**Status:** working and verified on a Galaxy S24 Ultra. Renders Google News,
follows story links out to publishers, extracts articles via Mozilla Readability
into a clean reader document, blocks and counts trackers, strips click-tracking
parameters, and installs uBlock Origin.

Operating context — devices, credentials, conventions and open work — is in
`AGENTS.md`, which is git-ignored and kept only in the local checkout.

---

## What this does and does not do

It is worth being precise, because the internet is confused about this.

This browser controls **rendering of content the server already sent to your
device.** Disabling JavaScript, extracting an article body out of the DOM or a
JSON payload, hiding a fixed-position overlay, dropping a tracking pixel — all of
that operates on bytes already sitting in your device's memory.

It does **not** obtain content the server withheld. There is no user-agent
spoofing, no crawler impersonation, no metered-counter resetting, no per-publisher
rule list, and no archive-service laundering. Those defeat an access control
rather than controlling a render, and they are deliberately absent.

### Which paywalls this helps with

| Paywall type | Where the article body lives | Reader mode |
|---|---|---|
| **Soft / "leaky"** | In the HTML or a hydration payload; JS overlays a modal | ✅ Works |
| **Metered** | Server sends it until a cookie counter trips | ⚠️ Until the meter trips |
| **Hard / server-side** | Never sent to unauthenticated clients | ❌ Cannot work |

Soft paywalls are common because publishers ship full text so Google can index
it. Regional chains (Gannett, McClatchy, Lee), most trade press, Medium, and a
fair amount of Bloomberg fall here.

### On WSJ specifically

WSJ is the third row. For the large majority of `wsj.com` articles the body is
**never transmitted** to a signed-out client — you receive a headline, deck,
byline, and a paragraph or two. There is no JavaScript hiding the rest, because
there is no rest on your device to hide.

You can verify this yourself with the app: load a WSJ article with JavaScript set
to **Block** for that origin. If the text were present and merely covered, it
would appear. It does not.

WSJ also declares this in machine-readable form. Google requires publishers who
gate content to mark it with schema.org `isAccessibleForFree: false`, so that
serving different content to Googlebot doesn't count as cloaking. The extractor
reads that declaration (step 0 in `content.js`) and the app surfaces a plain
"nothing to extract" notice naming the publisher — rather than showing an empty
reader view and letting you wonder whether the app broke.

A common source of confusion: WSJ *was* reachable via Google's "First Click Free"
program years ago. WSJ withdrew from it in February 2017 and Google retired the
program entirely that October. Techniques built on it stopped working then.

---

## Build

### Prerequisites

- JDK 17
- Android SDK with **platform 37.1** and build-tools 37 (`compileSdkMinor = 1`;
  GeckoView 154 requires 37.1 exactly, not 37.0)
- A device or emulator on API 26+ (GeckoView's own floor)
- AGP 9.3.2, Kotlin 2.4.10, Gradle 9.7.1. AGP 9 has built-in Kotlin; the standalone `org.jetbrains.kotlin.android` plugin is rejected.

```bash
sdkmanager "platforms;android-37.1" "build-tools;37.0.0"
```

### First-time setup

The Gradle wrapper JAR is not checked in. Generate it once, or just open the
project in Android Studio:

```bash
gradle wrapper --gradle-version 9.7.1
```

Vendor Mozilla's Readability — **not optional in practice.** Without it the
extractor falls back to the built-in density heuristic, which on a real CNN
article pulled 1,430 characters where Readability pulled 17,530:

```bash
bash tools/fetch-readability.sh
```

### GeckoView version pinning

GeckoView versions are date-stamped builds and Mozilla prunes old ones, so the
pin in `gradle/libs.versions.toml` will eventually stop resolving:

```bash
curl -s https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/maven-metadata.xml | grep -o '<release>[^<]*'
```

A GeckoView bump can also raise the required `compileSdk`/`compileSdkMinor` and
the minimum AGP. Read the `checkDebugAarMetadata` failure — it names both.

### Build and install

ABI splits are on, so task names carry the ABI:

```bash
./gradlew :app:installArm64Debug
```

Use `installX86_64Debug` for an emulator, `installArmeabi-v7aDebug` for 32-bit
ARM. `./gradlew tasks --all | grep install` lists them.

When another browser is the device's default, a bare VIEW intent opens there; start this one explicitly with `-n dev.lewis.mobilebrowser/.MainActivity`.

---

## Architecture

```
app/src/main/
├── java/dev/lewis/mobilebrowser/
│   ├── BrowserApplication.kt      Intentionally empty — see note below
│   ├── MainActivity.kt            VIEW-intent handling, home URL
│   ├── BrowserViewModel.kt        Wires engine ↔ policy store ↔ UI
│   ├── engine/
│   │   ├── BrowserEngine.kt       Session, delegates, policy, native messaging
│   │   ├── AdBlocking.kt          ETP levels, uBO install, param stripping
│   │   ├── SitePolicy.kt          Origin + JsPolicy model
│   │   └── SitePolicyStore.kt     DataStore persistence
│   ├── reader/
│   │   ├── ReaderModels.kt        Article + ReaderState
│   │   └── ReaderRenderer.kt      Builds the reader document
│   └── ui/                        Compose screens
└── assets/extensions/reader/
    ├── manifest.json
    ├── background.js              Native-messaging relay
    ├── content.js                 The extraction chain
    └── vendor/Readability.js      Vendored separately (gitignored)
```

### Message topology

```
content.js  <--runtime port-->  background.js  <--native port-->  BrowserEngine.kt
```

Content scripts **cannot** open a native port. The background script holds it and
relays both directions. See the GeckoView notes below.

### The extraction chain

`content.js` runs in the page and reports over the relay. It tries, in order:

0. **Access declaration** — schema.org `isAccessibleForFree`. Not extraction; it
   makes failure explicable.
1. **JSON-LD** `articleBody` from a `NewsArticle`/`Article` node.
2. **Hydration payload** — `__NEXT_DATA__`, `__NUXT__`, Apollo cache, via a
   depth-limited walk for the longest plausible body string.
3. **Mozilla Readability.**
4. **Text-density heuristic** — paragraph volume minus link density.

Everything extracted passes through an allowlist sanitiser: text-structure
elements (paragraphs, headings, lists, tables, figures, links, images) and a few
attributes stay, scripts, frames, forms, media, `meta`, `base`, SVG and MathML go
with their content, and any other element is unwrapped to its text. Link and image
URLs are resolved against the page and kept only on `http`/`https` (and `mailto`
for links). Reader documents load as base64 `data:` documents with a
Content-Security-Policy of `default-src 'none'` plus images and inline style, so
they carry no origin and run no script — reader mode cannot re-run the page's
JavaScript.

### Blocking layers

1. **Enhanced Tracking Protection** — Gecko's built-in, on the Disconnect lists
   Firefox ships. Network-level, so it is the only layer that still works with
   JavaScript disabled.
2. **uBlock Origin** — optional, installed on demand from AMO as a signed XPI.
3. **Tracking parameter stripping** — `utm_*`, `fbclid`, `gclid`, `mod` and
   friends, removed before the load. These ride in first-party URLs, so neither
   layer above touches them.

A `ContentBlocking.Delegate` counts blocks per page and shows the total in the
site sheet ("Tracking and ads — N blocked here"). Without it ETP still blocks,
but silently, and "ads are blocked" stays an assertion rather than something you
can check.

### Verified behaviour

Layers 1 and 3 are confirmed on-device, not just wired up:

```
# layer 1 — ETP, loading cnn.com (cat 2 = AD, 4 = ANALYTIC, 8 = SOCIAL, 64 = CRYPTOMINING, 128 = FINGERPRINTING)
blocked #1 cat=2   https://cdn.optimizely.com
blocked #2 cat=128 https://m.stripe.network

# layer 3 — parameter stripping
in:  ...?utm_source=news&utm_campaign=test&fbclid=ABC&gclid=XYZ&mod=hp&keep=this&id=42
out: https://example.com/?keep=this&id=42
```

`ALLOW_WITH_CLEANUP` is confirmed too: setting it on `cnn.com` reloads the page
and removes the fixed consent interstitial, leaving the article readable and
scrollable. Note that this *hides* the banner rather than accepting it — no
consent is transmitted, which is the privacy-preserving outcome.

Layer 2 (uBlock Origin) installs and persists; the sheet reports
"uBlock Origin already installed" on a second tap, from `controller.list()`.

⚠️ When testing param stripping over adb, quote the URL for the *device* shell
(`adb shell "am start ... -d 'https://…&…'"`). An unquoted `&` is a device-shell
metacharacter and truncates the URL before the app ever sees it, which looks
exactly like the stripper eating parameters it should have kept.

---

## GeckoView notes

Six things cost real debugging time. They are not in the obvious places.

**1. Never create a `GeckoRuntime` in `Application.onCreate`.** GeckoView's
content child processes (`:tab*`, `:gpu*`) run your Application class too, so
each child tries to start its own Gecko and the app takes `SIGKILL` immediately
after `JNI_READY` — with no Java stack trace. `BrowserApplication` is empty on
purpose. Create the runtime from something that only exists in the main process.

**2. Native messaging needs two GeckoView-specific manifest permissions.**
`ExtensionParent.openNative()` branches on them:

```js
if (context.extension.hasPermission("geckoViewAddons")) {
  return new GeckoViewConnection(..., hasPermission("nativeMessagingFromContent"));
} else if (sender.verified) {
  return new NativeApp(context, nativeApp);   // desktop path — fails on Android
}
throw new Error("Native messaging not allowed: ...");
```

Without `geckoViewAddons` a background script falls to `NativeApp` and dies with
*"Native manifests are not supported on android"*; a content script falls to the
`throw` and dies with *"Native messaging not allowed"*. Registering a Kotlin
`MessageDelegate` does **not** help — the branch never looks at it. You need both
`geckoViewAddons` and `nativeMessagingFromContent` in `manifest.json`.

**3. Register the delegate for the right context.** `extension.setMessageDelegate()`
serves background scripts; `session.webExtensionController.setMessageDelegate()`
serves content scripts. The port here opens from the background script.

**4. `Loader.data(String, …)` builds an unencoded `data:` URI.** Reader CSS is
full of hex colours, and the first `#` terminates the URI as a fragment — the
document silently truncates mid-stylesheet and renders blank with no error. Use
the `data(byte[], …)` overload, which base64-encodes.

**5. Installing an extension needs a `WebExtensionController.PromptDelegate`.**
GeckoView asks the embedder to approve the permission set. With no delegate the
install aborts on *"No listener for GeckoView:WebExtension:InstallPrompt"* —
after the download and manifest parse have already succeeded, so it reads as a
silent no-op rather than a refusal. `AdBlocking.installUblockOrigin` registers
one and logs what is being granted.

**6. Implement `onNewSession` and `TARGET_WINDOW_NEW`.** Without them every
`target="_blank"` link and every `window.open()` is silently denied. That kills
Google News story cards and Google's sign-in popup, with nothing in the log.

### Other constraints

**JavaScript policy is process-global.** GeckoView exposes `javaScriptEnabled` on
`GeckoRuntimeSettings`, not per-session. `BrowserEngine` resolves the target
origin's policy in `onLoadRequest` and flips the runtime flag before the load
commits. This is correct for one session and is why the app is deliberately
single-session. Adding tabs means accepting that the last navigation wins for all
of them, or running one runtime per JS mode. The policy is the top-level page's:
its frames run under it whatever their own origin's setting, and a navigation
that raises no `onLoadRequest` (a same-document history change) keeps the setting
in force.

**GeckoView wants memory.** A 2 GB emulator SIGKILLs the app during startup.
4 GB is fine.

**An emulator with an HTTP proxy configured and nothing listening fails every
load** while DNS and ping still work, which looks like a broken app.
`adb shell settings put global http_proxy :0` clears it.

**The APK is large** — 204 MB arm64, 167 MB armv7, 223 MB x86_64 debug. That is
a full browser engine. ABI splits avoid a ~600 MB universal build; release builds
with R8 are considerably smaller.

**No `GeckoSession.PromptDelegate` yet.** Alerts, `<select>` dropdowns and HTTP
auth prompts are dismissed silently. This is separate from the
`WebExtensionController.PromptDelegate` above, which is implemented. It is the
next real gap.

---

## Signing in

Sessions persist (`usePrivateMode(false)`), so signing in to Google once sticks
across restarts and you get your own News feed.

Use **Standard** blocking, not Strict. Strict sets `ACCEPT_FIRST_PARTY`, which
blocks the `accounts.google.com` → `news.google.com` cookie handoff that SSO
depends on.

---

## License note

This project's own code and documentation are MIT ([LICENSE](LICENSE)).

Mozilla's Readability is Apache-2.0 and is fetched, not committed. uBlock Origin
is GPL-3.0 and is installed from AMO at runtime rather than bundled — neither is
redistributed by this project.
