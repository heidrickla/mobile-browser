# GeckoView notes

Six GeckoView behaviours that are not in the obvious places.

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

**GeckoView needs memory.** An emulator needs 4 GB; at 2 GB the app is SIGKILLed during startup.

**An emulator with an HTTP proxy configured and nothing listening fails every
load** while DNS and ping still work, which looks like a broken app.
`adb shell settings put global http_proxy :0` clears it.

**The APK is large** — 204 MB arm64, 167 MB armv7, 223 MB x86_64 debug. That is
a full browser engine. ABI splits avoid a ~600 MB universal build; release builds
with R8 are considerably smaller.
