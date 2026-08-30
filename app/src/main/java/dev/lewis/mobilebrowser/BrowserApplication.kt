package dev.lewis.mobilebrowser

import android.app.Application

/**
 * Deliberately does **not** create a [org.mozilla.geckoview.GeckoRuntime].
 *
 * GeckoView renders content in child processes (`:tab*`, `:gpu*`), and those
 * processes run this same Application class on startup. Creating a runtime here
 * therefore tries to start a second Gecko inside every child, which aborts the
 * whole app right after `JNI_READY`.
 *
 * The runtime is created once, lazily, by [dev.lewis.mobilebrowser.engine.BrowserEngine],
 * which only ever runs in the main process because it is owned by the ViewModel.
 * If you ever need process-wide setup here, guard it on the process name first.
 */
class BrowserApplication : Application()
