/*
 * Native-messaging relay.
 *
 * Content scripts may NOT call browser.runtime.connectNative() — Gecko rejects
 * it with "Native messaging not allowed" because the content_child environment
 * is unprivileged. Only a background context can hold the native port.
 *
 * So the topology is:
 *
 *   content.js  <--runtime port-->  background.js  <--native port-->  Kotlin
 *
 * The browser is single-session, and content.js runs at top frame only, so the
 * most recently connected content port is by definition the current page.
 */
"use strict";

const NATIVE_APP = "browser";
const CONTENT_PORT_NAME = "reader";

let nativePort = null;
let contentPort = null;

function ensureNativePort() {
  if (nativePort) return nativePort;

  console.log("[reader-bg] connectNative(" + NATIVE_APP + ")");
  nativePort = browser.runtime.connectNative(NATIVE_APP);

  // Commands from the app (extract / cleanup / probe) go to the current page.
  nativePort.onMessage.addListener((message) => {
    if (!contentPort) return;
    try {
      contentPort.postMessage(message);
    } catch (e) {
      // Page navigated out from under us; the next connect will re-establish.
    }
  });

  nativePort.onDisconnect.addListener((p) => {
    const err = p && p.error ? p.error.message : "(no error)";
    console.log("[reader-bg] native port disconnected: " + err);
    nativePort = null;
  });

  return nativePort;
}

browser.runtime.onConnect.addListener((port) => {
  if (port.name !== CONTENT_PORT_NAME) return;

  console.log("[reader-bg] content connected");
  contentPort = port;
  ensureNativePort();

  // Results from the page (probe / article / error) go back to the app.
  port.onMessage.addListener((message) => {
    try {
      ensureNativePort().postMessage(message);
    } catch (e) {
      // Native side not attached yet; dropping is correct — the app re-asks.
    }
  });

  port.onDisconnect.addListener(() => {
    if (contentPort === port) contentPort = null;
  });
});

console.log('[reader-bg] background loaded');
